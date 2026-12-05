package com.termux.app.terminal;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.termux.view.TerminalView;

/**
 * Captures the wallpaper and terminal content behind the extra keys and sessions drawer and draws
 * a live blurred copy on top of them.
 *
 * On Android 12 and newer the capture is a hardware {@code RenderNode} with a {@code RenderEffect},
 * so it follows terminal output without touching a bitmap. Older versions capture a quarter sized
 * bitmap, blur it with {@link StackBlur} and reuse all buffers between frames.
 */
public final class TermuxLiveBlurController {

    private static final int FALLBACK_SCALE = 4;
    private static final long FALLBACK_FRAME_DELAY_MILLIS = 33;

    private final TerminalView mTerminalView;
    private final TermuxWallpaperView mWallpaperView;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final StackBlur.Blurrer mBlurrer = new StackBlur.Blurrer();

    private final Paint mBitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint mTintPaint = new Paint();
    private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect mSourceRect = new Rect();
    private final RectF mDestinationRect = new RectF();
    private final int[] mTerminalLocation = new int[2];
    private final int[] mWallpaperLocation = new int[2];
    private final int[] mPanelLocation = new int[2];

    @Nullable
    private TermuxBlurBackgroundDrawable mExtraKeysDrawable;
    @Nullable
    private TermuxBlurBackgroundDrawable mDrawerDrawable;

    private boolean mExtraKeysEnabled;
    private boolean mDrawerEnabled;
    private int mTintColor;
    private int mBorderColor;
    private int mBorderWidth;
    private int mBaseColor;
    private int mBlurRadius;

    private boolean mDirty = true;
    private boolean mInvalidateScheduled;
    private boolean mCapturedHardware;
    private int mContentWidth;
    private int mContentHeight;

    @Nullable
    private Bitmap mBlurBitmap;
    @Nullable
    private Canvas mBlurCanvas;

    @Nullable
    private Object mRenderNode;

    private final Runnable mInvalidateRunnable = () -> {
        mInvalidateScheduled = false;
        if (mExtraKeysDrawable != null) mExtraKeysDrawable.invalidateSelf();
        if (mDrawerDrawable != null) mDrawerDrawable.invalidateSelf();
    };

    public TermuxLiveBlurController(TerminalView terminalView, TermuxWallpaperView wallpaperView) {
        mTerminalView = terminalView;
        mWallpaperView = wallpaperView;
        mBorderPaint.setStyle(Paint.Style.STROKE);
    }

    /** Create the drawable used as the extra keys background. */
    public TermuxBlurBackgroundDrawable getExtraKeysDrawable() {
        if (mExtraKeysDrawable == null) {
            mExtraKeysDrawable = new TermuxBlurBackgroundDrawable(this,
                TermuxBlurBackgroundDrawable.EDGE_TOP);
        }
        return mExtraKeysDrawable;
    }

    /** Create the drawable used as the sessions drawer background. */
    public TermuxBlurBackgroundDrawable getDrawerDrawable() {
        if (mDrawerDrawable == null) {
            mDrawerDrawable = new TermuxBlurBackgroundDrawable(this,
                TermuxBlurBackgroundDrawable.EDGE_RIGHT);
        }
        return mDrawerDrawable;
    }

    /** Update the live blur configuration. Colors use the same format as {@link android.graphics.Color}. */
    public void setConfig(boolean extraKeysEnabled, boolean drawerEnabled, int tintColor,
                          int borderColor, int borderWidth, int baseColor, int blurRadius) {
        boolean changed = mExtraKeysEnabled != extraKeysEnabled
            || mDrawerEnabled != drawerEnabled
            || mTintColor != tintColor
            || mBorderColor != borderColor
            || mBorderWidth != borderWidth
            || mBaseColor != baseColor
            || mBlurRadius != blurRadius;

        mExtraKeysEnabled = extraKeysEnabled;
        mDrawerEnabled = drawerEnabled;
        mTintColor = tintColor;
        mBorderColor = borderColor;
        mBorderWidth = borderWidth;
        mBaseColor = baseColor;
        mBlurRadius = Math.max(1, blurRadius);
        mBorderPaint.setStrokeWidth(mBorderWidth);

        if (changed) {
            mDirty = true;
            requestUpdate();
        }
    }

    /** Called when the terminal content changes. */
    public void onTerminalInvalidated() {
        mDirty = true;
        requestUpdate();
    }

    /** Called when the wallpaper bitmap changes. */
    public void onBackgroundChanged() {
        mDirty = true;
        requestUpdate();
    }

