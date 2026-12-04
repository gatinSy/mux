package com.termux.app.terminal;

import android.graphics.Rect;
import android.os.Build;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.drawerlayout.widget.DrawerLayout;

import com.termux.shared.logger.Logger;

import java.lang.reflect.Field;
import java.util.Collections;

/**
 * Helpers to make the drawer edge swipe easier to reach.
 *
 * {@link DrawerLayout} keeps its edge width inside a private drag helper, so the value is set with
 * reflection. On Android 10 and higher the same edge region is excluded from the system back
 * gesture, within the platform limit of 200dp along the screen edge.
 */
public final class TermuxDrawerEdge {

    private static final String LOG_TAG = "TermuxDrawerEdge";

    private TermuxDrawerEdge() {
    }

    /** Set the drawer edge swipe width for both the left and right drawers. */
    public static void setEdgeSize(@NonNull DrawerLayout drawerLayout, int edgeSizePx) {
        if (edgeSizePx <= 0) return;

        setDragHelperEdgeSize(drawerLayout, "mLeftDragger", edgeSizePx);
        setDragHelperEdgeSize(drawerLayout, "mRightDragger", edgeSizePx);
    }

    private static void setDragHelperEdgeSize(DrawerLayout drawerLayout, String fieldName, int edgeSizePx) {
        try {
            Field draggerField = DrawerLayout.class.getDeclaredField(fieldName);
            draggerField.setAccessible(true);
            Object dragger = draggerField.get(drawerLayout);
            if (dragger == null) return;

            Field edgeSizeField = dragger.getClass().getDeclaredField("mEdgeSize");
            edgeSizeField.setAccessible(true);
            edgeSizeField.setInt(dragger, edgeSizePx);
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to set drawer edge size", e);
        }
    }

    /** Exclude the drawer edge region from the system back gesture, up to the platform limit. */
    public static void updateGestureExclusion(@NonNull View view, int edgeWidthPx, int maxHeightPx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;

        int width = Math.min(edgeWidthPx, view.getWidth());
        int height = Math.min(maxHeightPx, view.getHeight());
        if (width <= 0 || height <= 0) {
            view.setSystemGestureExclusionRects(Collections.emptyList());
            return;
        }

        int top = (view.getHeight() - height) / 2;
        view.setSystemGestureExclusionRects(Collections.singletonList(
            new Rect(0, top, width, top + height)));
    }

}
