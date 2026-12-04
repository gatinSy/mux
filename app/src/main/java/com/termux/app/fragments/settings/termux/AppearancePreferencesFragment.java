package com.termux.app.fragments.settings.termux;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceDataStore;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;
import androidx.preference.SeekBarPreference;
import androidx.preference.SwitchPreferenceCompat;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxWallpaperUtils;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxPreferenceConstants.TERMUX_APP;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;

@Keep
public class AppearancePreferencesFragment extends PreferenceFragmentCompat {

    private static final long RELOAD_DEBOUNCE_MILLIS = 150;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mReloadRunnable = () -> {
        Context context = getContext();
        if (context != null) TermuxActivity.updateTermuxActivityStyling(context, false);
    };

    private SwitchPreferenceCompat mWallpaperPreference;
    private SwitchPreferenceCompat mBlurPreference;
    private SeekBarPreference mBlurRadiusPreference;
    private SeekBarPreference mTintIntensityPreference;
    private SwitchPreferenceCompat mExtraKeysBlurPreference;
    private SwitchPreferenceCompat mSessionsBlurPreference;

    private SwitchPreferenceCompat mSmoothCursorPreference;
    private ListPreference mCursorColorPreference;
    private SeekBarPreference mCursorBlinkRatePreference;
    private Preference mCursorBlinkRateResetPreference;
    private SwitchPreferenceCompat mCursorGlowPreference;
    private SeekBarPreference mCursorGlowIntensityPreference;
    private SeekBarPreference mCursorGlowRadiusPreference;
    private SwitchPreferenceCompat mCursorGlowPulsePreference;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        Context context = getContext();
        if (context == null) return;

        PreferenceManager preferenceManager = getPreferenceManager();
        preferenceManager.setPreferenceDataStore(AppearancePreferencesDataStore.getInstance(context));

        setPreferencesFromResource(R.xml.termux_appearance_preferences, rootKey);

        mWallpaperPreference = findPreference(TERMUX_APP.KEY_WALLPAPER_ENABLED);
        mBlurPreference = findPreference(TERMUX_APP.KEY_WALLPAPER_BLUR_ENABLED);
        mBlurRadiusPreference = findPreference(TERMUX_APP.KEY_WALLPAPER_BLUR_RADIUS);
        mTintIntensityPreference = findPreference(TERMUX_APP.KEY_WALLPAPER_TINT_INTENSITY);
        mExtraKeysBlurPreference = findPreference(TERMUX_APP.KEY_WALLPAPER_BLUR_EXTRA_KEYS);
        mSessionsBlurPreference = findPreference(TERMUX_APP.KEY_WALLPAPER_BLUR_SESSIONS_DRAWER);

        mSmoothCursorPreference = findPreference(TERMUX_APP.KEY_CURSOR_SMOOTH_ENABLED);
        mCursorColorPreference = findPreference(TERMUX_APP.KEY_CURSOR_COLOR);
        mCursorBlinkRatePreference = findPreference(TERMUX_APP.KEY_CURSOR_BLINK_RATE);
        mCursorBlinkRateResetPreference = findPreference("cursor_blink_rate_reset");
        mCursorGlowPreference = findPreference(TERMUX_APP.KEY_CURSOR_GLOW_ENABLED);
        mCursorGlowIntensityPreference = findPreference(TERMUX_APP.KEY_CURSOR_GLOW_INTENSITY);
        mCursorGlowRadiusPreference = findPreference(TERMUX_APP.KEY_CURSOR_GLOW_RADIUS);
        mCursorGlowPulsePreference = findPreference(TERMUX_APP.KEY_CURSOR_GLOW_PULSE);