    /** Called when the terminal or wallpaper layout changes. */
    public void onLayoutChanged() {
        mDirty = true;
        requestUpdate();
    }

    /** Called every frame while a blurred panel is moving, without recapturing the content. */
    public void onPanelMoved() {
        if (mExtraKeysDrawable != null) mExtraKeysDrawable.invalidateSelf();
        if (mDrawerDrawable != null) mDrawerDrawable.invalidateSelf();
    }

    /** Release the captured buffers. */
    public void release() {
        mHandler.removeCallbacks(mInvalidateRunnable);
        mInvalidateScheduled = false;
        if (mBlurBitmap != null) {
            mBlurBitmap.recycle();
            mBlurBitmap = null;
        }
        mBlurCanvas = null;
        mRenderNode = null;
        mExtraKeysDrawable = null;
        mDrawerDrawable = null;
    }

    private boolean hasEnabledPanel() {
        return mExtraKeysEnabled || mDrawerEnabled;
    }

    private void requestUpdate() {
        if (!hasEnabledPanel() || mInvalidateScheduled) return;

        mInvalidateScheduled = true;
        long delay = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? 0L : FALLBACK_FRAME_DELAY_MILLIS;
        mHandler.postDelayed(mInvalidateRunnable, delay);
    }

    private boolean isEnabled(int edge) {
        return edge == TermuxBlurBackgroundDrawable.EDGE_TOP ? mExtraKeysEnabled : mDrawerEnabled;
    }

    void draw(Canvas canvas, @Nullable View panel, Rect bounds, int edge) {
        if (panel == null || !isEnabled(edge) || bounds.width() <= 0 || bounds.height() <= 0) return;

        boolean hardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated();
        ensureContent(hardware);

        if (hardware) {
            Api31.draw(canvas, mRenderNode, panel, mTerminalView, bounds,
                mPanelLocation, mTerminalLocation);
        } else {
            drawFallbackBitmap(canvas, panel, bounds);
        }

        if ((mTintColor >>> 24) > 0) {
            mTintPaint.setColor(mTintColor);
            canvas.drawRect(bounds, mTintPaint);
        }

        drawBorder(canvas, bounds, edge);
    }

    private void drawBorder(Canvas canvas, Rect bounds, int edge) {
        if ((mBorderColor >>> 24) == 0 || mBorderWidth <= 0) return;

        // The extra keys panel has no border: a line along its top edge looked like a thin strip
        // of background above the bar.
        if (edge != TermuxBlurBackgroundDrawable.EDGE_RIGHT) return;

        mBorderPaint.setColor(mBorderColor);
        float x = bounds.right - mBorderWidth * 0.5f;
        canvas.drawLine(x, bounds.top, x, bounds.bottom, mBorderPaint);
    }

    private void ensureContent(boolean hardware) {
        int width = mTerminalView.getWidth();
        int height = mTerminalView.getHeight();
        if (width <= 0 || height <= 0) return;

        boolean sizeChanged = width != mContentWidth || height != mContentHeight;
        if (!mDirty && !sizeChanged && mCapturedHardware == hardware) return;

        mContentWidth = width;
        mContentHeight = height;
        mCapturedHardware = hardware;

        if (hardware) {
            captureRenderNode(width, height);
        } else {
            captureFallbackBitmap(width, height);
        }

        mDirty = false;
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private void captureRenderNode(int width, int height) {
        if (mRenderNode == null) mRenderNode = Api31.createRenderNode();
        Api31.capture(mRenderNode, width, height, mBaseColor, mWallpaperView, mTerminalView,
            mBlurRadius, mTerminalLocation, mWallpaperLocation);
    }

    private void captureFallbackBitmap(int width, int height) {
        int bitmapWidth = Math.max(1, (width + FALLBACK_SCALE - 1) / FALLBACK_SCALE);
        int bitmapHeight = Math.max(1, (height + FALLBACK_SCALE - 1) / FALLBACK_SCALE);

        if (mBlurBitmap == null || mBlurBitmap.getWidth() != bitmapWidth
            || mBlurBitmap.getHeight() != bitmapHeight) {
            if (mBlurBitmap != null) mBlurBitmap.recycle();
            mBlurBitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888);
            mBlurCanvas = new Canvas(mBlurBitmap);
        }

        if (mBlurCanvas == null) return;

        mBlurCanvas.drawColor(mBaseColor);
        mBlurCanvas.save();
        mBlurCanvas.scale(1.f / FALLBACK_SCALE, 1.f / FALLBACK_SCALE);
        drawBackgroundViews(mBlurCanvas);
        mBlurCanvas.restore();

        int radius = Math.max(1, Math.round(mBlurRadius / (float) FALLBACK_SCALE));
        mBlurrer.blur(mBlurBitmap, radius);
    }

