package com.termux.app.terminal;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import com.termux.shared.logger.Logger;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Full window view that draws the terminal wallpaper behind every other activity view.
 *
 * The processed bitmap (cropped, blurred and tinted) is cached in
 * {@code ~/.termux/background/cache}. The cache key contains the source file name, size and last
 * modified time, so manually replacing an orientation file regenerates the cache the next time the
 * terminal is shown. The bitmap is generated on a background thread and never regenerated when the
 * soft keyboard resizes the window.
 */
public final class TermuxWallpaperView extends View {

    private static final String LOG_TAG = "TermuxWallpaperView";

    private static final long RELOAD_DEBOUNCE_MILLIS = 150;

    /** Fixed blur radius used for the extra keys and sessions drawer backgrounds. */
    private static final int PANEL_BLUR_RADIUS = 18;

    /** Receives the wallpaper bitmap when it changes, so it can be reused as the window background. */
    public interface OnWallpaperChangedListener {
        void onWallpaperChanged(@Nullable Bitmap bitmap);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "TermuxWallpaper");
            thread.setDaemon(true);
            return thread;
        }
    });

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint mTintPaint = new Paint();

    private int mGeneration;

    @Nullable
    private File mFile;
    @Nullable
    private File mCacheDir;
    private boolean mBlurEnabled;
    private int mBlurRadius;
    private int mTintColor;
    private int mTintIntensity;
    private long mColorsRevision;
    private boolean mPanelBlurEnabled;

    @Nullable
    private OnWallpaperChangedListener mListener;

    @Nullable
    private Bitmap mBitmap;
    @Nullable
    private Bitmap mPanelBitmap;
    private int mBitmapLeft;
    private int mBitmapTop;

    private final Runnable mReloadRunnable = this::reload;

    public TermuxWallpaperView(Context context) {
        super(context);
    }

    public TermuxWallpaperView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public TermuxWallpaperView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    /**
     * Set the wallpaper configuration.
     *
     * @param file The orientation wallpaper file, or {@code null} to clear the wallpaper.
     * @param blurEnabled Whether the wallpaper should be blurred.
     * @param blurRadius The blur radius, at least {@code 1}.
     * @param tintColor The ARGB tint color. Its alpha is derived from {@code tintIntensity}.
     * @param tintIntensity The tint intensity from {@code 0} to {@code 100}.
     * @param panelBlurEnabled Whether a blurred copy for the extra keys and drawer is needed.
     * @param cacheDir The processed bitmap cache directory, or {@code null} to disable caching.
     */
    public void setConfig(@Nullable File file, boolean blurEnabled, int blurRadius, int tintColor,
                          int tintIntensity, long colorsRevision, boolean panelBlurEnabled,
                          @Nullable File cacheDir) {
        mHandler.removeCallbacks(mReloadRunnable);

        mFile = file;
        mBlurEnabled = blurEnabled;
        mBlurRadius = Math.max(1, blurRadius);
        mTintColor = tintColor;
        mTintIntensity = Math.min(100, Math.max(0, tintIntensity));
        mColorsRevision = colorsRevision;
        mPanelBlurEnabled = panelBlurEnabled;
        mCacheDir = cacheDir;

        mHandler.postDelayed(mReloadRunnable, RELOAD_DEBOUNCE_MILLIS);
    }

    /** Set the listener that receives the current wallpaper bitmap when it changes. */
    public void setOnWallpaperChangedListener(@Nullable OnWallpaperChangedListener listener) {
        mListener = listener;
    }

    /** Release the cached wallpaper bitmap. */
    public void release() {
        mHandler.removeCallbacks(mReloadRunnable);
        mGeneration++;
        mListener = null;
        recycleBitmap();
        mFile = null;
    }

    /** Drop the current bitmap, for example before generating one for a new orientation. */
    public void clear() {
        mHandler.removeCallbacks(mReloadRunnable);
        mGeneration++;
        recycleBitmap();
        notifyListener(null);
        invalidate();
    }

    /** Returns the current processed wallpaper bitmap, if any. */
    @Nullable
    public Bitmap getWallpaperBitmap() {
        return mBitmap;
    }

    /** Returns the blurred wallpaper bitmap used behind the extra keys and drawer, if any. */
    @Nullable
    public Bitmap getPanelBlurBitmap() {
        return mPanelBitmap;
    }

    /** Returns the horizontal offset of the wallpaper bitmap inside this view. */
    public int getWallpaperLeft() {
        return mBitmapLeft;
    }

    /** Returns the vertical offset of the wallpaper bitmap inside this view. */
    public int getWallpaperTop() {
        return mBitmapTop;
    }

    private void reload() {
        mGeneration++;

        final File file = mFile;
        final int generation = mGeneration;
        if (file == null || !file.isFile() || file.length() == 0) {
            recycleBitmap();
            notifyListener(null);
            invalidate();
            return;
        }

        final WallpaperConfig config = new WallpaperConfig(file, mBlurEnabled, mBlurRadius,
            mTintColor, mTintIntensity, mColorsRevision, mPanelBlurEnabled, mCacheDir);
        EXECUTOR.execute(() -> generate(config, generation));
    }

    private void generate(WallpaperConfig config, int generation) {
        Bitmap bitmap = null;
        Bitmap panelBitmap = null;
        try {
            File cacheFile = config.getCacheFile();
            if (cacheFile != null && cacheFile.isFile() && cacheFile.length() > 0) {
                bitmap = BitmapFactory.decodeFile(cacheFile.getAbsolutePath());
            }

            if (bitmap == null) {
                bitmap = BitmapFactory.decodeFile(config.mFile.getAbsolutePath());
                if (bitmap == null) return;

                if (config.mBlurEnabled && config.mBlurRadius > 0) {
                    bitmap = ensureMutable(bitmap);
                    if (bitmap == null) return;
                    StackBlur.blur(bitmap, config.mBlurRadius);
                }

                int alpha = Math.round(config.mTintIntensity * 255f / 100f);
                if (alpha > 0) {
                    bitmap = ensureMutable(bitmap);
                    if (bitmap == null) return;
                    Canvas canvas = new Canvas(bitmap);
                    canvas.drawColor((alpha << 24) | (config.mTintColor & 0x00ffffff));
                }

                if (cacheFile != null) writeCache(bitmap, cacheFile);
            }

            File panelCacheFile = config.mPanelBlurEnabled ? config.getPanelCacheFile() : null;
            if (panelCacheFile != null && panelCacheFile.isFile() && panelCacheFile.length() > 0) {
                panelBitmap = BitmapFactory.decodeFile(panelCacheFile.getAbsolutePath());
            }

            if (config.mPanelBlurEnabled && panelBitmap == null) {
                Bitmap blurredCopy = bitmap.copy(Bitmap.Config.ARGB_8888, true);
                if (blurredCopy != null) {
                    StackBlur.blur(blurredCopy, PANEL_BLUR_RADIUS);
                    panelBitmap = blurredCopy;
                    if (panelCacheFile != null) writeCache(panelBitmap, panelCacheFile);
                }
            }

            cleanupCache(config.mCacheDir, cacheFile, panelCacheFile);
        } catch (Exception | OutOfMemoryError e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to generate wallpaper", e);
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            if (panelBitmap != null && !panelBitmap.isRecycled()) panelBitmap.recycle();
            bitmap = null;
            panelBitmap = null;
        }

        final Bitmap result = bitmap;
        final Bitmap panelResult = panelBitmap;
        mHandler.post(() -> onWallpaperReady(generation, result, panelResult));
    }

    private void onWallpaperReady(int generation, @Nullable Bitmap bitmap, @Nullable Bitmap panelBitmap) {
        if (generation != mGeneration) {
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            if (panelBitmap != null && !panelBitmap.isRecycled()) panelBitmap.recycle();
            return;
        }

        recycleBitmap();
        mBitmap = bitmap;
        mPanelBitmap = panelBitmap;
        notifyListener(bitmap);
        invalidate();
    }

    private void notifyListener(@Nullable Bitmap bitmap) {
        if (mListener != null) mListener.onWallpaperChanged(bitmap);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        Bitmap bitmap = mBitmap;
        if (bitmap == null || bitmap.isRecycled()) return;

        mBitmapLeft = (getWidth() - bitmap.getWidth()) / 2;
        mBitmapTop = 0;

        canvas.drawBitmap(bitmap, mBitmapLeft, mBitmapTop, mPaint);

        // When the source image is smaller than the screen, keep the uncovered area tinted too.
        int tintAlpha = Math.round(mTintIntensity * 255f / 100f);
        if (tintAlpha <= 0) return;

        int tint = (tintAlpha << 24) | (mTintColor & 0x00ffffff);
        mTintPaint.setColor(tint);
        int right = mBitmapLeft + bitmap.getWidth();
        int bottom = mBitmapTop + bitmap.getHeight();
        int width = getWidth();
        int height = getHeight();

        if (mBitmapTop > 0) canvas.drawRect(0, 0, width, mBitmapTop, mTintPaint);
        if (bottom < height) canvas.drawRect(0, bottom, width, height, mTintPaint);
        if (mBitmapLeft > 0) canvas.drawRect(0, mBitmapTop, mBitmapLeft, Math.min(bottom, height), mTintPaint);
        if (right < width) canvas.drawRect(right, mBitmapTop, width, Math.min(bottom, height), mTintPaint);
    }

    @Nullable
    private static Bitmap ensureMutable(@Nullable Bitmap bitmap) {
        if (bitmap == null) return null;
        if (bitmap.isMutable()) return bitmap;
        Bitmap mutable = bitmap.copy(Bitmap.Config.ARGB_8888, true);
        if (mutable != bitmap) bitmap.recycle();
        return mutable;
    }

    private static void writeCache(Bitmap bitmap, File cacheFile) {
        File parent = cacheFile.getParentFile();
        if (parent == null) return;
        if (!parent.isDirectory() && !parent.mkdirs()) return;

        try (OutputStream outputStream = new FileOutputStream(cacheFile)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream);
            outputStream.flush();
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to write wallpaper cache", e);
            cacheFile.delete();
        }
    }

    /** Delete cache files that are not part of the current configuration. */
    private static void cleanupCache(@Nullable File cacheDir, @Nullable File... keep) {
        if (cacheDir == null) return;

        File[] files = cacheDir.listFiles();
        if (files == null) return;

        for (File file : files) {
            if (!file.isFile()) continue;

            boolean kept = false;
            for (File keepFile : keep) {
                if (keepFile != null && file.equals(keepFile)) {
                    kept = true;
                    break;
                }
            }
            if (!kept) file.delete();
        }
    }

    private void recycleBitmap() {
        if (mBitmap != null && !mBitmap.isRecycled()) mBitmap.recycle();
        if (mPanelBitmap != null && !mPanelBitmap.isRecycled()) mPanelBitmap.recycle();
        mBitmap = null;
        mPanelBitmap = null;
        mBitmapLeft = 0;
        mBitmapTop = 0;
    }

    private static final class WallpaperConfig {
        final File mFile;
        final boolean mBlurEnabled;
        final int mBlurRadius;
        final int mTintColor;
        final int mTintIntensity;
        final long mColorsRevision;
        final boolean mPanelBlurEnabled;
        @Nullable
        final File mCacheDir;

        WallpaperConfig(File file, boolean blurEnabled, int blurRadius, int tintColor,
                        int tintIntensity, long colorsRevision, boolean panelBlurEnabled,
                        @Nullable File cacheDir) {
            mFile = file;
            mBlurEnabled = blurEnabled;
            mBlurRadius = blurRadius;
            mTintColor = tintColor;
            mTintIntensity = tintIntensity;
            mColorsRevision = colorsRevision;
            mPanelBlurEnabled = panelBlurEnabled;
            mCacheDir = cacheDir;
        }

        @Nullable
        File getCacheFile() {
            if (mCacheDir == null) return null;
            return new File(mCacheDir, "wallpaper_" + getCacheKeyHash() + ".png");
        }

        @Nullable
        File getPanelCacheFile() {
            if (mCacheDir == null) return null;
            return new File(mCacheDir, "panel_" + Integer.toHexString((getCacheKey() + "|panel|" + PANEL_BLUR_RADIUS).hashCode()) + ".png");
        }

        private String getCacheKey() {
            return String.format(Locale.ROOT, "%s|%d|%d|%b|%d|%d|%08x|%d",
                mFile.getName(), mFile.length(), mFile.lastModified(), mBlurEnabled,
                mBlurRadius, mTintIntensity, mTintColor, mColorsRevision);
        }

        private String getCacheKeyHash() {
            String key = getCacheKey();
            return Integer.toHexString(key.hashCode()) + "_" + Integer.toHexString(key.length());
        }
    }

}
