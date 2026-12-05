package com.termux.shared.termux.settings.preferences;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.TypedValue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.shared.android.PackageUtils;
import com.termux.shared.settings.preferences.AppSharedPreferences;
import com.termux.shared.settings.preferences.SharedPreferenceUtils;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.logger.Logger;
import com.termux.shared.data.DataUtils;
import com.termux.shared.termux.TermuxUtils;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants.TERMUX_APP;

public class TermuxAppSharedPreferences extends AppSharedPreferences {

    private int MIN_FONTSIZE;
    private int MAX_FONTSIZE;
    private int DEFAULT_FONTSIZE;

    private static final String LOG_TAG = "TermuxAppSharedPreferences";

    private TermuxAppSharedPreferences(@NonNull Context context) {
        super(context,
            SharedPreferenceUtils.getPrivateSharedPreferences(context,
                TermuxConstants.TERMUX_DEFAULT_PREFERENCES_FILE_BASENAME_WITHOUT_EXTENSION),
            SharedPreferenceUtils.getPrivateAndMultiProcessSharedPreferences(context,
                TermuxConstants.TERMUX_DEFAULT_PREFERENCES_FILE_BASENAME_WITHOUT_EXTENSION));

        setFontVariables(context);
        migrateWallpaperPreferences();
    }

    /**
     * Get {@link TermuxAppSharedPreferences}.
     *
     * @param context The {@link Context} to use to get the {@link Context} of the
     *                {@link TermuxConstants#TERMUX_PACKAGE_NAME}.
     * @return Returns the {@link TermuxAppSharedPreferences}. This will {@code null} if an exception is raised.
     */
    @Nullable
    public static TermuxAppSharedPreferences build(@NonNull final Context context) {
        Context termuxPackageContext = PackageUtils.getContextForPackage(context, TermuxConstants.TERMUX_PACKAGE_NAME);
        if (termuxPackageContext == null)
            return null;
        else
            return new TermuxAppSharedPreferences(termuxPackageContext);
    }

    /**
     * Get {@link TermuxAppSharedPreferences}.
     *
     * @param context The {@link Context} to use to get the {@link Context} of the
     *                {@link TermuxConstants#TERMUX_PACKAGE_NAME}.
     * @param exitAppOnError If {@code true} and failed to get package context, then a dialog will
     *                       be shown which when dismissed will exit the app.
     * @return Returns the {@link TermuxAppSharedPreferences}. This will {@code null} if an exception is raised.
     */
    public static TermuxAppSharedPreferences build(@NonNull final Context context, final boolean exitAppOnError) {
        Context termuxPackageContext = TermuxUtils.getContextForPackageOrExitApp(context, TermuxConstants.TERMUX_PACKAGE_NAME, exitAppOnError);
        if (termuxPackageContext == null)
            return null;
        else
            return new TermuxAppSharedPreferences(termuxPackageContext);
    }



