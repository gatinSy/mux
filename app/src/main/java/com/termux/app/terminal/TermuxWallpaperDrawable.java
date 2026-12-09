package com.termux.app.terminal;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Window background drawable that renders the wallpaper at a fixed screen frame.
 *
 * The window shrinks while the soft keyboard is visible. Scaling the bitmap to the current window
 * bounds would stretch it, so this drawable always uses the frame it was created with and clips
 * the excess instead.
 */
public final class TermuxWallpaperDrawable extends Drawable {

    private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect mSourceRect = new Rect();
    private final Rect mDestinationRect = new Rect();

    @Nullable
    private final Bitmap mBitmap;
    private final int mFrameWidth;
    private final int mFrameHeight;

    public TermuxWallpaperDrawable(@Nullable Bitmap bitmap, int frameWidth, int frameHeight) {
        mBitmap = bitmap;
        mFrameWidth = frameWidth;
        mFrameHeight = frameHeight;
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Bitmap bitmap = mBitmap;
        if (bitmap == null || bitmap.isRecycled()) return;

        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;

        int frameWidth = mFrameWidth > 0 ? mFrameWidth : bounds.width();
        int frameHeight = mFrameHeight > 0 ? mFrameHeight : bounds.height();
        if (!TermuxWallpaperUtils.computeCropRects(bitmap, frameWidth, frameHeight,
            mSourceRect, mDestinationRect)) return;

        int save = canvas.save();
        canvas.clipRect(bounds);
        // Keep the fixed scale but center it in the current window bounds. The window shrinks
        // while the keyboard is visible, and a top-left anchor left a lopsided crop, especially
        // in landscape where the keyboard covers most of the height.
        canvas.translate(
            bounds.left + Math.min(0, (bounds.width() - frameWidth) / 2),
            bounds.top + Math.min(0, (bounds.height() - frameHeight) / 2));
        canvas.drawBitmap(bitmap, mSourceRect, mDestinationRect, mPaint);
        canvas.restoreToCount(save);
    }

    @Override
    public void setAlpha(int alpha) {
        mPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        mPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

}
