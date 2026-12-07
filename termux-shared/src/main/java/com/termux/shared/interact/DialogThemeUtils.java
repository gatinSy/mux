package com.termux.shared.interact;

import android.app.AlertDialog;

import androidx.annotation.Nullable;

/**
 * Allows the host app to style dialogs created by shared utilities without making the shared
 * module depend on app specific theme code.
 */
public final class DialogThemeUtils {

    public interface DialogStyler {
        void styleDialog(AlertDialog dialog);
    }

    @Nullable
    private static DialogStyler sDialogStyler;

    private DialogThemeUtils() {
    }

    public static void setDialogStyler(@Nullable DialogStyler dialogStyler) {
        sDialogStyler = dialogStyler;
    }

    public static void apply(@Nullable AlertDialog dialog) {
        if (dialog != null && sDialogStyler != null) sDialogStyler.styleDialog(dialog);
    }

}