        if (mWallpaperPreference != null) {
            mWallpaperPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                mHandler.post(this::updateEnabledStates);
                reloadWallpaper(false);
                return true;
            });
        }

        if (mBlurPreference != null) {
            mBlurPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                mHandler.post(this::updateEnabledStates);
                reloadWallpaper(false);
                return true;
            });
        }

        if (mBlurRadiusPreference != null) {
            mBlurRadiusPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                reloadWallpaper(true);
                return true;
            });
        }

        if (mTintIntensityPreference != null) {
            mTintIntensityPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                reloadWallpaper(true);
                return true;
            });
        }

        if (mExtraKeysBlurPreference != null) {
            mExtraKeysBlurPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                reloadWallpaper(false);
                return true;
            });
        }

        if (mSessionsBlurPreference != null) {
            mSessionsBlurPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                reloadWallpaper(false);
                return true;
            });
        }

        if (mSmoothCursorPreference != null) {
            mSmoothCursorPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                mHandler.post(this::updateEnabledStates);
                reloadWallpaper(false);
                return true;
            });
        }

        if (mCursorColorPreference != null) {
            mCursorColorPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                reloadWallpaper(false);
                return true;
            });
        }

        if (mCursorBlinkRatePreference != null) {
            mCursorBlinkRatePreference.setOnPreferenceChangeListener((preference, newValue) -> {
                reloadWallpaper(true);
                return true;
            });
        }

        if (mCursorBlinkRateResetPreference != null) {
            mCursorBlinkRateResetPreference.setOnPreferenceClickListener(preference -> {
                Context context = getContext();
                if (context == null) return false;
                int rate = TermuxAppSharedProperties.getProperties().getTerminalCursorBlinkRate();
                AppearancePreferencesDataStore.getInstance(context).putInt(TERMUX_APP.KEY_CURSOR_BLINK_RATE, rate);
                if (mCursorBlinkRatePreference != null) mCursorBlinkRatePreference.setValue(rate);
                reloadWallpaper(false);
                return true;
            });
        }

        if (mCursorGlowPreference != null) {
            mCursorGlowPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                mHandler.post(this::updateEnabledStates);
                reloadWallpaper(false);
                return true;
            });
        }

        if (mCursorGlowIntensityPreference != null) {
            mCursorGlowIntensityPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                reloadWallpaper(true);
                return true;
            });
        }

        if (mCursorGlowRadiusPreference != null) {
            mCursorGlowRadiusPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                reloadWallpaper(true);
                return true;
            });
        }

        if (mCursorGlowPulsePreference != null) {
            mCursorGlowPulsePreference.setOnPreferenceChangeListener((preference, newValue) -> {
                reloadWallpaper(false);
                return true;
            });
        }

        updateEnabledStates();
    }

    @Override
    public void onDestroy() {
        mHandler.removeCallbacks(mReloadRunnable);
        super.onDestroy();
    }

    private void updateEnabledStates() {
        boolean wallpaperEnabled = mWallpaperPreference != null && mWallpaperPreference.isChecked();
        boolean wallpaperAvailable = wallpaperEnabled && TermuxWallpaperUtils.hasWallpaper();
        boolean blurEnabled = wallpaperAvailable && mBlurPreference != null && mBlurPreference.isChecked();

        if (mBlurPreference != null) mBlurPreference.setEnabled(wallpaperAvailable);
        if (mBlurRadiusPreference != null) mBlurRadiusPreference.setEnabled(blurEnabled);
        if (mTintIntensityPreference != null) mTintIntensityPreference.setEnabled(blurEnabled);
        if (mExtraKeysBlurPreference != null) mExtraKeysBlurPreference.setEnabled(true);
        if (mSessionsBlurPreference != null) mSessionsBlurPreference.setEnabled(true);

        boolean smoothCursorEnabled = mSmoothCursorPreference != null && mSmoothCursorPreference.isChecked();
        boolean glowEnabled = smoothCursorEnabled && mCursorGlowPreference != null && mCursorGlowPreference.isChecked();

        if (mCursorColorPreference != null) mCursorColorPreference.setEnabled(smoothCursorEnabled);
        if (mCursorBlinkRatePreference != null) mCursorBlinkRatePreference.setEnabled(smoothCursorEnabled);
        if (mCursorBlinkRateResetPreference != null) mCursorBlinkRateResetPreference.setEnabled(smoothCursorEnabled);
        if (mCursorGlowPreference != null) mCursorGlowPreference.setEnabled(smoothCursorEnabled);
        if (mCursorGlowIntensityPreference != null) mCursorGlowIntensityPreference.setEnabled(glowEnabled);
        if (mCursorGlowRadiusPreference != null) mCursorGlowRadiusPreference.setEnabled(glowEnabled);
        if (mCursorGlowPulsePreference != null) mCursorGlowPulsePreference.setEnabled(glowEnabled);
    }

    private void reloadWallpaper(boolean debounce) {
        mHandler.removeCallbacks(mReloadRunnable);
        if (debounce)
            mHandler.postDelayed(mReloadRunnable, RELOAD_DEBOUNCE_MILLIS);
        else
            mHandler.post(mReloadRunnable);
    }

}

class AppearancePreferencesDataStore extends PreferenceDataStore {

    private final Context mContext;
    private final TermuxAppSharedPreferences mPreferences;

    private static AppearancePreferencesDataStore mInstance;

    private AppearancePreferencesDataStore(Context context) {
        mContext = context;
        mPreferences = TermuxAppSharedPreferences.build(context, true);
    }

    public static synchronized AppearancePreferencesDataStore getInstance(Context context) {
        if (mInstance == null) {
            mInstance = new AppearancePreferencesDataStore(context);
        }
        return mInstance;
    }