    public boolean shouldShowTerminalToolbar() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_SHOW_TERMINAL_TOOLBAR, TERMUX_APP.DEFAULT_VALUE_SHOW_TERMINAL_TOOLBAR);
    }

    public void setShowTerminalToolbar(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_SHOW_TERMINAL_TOOLBAR, value, false);
    }

    public boolean toogleShowTerminalToolbar() {
        boolean currentValue = shouldShowTerminalToolbar();
        setShowTerminalToolbar(!currentValue);
        return !currentValue;
    }



    public boolean isTerminalMarginAdjustmentEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_TERMINAL_MARGIN_ADJUSTMENT, TERMUX_APP.DEFAULT_TERMINAL_MARGIN_ADJUSTMENT);
    }

    public void setTerminalMarginAdjustment(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_TERMINAL_MARGIN_ADJUSTMENT, value, false);
    }



    public boolean isSoftKeyboardEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_SOFT_KEYBOARD_ENABLED, TERMUX_APP.DEFAULT_VALUE_KEY_SOFT_KEYBOARD_ENABLED);
    }

    public void setSoftKeyboardEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_SOFT_KEYBOARD_ENABLED, value, false);
    }

    public boolean isSoftKeyboardEnabledOnlyIfNoHardware() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_SOFT_KEYBOARD_ENABLED_ONLY_IF_NO_HARDWARE, TERMUX_APP.DEFAULT_VALUE_KEY_SOFT_KEYBOARD_ENABLED_ONLY_IF_NO_HARDWARE);
    }

    public void setSoftKeyboardEnabledOnlyIfNoHardware(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_SOFT_KEYBOARD_ENABLED_ONLY_IF_NO_HARDWARE, value, false);
    }



    public boolean shouldKeepScreenOn() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_KEEP_SCREEN_ON, TERMUX_APP.DEFAULT_VALUE_KEEP_SCREEN_ON);
    }

    public void setKeepScreenOn(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_KEEP_SCREEN_ON, value, false);
    }



    public static int[] getDefaultFontSizes(Context context) {
        float dipInPixels = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1, context.getResources().getDisplayMetrics());

        int[] sizes = new int[3];

        // This is a bit arbitrary and sub-optimal. We want to give a sensible default for minimum font size
        // to prevent invisible text due to zoom be mistake:
        sizes[1] = (int) (4f * dipInPixels); // min

        // http://www.google.com/design/spec/style/typography.html#typography-line-height
        int defaultFontSize = Math.round(12 * dipInPixels);
        // Make it divisible by 2 since that is the minimal adjustment step:
        if (defaultFontSize % 2 == 1) defaultFontSize--;

        sizes[0] = defaultFontSize; // default

        sizes[2] = 256; // max

        return sizes;
    }

    public void setFontVariables(Context context) {
        int[] sizes = getDefaultFontSizes(context);

        DEFAULT_FONTSIZE = sizes[0];
        MIN_FONTSIZE = sizes[1];
        MAX_FONTSIZE = sizes[2];
    }

    public int getFontSize() {
        int fontSize = SharedPreferenceUtils.getIntStoredAsString(mSharedPreferences, TERMUX_APP.KEY_FONTSIZE, DEFAULT_FONTSIZE);
        return DataUtils.clamp(fontSize, MIN_FONTSIZE, MAX_FONTSIZE);
    }

    public void setFontSize(int value) {
        SharedPreferenceUtils.setIntStoredAsString(mSharedPreferences, TERMUX_APP.KEY_FONTSIZE, value, false);
    }

    public void changeFontSize(boolean increase) {
        int fontSize = getFontSize();

        fontSize += (increase ? 1 : -1) * 2;
        fontSize = Math.max(MIN_FONTSIZE, Math.min(fontSize, MAX_FONTSIZE));

        setFontSize(fontSize);
    }



    public String getCurrentSession() {
        return SharedPreferenceUtils.getString(mSharedPreferences, TERMUX_APP.KEY_CURRENT_SESSION, null, true);
    }

    public void setCurrentSession(String value) {
        SharedPreferenceUtils.setString(mSharedPreferences, TERMUX_APP.KEY_CURRENT_SESSION, value, false);
    }



    public int getLogLevel() {
        return SharedPreferenceUtils.getInt(mSharedPreferences, TERMUX_APP.KEY_LOG_LEVEL, Logger.DEFAULT_LOG_LEVEL);
    }

    public void setLogLevel(Context context, int logLevel) {
        logLevel = Logger.setLogLevel(context, logLevel);
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_LOG_LEVEL, logLevel, false);
    }



    public int getLastNotificationId() {
        return SharedPreferenceUtils.getInt(mSharedPreferences, TERMUX_APP.KEY_LAST_NOTIFICATION_ID, TERMUX_APP.DEFAULT_VALUE_KEY_LAST_NOTIFICATION_ID);
    }

    public void setLastNotificationId(int notificationId) {
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_LAST_NOTIFICATION_ID, notificationId, false);
    }


    public synchronized int getAndIncrementAppShellNumberSinceBoot() {
        // Keep value at MAX_VALUE on integer overflow and not 0, since not first shell
        return SharedPreferenceUtils.getAndIncrementInt(mSharedPreferences, TERMUX_APP.KEY_APP_SHELL_NUMBER_SINCE_BOOT,
            TERMUX_APP.DEFAULT_VALUE_APP_SHELL_NUMBER_SINCE_BOOT, true, Integer.MAX_VALUE);
    }

    public synchronized void resetAppShellNumberSinceBoot() {
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_APP_SHELL_NUMBER_SINCE_BOOT,
            TERMUX_APP.DEFAULT_VALUE_APP_SHELL_NUMBER_SINCE_BOOT, true);
    }

    public synchronized int getAndIncrementTerminalSessionNumberSinceBoot() {
        // Keep value at MAX_VALUE on integer overflow and not 0, since not first shell
        return SharedPreferenceUtils.getAndIncrementInt(mSharedPreferences, TERMUX_APP.KEY_TERMINAL_SESSION_NUMBER_SINCE_BOOT,
            TERMUX_APP.DEFAULT_VALUE_TERMINAL_SESSION_NUMBER_SINCE_BOOT, true, Integer.MAX_VALUE);
    }

    public synchronized void resetTerminalSessionNumberSinceBoot() {
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_TERMINAL_SESSION_NUMBER_SINCE_BOOT,
            TERMUX_APP.DEFAULT_VALUE_TERMINAL_SESSION_NUMBER_SINCE_BOOT, true);
    }


    public boolean isTerminalViewKeyLoggingEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_TERMINAL_VIEW_KEY_LOGGING_ENABLED, TERMUX_APP.DEFAULT_VALUE_TERMINAL_VIEW_KEY_LOGGING_ENABLED);
    }

    public void setTerminalViewKeyLoggingEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_TERMINAL_VIEW_KEY_LOGGING_ENABLED, value, false);
    }



    public boolean isWallpaperEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_ENABLED, TERMUX_APP.DEFAULT_VALUE_WALLPAPER_ENABLED);
    }

    public void setWallpaperEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_ENABLED, value, false);
    }

    public boolean isWallpaperBlurEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_BLUR_ENABLED, TERMUX_APP.DEFAULT_VALUE_WALLPAPER_BLUR_ENABLED);
    }

    public void setWallpaperBlurEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_BLUR_ENABLED, value, false);
    }

    public int getWallpaperBlurRadius() {
        int value = SharedPreferenceUtils.getInt(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_BLUR_RADIUS, TERMUX_APP.DEFAULT_VALUE_WALLPAPER_BLUR_RADIUS);
        return Math.max(TERMUX_APP.MIN_VALUE_WALLPAPER_BLUR_RADIUS, value);
    }

    public void setWallpaperBlurRadius(int value) {
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_BLUR_RADIUS,
            Math.max(TERMUX_APP.MIN_VALUE_WALLPAPER_BLUR_RADIUS, value), false);
    }

    public int getWallpaperTintIntensity() {
        int value = SharedPreferenceUtils.getInt(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_TINT_INTENSITY, TERMUX_APP.DEFAULT_VALUE_WALLPAPER_TINT_INTENSITY);
        return Math.min(100, Math.max(0, value));
    }

    public void setWallpaperTintIntensity(int value) {
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_TINT_INTENSITY,
            Math.min(100, Math.max(0, value)), false);
    }

    public boolean isWallpaperExtraKeysBlurEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_BLUR_EXTRA_KEYS, TERMUX_APP.DEFAULT_VALUE_WALLPAPER_BLUR_EXTRA_KEYS);
    }

    public void setWallpaperExtraKeysBlurEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_BLUR_EXTRA_KEYS, value, false);
    }

    public boolean isWallpaperSessionsDrawerBlurEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_BLUR_SESSIONS_DRAWER, TERMUX_APP.DEFAULT_VALUE_WALLPAPER_BLUR_SESSIONS_DRAWER);
    }

    public void setWallpaperSessionsDrawerBlurEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_WALLPAPER_BLUR_SESSIONS_DRAWER, value, false);
    }

    public boolean isSmoothCursorEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_CURSOR_SMOOTH_ENABLED, TERMUX_APP.DEFAULT_VALUE_CURSOR_SMOOTH_ENABLED);
    }

    public void setSmoothCursorEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_CURSOR_SMOOTH_ENABLED, value, false);
    }

    public int getCursorOpacity() {
        int value = SharedPreferenceUtils.getInt(mSharedPreferences, TERMUX_APP.KEY_CURSOR_OPACITY, TERMUX_APP.DEFAULT_VALUE_CURSOR_OPACITY);
        return Math.min(TERMUX_APP.MAX_VALUE_CURSOR_OPACITY, Math.max(TERMUX_APP.MIN_VALUE_CURSOR_OPACITY, value));
    }

    public void setCursorOpacity(int value) {
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_CURSOR_OPACITY,
            Math.min(TERMUX_APP.MAX_VALUE_CURSOR_OPACITY, Math.max(TERMUX_APP.MIN_VALUE_CURSOR_OPACITY, value)), false);
    }

    public int getCursorBlinkRate() {
        return SharedPreferenceUtils.getInt(mSharedPreferences, TERMUX_APP.KEY_CURSOR_BLINK_RATE, TERMUX_APP.DEFAULT_VALUE_CURSOR_BLINK_RATE);
    }

    public int getCursorBlinkRate(int defaultValue) {
        return SharedPreferenceUtils.getInt(mSharedPreferences, TERMUX_APP.KEY_CURSOR_BLINK_RATE, defaultValue);
    }

    public void setCursorBlinkRate(int value) {
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_CURSOR_BLINK_RATE,
            Math.min(TERMUX_APP.MAX_VALUE_CURSOR_BLINK_RATE, Math.max(TERMUX_APP.MIN_VALUE_CURSOR_BLINK_RATE, value)), false);
    }

    public boolean isCursorGlowEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_CURSOR_GLOW_ENABLED, TERMUX_APP.DEFAULT_VALUE_CURSOR_GLOW_ENABLED);
    }

    public void setCursorGlowEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_CURSOR_GLOW_ENABLED, value, false);
    }

    public int getCursorGlowIntensity() {
        int value = SharedPreferenceUtils.getInt(mSharedPreferences, TERMUX_APP.KEY_CURSOR_GLOW_INTENSITY, TERMUX_APP.DEFAULT_VALUE_CURSOR_GLOW_INTENSITY);
        return Math.min(100, Math.max(0, value));
    }

    public void setCursorGlowIntensity(int value) {
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_CURSOR_GLOW_INTENSITY,
            Math.min(100, Math.max(0, value)), false);
    }

    public int getCursorGlowRadius() {
        int value = SharedPreferenceUtils.getInt(mSharedPreferences, TERMUX_APP.KEY_CURSOR_GLOW_RADIUS, TERMUX_APP.DEFAULT_VALUE_CURSOR_GLOW_RADIUS);
        return Math.min(TERMUX_APP.MAX_VALUE_CURSOR_GLOW_RADIUS, Math.max(TERMUX_APP.MIN_VALUE_CURSOR_GLOW_RADIUS, value));
    }

    public void setCursorGlowRadius(int value) {
        SharedPreferenceUtils.setInt(mSharedPreferences, TERMUX_APP.KEY_CURSOR_GLOW_RADIUS,
            Math.min(TERMUX_APP.MAX_VALUE_CURSOR_GLOW_RADIUS, Math.max(TERMUX_APP.MIN_VALUE_CURSOR_GLOW_RADIUS, value)), false);
    }

    public boolean isCursorGlowPulseEnabled() {
        return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_CURSOR_GLOW_PULSE, TERMUX_APP.DEFAULT_VALUE_CURSOR_GLOW_PULSE);
    }

    public void setCursorGlowPulseEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_CURSOR_GLOW_PULSE, value, false);
    }

    /** Migrate legacy wallpaper preferences and clamp values that are out of range. */
    private void migrateWallpaperPreferences() {
        try {
            SharedPreferences.Editor editor = mSharedPreferences.edit();
            boolean changed = false;

            if (mSharedPreferences.contains(TERMUX_APP.LEGACY_KEY_WALLPAPER_BLUR_TINT_COLOR)) {
                editor.remove(TERMUX_APP.LEGACY_KEY_WALLPAPER_BLUR_TINT_COLOR);
                changed = true;
            }

            if (mSharedPreferences.contains(TERMUX_APP.LEGACY_KEY_WALLPAPER_BLUR_TINT_ALPHA)) {
                if (!mSharedPreferences.contains(TERMUX_APP.KEY_WALLPAPER_TINT_INTENSITY)) {
                    int alpha = mSharedPreferences.getInt(TERMUX_APP.LEGACY_KEY_WALLPAPER_BLUR_TINT_ALPHA, 0);
                    int intensity = Math.round(alpha * 100f / 255f);
                    editor.putInt(TERMUX_APP.KEY_WALLPAPER_TINT_INTENSITY, Math.min(100, Math.max(0, intensity)));
                }
                editor.remove(TERMUX_APP.LEGACY_KEY_WALLPAPER_BLUR_TINT_ALPHA);
                changed = true;
            }

            int radius = mSharedPreferences.getInt(TERMUX_APP.KEY_WALLPAPER_BLUR_RADIUS, TERMUX_APP.DEFAULT_VALUE_WALLPAPER_BLUR_RADIUS);
            if (radius < TERMUX_APP.MIN_VALUE_WALLPAPER_BLUR_RADIUS) {
                editor.putInt(TERMUX_APP.KEY_WALLPAPER_BLUR_RADIUS, TERMUX_APP.MIN_VALUE_WALLPAPER_BLUR_RADIUS);
                changed = true;
            }

            int intensity = mSharedPreferences.getInt(TERMUX_APP.KEY_WALLPAPER_TINT_INTENSITY, TERMUX_APP.DEFAULT_VALUE_WALLPAPER_TINT_INTENSITY);
            if (intensity < 0 || intensity > 100) {
                editor.putInt(TERMUX_APP.KEY_WALLPAPER_TINT_INTENSITY, Math.min(100, Math.max(0, intensity)));
                changed = true;
            }

            if (changed) editor.apply();
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to migrate wallpaper preferences", e);
        }
    }

    public boolean arePluginErrorNotificationsEnabled(boolean readFromFile) {
        if (readFromFile)
            return SharedPreferenceUtils.getBoolean(mMultiProcessSharedPreferences, TERMUX_APP.KEY_PLUGIN_ERROR_NOTIFICATIONS_ENABLED, TERMUX_APP.DEFAULT_VALUE_PLUGIN_ERROR_NOTIFICATIONS_ENABLED);
        else
            return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_PLUGIN_ERROR_NOTIFICATIONS_ENABLED, TERMUX_APP.DEFAULT_VALUE_PLUGIN_ERROR_NOTIFICATIONS_ENABLED);
    }

    public void setPluginErrorNotificationsEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_PLUGIN_ERROR_NOTIFICATIONS_ENABLED, value, false);
    }



    public boolean areCrashReportNotificationsEnabled(boolean readFromFile) {
        if (readFromFile)
            return SharedPreferenceUtils.getBoolean(mMultiProcessSharedPreferences, TERMUX_APP.KEY_CRASH_REPORT_NOTIFICATIONS_ENABLED, TERMUX_APP.DEFAULT_VALUE_CRASH_REPORT_NOTIFICATIONS_ENABLED);
       else
            return SharedPreferenceUtils.getBoolean(mSharedPreferences, TERMUX_APP.KEY_CRASH_REPORT_NOTIFICATIONS_ENABLED, TERMUX_APP.DEFAULT_VALUE_CRASH_REPORT_NOTIFICATIONS_ENABLED);
    }

    public void setCrashReportNotificationsEnabled(boolean value) {
        SharedPreferenceUtils.setBoolean(mSharedPreferences, TERMUX_APP.KEY_CRASH_REPORT_NOTIFICATIONS_ENABLED, value, false);
    }

}
