package com.termux.app.terminal;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Draws the region of the blurred wallpaper bitmap that is currently behind a view.
 *
 * The wallpaper bitmap is aligned with the full activity window, so the source rectangle is
 * computed from the view position in the window on every draw. This keeps the blur aligned with
 * the wallpaper while the soft keyboard resizes the window or the sessions drawer slides.
 *
 * A fixed alpha tint is drawn on top of the blurred region to keep text and button states legible.
 */
public final class TermuxBlurBackgroundDrawable extends Drawable {

    /** Fixed alpha applied over the blurred wallpaper, about 60%. */
    private static final int TINT_ALPHA = 0x99;

    private final TermuxWallpaperView mWallpaperView;
    private final Paint mBitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint mTintPaint = new Paint();
    private final Rect mSourceRect = new Rect();
    private final Rect mDestinationRect = new Rect();
    private final int[] mViewLocation = new int[2];
    private final int[] mWallpaperLocation = new int[2];

    private int mTintColor;

    public TermuxBlurBackgroundDrawable(TermuxWallpaperView wallpaperView) {
        mWallpaperView = wallpaperView;
        mTintPaint.setStyle(Paint.Style.FILL);
    }

    /** Set the surface color. The fixed tint alpha is applied automatically. */
    public void setTintColor(int color) {
        mTintColor = (TINT_ALPHA << 24) | (color & 0x00ffffff);
        invalidateSelf();
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Rect bounds = getBounds();
        int width = bounds.width();
        int height = bounds.height();
        if (width <= 0 || height <= 0) return;

        drawBlurredBitmap(canvas, bounds, width, height);

        if (Color.alpha(mTintColor) > 0) {
            mTintPaint.setColor(mTintColor);
            canvas.drawRect(bounds, mTintPaint);
        }
    }

    private void drawBlurredBitmap(Canvas canvas, Rect bounds, int width, int height) {
        Bitmap bitmap = mWallpaperView.getPanelBlurBitmap();
        if (bitmap == null || bitmap.isRecycled()) return;

        if (!(getCallback() instanceof View)) return;
        View view = (View) getCallback();

        view.getLocationInWindow(mViewLocation);
        mWallpaperView.getLocationInWindow(mWallpaperLocation);

        int left = bounds.left + mViewLocation[0] - mWallpaperLocation[0] - mWallpaperView.getWallpaperLeft();
        int top = bounds.top + mViewLocation[1] - mWallpaperLocation[1] - mWallpaperView.getWallpaperTop();
        int right = left + width;
        int bottom = top + height;

        mSourceRect.set(left, top, right, bottom);
        if (!mSourceRect.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight())) return;

        int destinationLeft = bounds.left + (mSourceRect.left - left);
        int destinationTop = bounds.top + (mSourceRect.top - top);
        mDestinationRect.set(destinationLeft, destinationTop,
            destinationLeft + mSourceRect.width(), destinationTop + mSourceRect.height());

        canvas.drawBitmap(bitmap, mSourceRect, mDestinationRect, mBitmapPaint);
    }

    @Override
    public void setAlpha(int alpha) {
        mBitmapPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        mBitmapPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

}