    @Override
    public void putBoolean(String key, boolean value) {
        if (mPreferences == null || key == null) return;

        switch (key) {
            case TERMUX_APP.KEY_WALLPAPER_ENABLED:
                mPreferences.setWallpaperEnabled(value);
                break;
            case TERMUX_APP.KEY_WALLPAPER_BLUR_ENABLED:
                mPreferences.setWallpaperBlurEnabled(value);
                break;
            case TERMUX_APP.KEY_WALLPAPER_BLUR_EXTRA_KEYS:
                mPreferences.setWallpaperExtraKeysBlurEnabled(value);
                break;
            case TERMUX_APP.KEY_WALLPAPER_BLUR_SESSIONS_DRAWER:
                mPreferences.setWallpaperSessionsDrawerBlurEnabled(value);
                break;
            case TERMUX_APP.KEY_CURSOR_SMOOTH_ENABLED:
                mPreferences.setSmoothCursorEnabled(value);
                break;
            case TERMUX_APP.KEY_CURSOR_GLOW_ENABLED:
                mPreferences.setCursorGlowEnabled(value);
                break;
            case TERMUX_APP.KEY_CURSOR_GLOW_PULSE:
                mPreferences.setCursorGlowPulseEnabled(value);
                break;
            default:
                break;
        }
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
        if (mPreferences == null || key == null) return defValue;

        switch (key) {
            case TERMUX_APP.KEY_WALLPAPER_ENABLED:
                return mPreferences.isWallpaperEnabled();
            case TERMUX_APP.KEY_WALLPAPER_BLUR_ENABLED:
                return mPreferences.isWallpaperBlurEnabled();
            case TERMUX_APP.KEY_WALLPAPER_BLUR_EXTRA_KEYS:
                return mPreferences.isWallpaperExtraKeysBlurEnabled();
            case TERMUX_APP.KEY_WALLPAPER_BLUR_SESSIONS_DRAWER:
                return mPreferences.isWallpaperSessionsDrawerBlurEnabled();
            case TERMUX_APP.KEY_CURSOR_SMOOTH_ENABLED:
                return mPreferences.isSmoothCursorEnabled();
            case TERMUX_APP.KEY_CURSOR_GLOW_ENABLED:
                return mPreferences.isCursorGlowEnabled();
            case TERMUX_APP.KEY_CURSOR_GLOW_PULSE:
                return mPreferences.isCursorGlowPulseEnabled();
            default:
                return defValue;
        }
    }

    @Override
    public void putString(String key, @Nullable String value) {
        if (mPreferences == null || key == null) return;

        if (TERMUX_APP.KEY_CURSOR_COLOR.equals(key)) {
            mPreferences.setCursorColor(value);
        }
    }

    @Override
    @Nullable
    public String getString(String key, @Nullable String defValue) {
        if (mPreferences == null || key == null) return defValue;

        if (TERMUX_APP.KEY_CURSOR_COLOR.equals(key)) {
            return mPreferences.getCursorColor();
        }
        return defValue;
    }

    @Override
    public void putInt(String key, int value) {
        if (mPreferences == null || key == null) return;

        switch (key) {
            case TERMUX_APP.KEY_WALLPAPER_BLUR_RADIUS:
                mPreferences.setWallpaperBlurRadius(value);
                break;
            case TERMUX_APP.KEY_WALLPAPER_TINT_INTENSITY:
                mPreferences.setWallpaperTintIntensity(value);
                break;
            case TERMUX_APP.KEY_CURSOR_BLINK_RATE:
                mPreferences.setCursorBlinkRate(value);
                break;
            case TERMUX_APP.KEY_CURSOR_GLOW_INTENSITY:
                mPreferences.setCursorGlowIntensity(value);
                break;
            case TERMUX_APP.KEY_CURSOR_GLOW_RADIUS:
                mPreferences.setCursorGlowRadius(value);
                break;
            default:
                break;
        }
    }

    @Override
    public int getInt(String key, int defValue) {
        if (mPreferences == null || key == null) return defValue;

        switch (key) {
            case TERMUX_APP.KEY_WALLPAPER_BLUR_RADIUS:
                return mPreferences.getWallpaperBlurRadius();
            case TERMUX_APP.KEY_WALLPAPER_TINT_INTENSITY:
                return mPreferences.getWallpaperTintIntensity();
            case TERMUX_APP.KEY_CURSOR_BLINK_RATE: {
                int stored = mPreferences.getCursorBlinkRate(Integer.MIN_VALUE);
                if (stored != Integer.MIN_VALUE) return stored;
                return TermuxAppSharedProperties.getProperties().getTerminalCursorBlinkRate();
            }
            case TERMUX_APP.KEY_CURSOR_GLOW_INTENSITY:
                return mPreferences.getCursorGlowIntensity();
            case TERMUX_APP.KEY_CURSOR_GLOW_RADIUS:
                return mPreferences.getCursorGlowRadius();
            default:
                return defValue;
        }
    }

}