    private void drawBackgroundViews(Canvas canvas) {
        mTerminalView.getLocationInWindow(mTerminalLocation);
        mWallpaperView.getLocationInWindow(mWallpaperLocation);

        if (mWallpaperView.getVisibility() == View.VISIBLE && mWallpaperView.getWidth() > 0) {
            int save = canvas.save();
            canvas.translate(mWallpaperLocation[0] - mTerminalLocation[0],
                mWallpaperLocation[1] - mTerminalLocation[1]);
            mWallpaperView.draw(canvas);
            canvas.restoreToCount(save);
        }

        mTerminalView.draw(canvas);
    }

    private void drawFallbackBitmap(Canvas canvas, View panel, Rect bounds) {
        Bitmap bitmap = mBlurBitmap;
        if (bitmap == null || bitmap.isRecycled()) return;

        panel.getLocationInWindow(mPanelLocation);
        mTerminalView.getLocationInWindow(mTerminalLocation);

        // Work in integer terminal coordinates and draw the sampled bitmap exactly into the panel
        // bounds. Floating point source math used to leave a one pixel unblurred strip at the top.
        int left = mPanelLocation[0] - mTerminalLocation[0] + bounds.left;
        int top = mPanelLocation[1] - mTerminalLocation[1] + bounds.top;
        int right = mPanelLocation[0] - mTerminalLocation[0] + bounds.right;
        int bottom = mPanelLocation[1] - mTerminalLocation[1] + bounds.bottom;

        mSourceRect.set(
            floorDiv(left, FALLBACK_SCALE),
            floorDiv(top, FALLBACK_SCALE),
            (right + FALLBACK_SCALE - 1) / FALLBACK_SCALE,
            (bottom + FALLBACK_SCALE - 1) / FALLBACK_SCALE);
        if (!mSourceRect.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight())) return;

        mDestinationRect.set(bounds);
        canvas.drawBitmap(bitmap, mSourceRect, mDestinationRect, mBitmapPaint);
    }

    /** Integer floor division that also works below API 24, where Math.floorDiv is unavailable. */
    private static int floorDiv(int value, int divisor) {
        int quotient = value / divisor;
        if (value % divisor != 0 && (value < 0) != (divisor < 0)) quotient--;
        return quotient;
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private static final class Api31 {

        static Object createRenderNode() {
            return new android.graphics.RenderNode("termux-live-blur");
        }

        static void capture(Object nodeObject, int width, int height, int baseColor,
                            View wallpaperView, View terminalView, int blurRadius,
                            int[] terminalLocation, int[] wallpaperLocation) {
            android.graphics.RenderNode node = (android.graphics.RenderNode) nodeObject;
            node.setPosition(0, 0, width, height);
            android.graphics.RecordingCanvas canvas = node.beginRecording(width, height);

            try {
                canvas.drawColor(baseColor);

                terminalView.getLocationInWindow(terminalLocation);
                wallpaperView.getLocationInWindow(wallpaperLocation);

                if (wallpaperView.getVisibility() == View.VISIBLE && wallpaperView.getWidth() > 0) {
                    int save = canvas.save();
                    canvas.translate(wallpaperLocation[0] - terminalLocation[0],
                        wallpaperLocation[1] - terminalLocation[1]);
                    wallpaperView.draw(canvas);
                    canvas.restoreToCount(save);
                }

                terminalView.draw(canvas);
            } finally {
                node.endRecording();
            }

            node.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                blurRadius, blurRadius, Shader.TileMode.CLAMP));
        }

        static void draw(Canvas canvas, Object nodeObject, View panel, View terminalView, Rect bounds,
                         int[] panelLocation, int[] terminalLocation) {
            if (nodeObject == null) return;

            panel.getLocationInWindow(panelLocation);
            terminalView.getLocationInWindow(terminalLocation);

            canvas.save();
            canvas.clipRect(bounds);
            canvas.translate(terminalLocation[0] - panelLocation[0],
                terminalLocation[1] - panelLocation[1]);
            canvas.drawRenderNode((android.graphics.RenderNode) nodeObject);
            canvas.restore();
        }
    }

}
