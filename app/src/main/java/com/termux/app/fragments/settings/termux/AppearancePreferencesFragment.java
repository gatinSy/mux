package com.termux.app.fragments.settings.termux;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Keep;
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
        if (mExtraKeysBlurPreference != null) mExtraKeysBlurPreference.setEnabled(wallpaperAvailable);
        if (mSessionsBlurPreference != null) mSessionsBlurPreference.setEnabled(wallpaperAvailable);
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
            default:
                return defValue;
        }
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
            default:
                return defValue;
        }
    }

}
