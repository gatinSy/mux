package com.termux.app.terminal;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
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
    private final Rect mSourceRect = new Rect();
    private final Rect mDestinationRect = new Rect();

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

    @Nullable
    private OnWallpaperChangedListener mListener;

    @Nullable
    private Bitmap mBitmap;

    /** Reference frame used to crop and scale the wallpaper, independent of the view size. */
    private int mFrameWidth;
    private int mFrameHeight;
    /** Orientation the frame was resolved for, so a rotation without a full reload still updates it. */
    private int mFrameOrientation = Configuration.ORIENTATION_UNDEFINED;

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
     * @param cacheDir The processed bitmap cache directory, or {@code null} to disable caching.
     */
    public void setConfig(@Nullable File file, boolean blurEnabled, int blurRadius, int tintColor,
                          int tintIntensity, long colorsRevision, @Nullable File cacheDir) {
        mHandler.removeCallbacks(mReloadRunnable);

        mFile = file;
        mBlurEnabled = blurEnabled;
        mBlurRadius = Math.max(1, blurRadius);
        mTintColor = tintColor;
        mTintIntensity = Math.min(100, Math.max(0, tintIntensity));
        mColorsRevision = colorsRevision;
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
        mFrameWidth = 0;
        mFrameHeight = 0;
        mFrameOrientation = Configuration.ORIENTATION_UNDEFINED;
    }

    /** Drop the current bitmap, for example before generating one for a new orientation. */
    public void clear() {
        mHandler.removeCallbacks(mReloadRunnable);
        mGeneration++;
        recycleBitmap();
        mFrameWidth = 0;
        mFrameHeight = 0;
        mFrameOrientation = Configuration.ORIENTATION_UNDEFINED;
        notifyListener(null);
        invalidate();
    }

    /** Returns the current processed wallpaper bitmap, if any. */
    @Nullable
    public Bitmap getWallpaperBitmap() {
        return mBitmap;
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
            mTintColor, mTintIntensity, mColorsRevision, mCacheDir);
        EXECUTOR.execute(() -> generate(config, generation));
    }

    private void generate(WallpaperConfig config, int generation) {
        Bitmap bitmap = null;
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

            cleanupCache(config.mCacheDir, cacheFile);
        } catch (Exception | OutOfMemoryError e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to generate wallpaper", e);
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            bitmap = null;
        }

        final Bitmap result = bitmap;
        mHandler.post(() -> onWallpaperReady(generation, result));
    }

    private void onWallpaperReady(int generation, @Nullable Bitmap bitmap) {
        if (generation != mGeneration) {
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            return;
        }

        recycleBitmap();
        mBitmap = bitmap;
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

        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;

        // Crop against a fixed screen frame instead of the current view bounds. The activity
        // content shrinks when the soft keyboard opens, and using its size made the wallpaper zoom
        // on every resize.
        ensureFrameSize();
        int frameWidth = mFrameWidth > 0 ? mFrameWidth : width;
        int frameHeight = mFrameHeight > 0 ? mFrameHeight : height;
        if (!TermuxWallpaperUtils.computeCropRects(bitmap, frameWidth, frameHeight,
            mSourceRect, mDestinationRect)) return;

        // The view is laid out at the window size while the fixed frame is the full screen size.
        // Center the frame in the view so an IME-shrunk window shows the middle band instead of
        // anchoring to the top-left. Use the view size, not the canvas clip, because the clip is
        // the dirty rectangle during partial draws and would make the wallpaper jump.
        float offsetX = (width - frameWidth) * 0.5f;
        float offsetY = (height - frameHeight) * 0.5f;

        int save = canvas.save();
        canvas.clipRect(0, 0, width, height);
        canvas.translate(Math.min(0.f, offsetX), Math.min(0.f, offsetY));
        canvas.drawBitmap(bitmap, mSourceRect, mDestinationRect, mPaint);
        canvas.restoreToCount(save);
    }

    /** Resolve the fixed wallpaper frame for the current orientation. */
    private void ensureFrameSize() {
        boolean portrait = getResources().getConfiguration().orientation
            != Configuration.ORIENTATION_LANDSCAPE;
        int orientation = portrait ? Configuration.ORIENTATION_PORTRAIT
            : Configuration.ORIENTATION_LANDSCAPE;
        if (mFrameWidth > 0 && mFrameHeight > 0 && mFrameOrientation == orientation) return;

        Point size = TermuxWallpaperUtils.getScreenSize(getContext(), portrait);
        mFrameWidth = size.x;
        mFrameHeight = size.y;
        mFrameOrientation = orientation;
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
        mBitmap = null;
    }

    private static final class WallpaperConfig {
        final File mFile;
        final boolean mBlurEnabled;
        final int mBlurRadius;
        final int mTintColor;
        final int mTintIntensity;
        final long mColorsRevision;
        @Nullable
        final File mCacheDir;

        WallpaperConfig(File file, boolean blurEnabled, int blurRadius, int tintColor,
                        int tintIntensity, long colorsRevision, @Nullable File cacheDir) {
            mFile = file;
            mBlurEnabled = blurEnabled;
            mBlurRadius = blurRadius;
            mTintColor = tintColor;
            mTintIntensity = tintIntensity;
            mColorsRevision = colorsRevision;
            mCacheDir = cacheDir;
        }

        @Nullable
        File getCacheFile() {
            if (mCacheDir == null) return null;
            return new File(mCacheDir, "wallpaper_" + getCacheKeyHash() + ".png");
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
