package com.termux.app.terminal;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Draws the live blurred content behind the extra keys and sessions drawer.
 *
 * The controller captures only the wallpaper and terminal views, never the panel itself, so the
 * blur follows terminal output, the soft keyboard and the drawer slide.
 */
public final class TermuxBlurBackgroundDrawable extends Drawable {

    public static final int EDGE_NONE = 0;
    public static final int EDGE_TOP = 1;
    public static final int EDGE_RIGHT = 2;

    private final TermuxLiveBlurController mController;
    private final int mEdge;

    public TermuxBlurBackgroundDrawable(TermuxLiveBlurController controller, int edge) {
        mController = controller;
        mEdge = edge;
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        if (!(getCallback() instanceof View)) return;
        mController.draw(canvas, (View) getCallback(), getBounds(), mEdge);
    }

    @Override
    public void setAlpha(int alpha) {
        // The blur and tint are rendered by the controller.
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        // The blur and tint are rendered by the controller.
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

}
