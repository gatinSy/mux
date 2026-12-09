package com.termux.app.terminal;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.termux.R;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TextStyle;

import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Properties;

/**
 * Derives app surfaces, text and accent colors from {@code ~/.termux/colors.properties}.
 *
 * When the file is missing or has no recognized keys, the original Termux theme is kept. Otherwise
 * surfaces are derived from the configured background, text from the configured foreground and the
 * accent from the terminal palette. Text colors are adjusted until they reach a minimum contrast.
 */
public final class TermuxAppTheme {

    private static final float MIN_TEXT_CONTRAST = 4.5f;
    private static final float MIN_SECONDARY_CONTRAST = 3.0f;

    private static long sColorsRevision;

    private TermuxAppTheme() {
    }

    /** Mark the colors.properties state as changed so wallpaper caches are regenerated. */
    public static void bumpColorsRevision() {
        sColorsRevision++;
    }

    public static long getColorsRevision() {
        return sColorsRevision;
    }

    public static final class Colors {
        public boolean active;
        public int background;
        public int foreground;
        public int surface;
        public int surfaceElevated;
        public int divider;
        public int accent;
        public int onAccent;
        public int textPrimary;
        public int textSecondary;
    }

    /** Returns the current terminal background color, used as the wallpaper tint color. */
    public static int getTerminalBackgroundColor() {
        return TerminalColors.COLOR_SCHEME.mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND];
    }

    /** Returns the terminal background color, from colors.properties or the default palette. */
    public static int getBackgroundColor(Context context) {
        Colors colors = load(context);
        if (colors.active) return colors.background;
        return getTerminalBackgroundColor();
    }

    /** Returns the drawer surface color, from colors.properties or the app theme. */
    public static int getSurfaceColor(Context context) {
        Colors colors = load(context);
        if (colors.active) return colors.surface;
        return resolveThemeColor(context, R.attr.termuxActivityDrawerBackground, Color.BLACK);
    }

    /**
     * Returns the base color of the translucent live blur panels.
     *
     * Using the drawer surface color made the panels look milky because it blends the background
     * towards the foreground. The terminal background keeps the theme hue instead. A light
     * background is deepened slightly so the panel still separates from the blurred content, while
     * staying bright enough for the dark text of a light theme.
     */
    public static int getBlurPanelTintColor(Context context) {
        Colors colors = load(context);
        int base = colors.active ? colors.background
            : resolveThemeColor(context, R.attr.termuxActivityDrawerBackground, Color.BLACK);
        float darken = perceivedBrightness(base) >= 148 ? 0.22f : 0.06f;
        return blend(base, Color.BLACK, darken);
    }

    private static int resolveThemeColor(Context context, int attr, int fallback) {
        TypedValue value = new TypedValue();
        if (!context.getTheme().resolveAttribute(attr, value, true)) return fallback;
        if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT)
            return value.data;
        if (value.resourceId != 0) return ContextCompat.getColor(context, value.resourceId);
        return fallback;
    }

    /** Load the current palette from disk. */
    public static Colors load(Context context) {
        Colors colors = new Colors();
        colors.active = false;

        int background = 0xff000000;
        int foreground = 0xffffffff;
        int[] palette = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        boolean recognized = false;

        try {
            if (TermuxConstants.TERMUX_COLOR_PROPERTIES_FILE.isFile()) {
                Properties properties = new Properties();
                try (InputStream inputStream = new FileInputStream(TermuxConstants.TERMUX_COLOR_PROPERTIES_FILE)) {
                    properties.load(inputStream);
                }

                for (String key : properties.stringPropertyNames()) {
                    String value = properties.getProperty(key);
                    if (value == null) continue;

                    int parsed = TerminalColors.parseColor(value.trim());
                    if (parsed == 0) continue;

                    if ("background".equals(key)) {
                        background = parsed;
                        recognized = true;
                    } else if ("foreground".equals(key)) {
                        foreground = parsed;
                        recognized = true;
                    } else if (key.startsWith("color")) {
                        try {
                            int index = Integer.parseInt(key.substring(5));
                            if (index >= 0 && index < palette.length) {
                                palette[index] = parsed;
                                recognized = true;
                            }
                        } catch (NumberFormatException ignored) {
                            // Ignore malformed palette keys.
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            recognized = false;
        }

        if (!recognized) return colors;

        colors.active = true;
        colors.background = background;
        colors.foreground = foreground;

        colors.surface = blend(background, foreground, 0.10f);
        colors.surfaceElevated = blend(background, foreground, 0.16f);
        colors.divider = blend(background, foreground, 0.24f);

        int accent = palette.length > 4 ? palette[4] : foreground;
        if (accent == background) accent = palette.length > 12 ? palette[12] : foreground;
        colors.accent = ensureContrast(accent, background, MIN_SECONDARY_CONTRAST);
        colors.onAccent = ensureContrast(perceivedBrightness(colors.accent) < 128 ? Color.WHITE : Color.BLACK,
            colors.accent, MIN_TEXT_CONTRAST);

        colors.textPrimary = ensureContrast(foreground, background, MIN_TEXT_CONTRAST);
        colors.textSecondary = ensureContrast(blend(foreground, background, 0.25f), background, MIN_SECONDARY_CONTRAST);

        return colors;
    }

    /** Apply the palette to an activity's surfaces, toolbar, drawer and system bars. */
    public static void apply(Activity activity) {
        if (activity == null) return;

        Colors colors = load(activity);
        if (!colors.active) return;

        Window window = activity.getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
            | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(colors.surface);
        window.setNavigationBarColor(colors.background);

        boolean lightBars = perceivedBrightness(colors.surface) >= 128;
        WindowInsetsControllerCompat controller = new WindowInsetsControllerCompat(window, window.getDecorView());
        controller.setAppearanceLightStatusBars(lightBars);
        controller.setAppearanceLightNavigationBars(perceivedBrightness(colors.background) >= 128);

        Toolbar toolbar = activity.findViewById(com.termux.shared.R.id.toolbar);
        if (toolbar != null) {
            toolbar.setBackgroundColor(colors.surface);
            toolbar.setTitleTextColor(colors.textPrimary);
            toolbar.setSubtitleTextColor(colors.textSecondary);
        }

        View drawer = activity.findViewById(R.id.left_drawer);
        if (drawer != null) drawer.setBackgroundColor(colors.surface);

        ImageButton settingsButton = activity.findViewById(R.id.settings_button);
        if (settingsButton != null) settingsButton.setImageTintList(ColorStateList.valueOf(colors.textPrimary));

        View pager = activity.findViewById(R.id.terminal_toolbar_view_pager);
        if (pager != null) pager.setBackgroundColor(Color.TRANSPARENT);

        View content = activity.findViewById(android.R.id.content);
        if (content != null) content.setBackgroundColor(colors.background);
        applyTextColors(content, colors);
    }

    /** Apply the extra keys colors, keeping the default button background transparent. */
    public static void applyExtraKeys(ExtraKeysView extraKeysView, Context context) {
        if (extraKeysView == null) return;
        Colors colors = load(context);
        if (!colors.active) return;

        int activeBackground = (0x66 << 24) | (colors.accent & 0x00ffffff);
        extraKeysView.setButtonColors(colors.textPrimary, colors.accent, Color.TRANSPARENT, activeBackground);
    }

    /** Apply the palette to a shown dialog. */
    public static void applyToDialog(@Nullable Dialog dialog) {
        if (dialog == null) return;

        Window window = dialog.getWindow();
        if (window == null) return;

        Colors colors = load(dialog.getContext());
        if (!colors.active) return;

        window.setBackgroundDrawable(new ColorDrawable(colors.surface));
        applyTextColors(window.getDecorView(), colors);
    }

    private static void applyTextColors(@Nullable View view, Colors colors) {
        if (view == null) return;

        if (view instanceof EditText) {
            EditText editText = (EditText) view;
            editText.setTextColor(colors.textPrimary);
            editText.setHintTextColor(colors.textSecondary);
        } else if (view instanceof Button) {
            ((Button) view).setTextColor(colors.textPrimary);
        } else if (view instanceof TextView) {
            TextView textView = (TextView) view;
            if (textView.getId() == R.id.session_title) {
                textView.setTextColor(colors.textPrimary);
            } else {
                textView.setTextColor(colors.textPrimary);
            }
        }

        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                applyTextColors(group.getChildAt(i), colors);
            }
        }
    }

    /** Blend {@code from} towards {@code to} by the given fraction. */
    private static int blend(int from, int to, float fraction) {
        float inverse = 1f - fraction;
        int alpha = Math.round(Color.alpha(from) * inverse + Color.alpha(to) * fraction);
        int red = Math.round(Color.red(from) * inverse + Color.red(to) * fraction);
        int green = Math.round(Color.green(from) * inverse + Color.green(to) * fraction);
        int blue = Math.round(Color.blue(from) * inverse + Color.blue(to) * fraction);
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }

    private static int ensureContrast(int foreground, int background, float minimum) {
        int result = foreground;
        boolean towardsWhite = perceivedBrightness(background) < 128;

        for (int i = 0; i < 10 && contrastRatio(result, background) < minimum; i++) {
            result = blend(result, towardsWhite ? Color.WHITE : Color.BLACK, 0.15f);
        }

        return result;
    }

    private static float contrastRatio(int first, int second) {
        float firstLuminance = relativeLuminance(first);
        float secondLuminance = relativeLuminance(second);
        float lighter = Math.max(firstLuminance, secondLuminance);
        float darker = Math.min(firstLuminance, secondLuminance);
        return (lighter + 0.05f) / (darker + 0.05f);
    }

    private static float relativeLuminance(int color) {
        float red = linearChannel(Color.red(color));
        float green = linearChannel(Color.green(color));
        float blue = linearChannel(Color.blue(color));
        return 0.2126f * red + 0.7152f * green + 0.0722f * blue;
    }

    private static float linearChannel(int channel) {
        float value = channel / 255f;
        return value <= 0.03928f ? value / 12.92f : (float) Math.pow((value + 0.055f) / 1.055f, 2.4f);
    }

    private static int perceivedBrightness(int color) {
        return TerminalColors.getPerceivedBrightnessOfColor(color);
    }

}
