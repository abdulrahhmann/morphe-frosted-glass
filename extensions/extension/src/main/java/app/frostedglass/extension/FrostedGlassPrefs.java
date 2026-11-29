package app.frostedglass.extension;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Persistent in-app settings for Universal Frosted Glass.
 */
final class FrostedGlassPrefs {

    private static final String PREFS_NAME = "frosted_glass_prefs";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_BLUR_RADIUS = "blur_radius";
    private static final String KEY_OPACITY_PERCENT = "opacity_percent";
    private static final String KEY_TINT_COLOR = "tint_color";
    private static final String KEY_SHOW_WALLPAPER = "show_wallpaper";
    private static final String KEY_USE_LOCKSCREEN = "use_lockscreen_wallpaper";
    private static final String KEY_SHOW_FLOATING_BUTTON = "show_floating_button";
    private static final String KEY_BUTTON_Y_FRACTION = "button_y_fraction";

    static final int DEFAULT_BLUR_RADIUS = 40;
    static final int MAX_BLUR_RADIUS = 160;
    static final int DEFAULT_OPACITY_PERCENT = 25;
    static final int DEFAULT_TINT_COLOR = 0x3310141C;

    static final String[] TINT_NAMES = {
            "Dark", "Midnight", "Light", "Smoke", "Ocean", "Clear"
    };
    static final int[] TINT_COLORS = {
            0x3310141C,
            0x59080A0F,
            0x40F2F5FA,
            0x401A1614,
            0x400B1C2C,
            0x00000000
    };

    private FrostedGlassPrefs() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    static int getBlurRadius(Context context) {
        int v = prefs(context).getInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS);
        return Math.max(0, Math.min(MAX_BLUR_RADIUS, v));
    }

    static void setBlurRadius(Context context, int radiusPx) {
        int clamped = Math.max(0, Math.min(MAX_BLUR_RADIUS, radiusPx));
        prefs(context).edit().putInt(KEY_BLUR_RADIUS, clamped).apply();
    }

    static int getOpacityPercent(Context context) {
        int v = prefs(context).getInt(KEY_OPACITY_PERCENT, DEFAULT_OPACITY_PERCENT);
        return Math.max(0, Math.min(100, v));
    }

    static void setOpacityPercent(Context context, int percent) {
        int clamped = Math.max(0, Math.min(100, percent));
        prefs(context).edit().putInt(KEY_OPACITY_PERCENT, clamped).apply();
    }

    static int getTintColor(Context context) {
        return prefs(context).getInt(KEY_TINT_COLOR, DEFAULT_TINT_COLOR);
    }

    static void setTintColor(Context context, int color) {
        prefs(context).edit().putInt(KEY_TINT_COLOR, color).apply();
    }

    static boolean isShowWallpaper(Context context) {
        return prefs(context).getBoolean(KEY_SHOW_WALLPAPER, true);
    }

    static void setShowWallpaper(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW_WALLPAPER, show).apply();
    }

    static boolean isUseLockscreenWallpaper(Context context) {
        return prefs(context).getBoolean(KEY_USE_LOCKSCREEN, true);
    }

    static void setUseLockscreenWallpaper(Context context, boolean useLockscreen) {
        prefs(context).edit().putBoolean(KEY_USE_LOCKSCREEN, useLockscreen).apply();
    }

    static boolean isShowFloatingButton(Context context) {
        return prefs(context).getBoolean(KEY_SHOW_FLOATING_BUTTON, true);
    }

    static void setShowFloatingButton(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW_FLOATING_BUTTON, show).apply();
    }

    static float getButtonYFraction(Context context) {
        float v = prefs(context).getFloat(KEY_BUTTON_Y_FRACTION, 0.45f);
        return Math.max(0.08f, Math.min(0.88f, v));
    }

    static void setButtonYFraction(Context context, float fraction) {
        float clamped = Math.max(0.08f, Math.min(0.88f, fraction));
        prefs(context).edit().putFloat(KEY_BUTTON_Y_FRACTION, clamped).apply();
    }

    static void reset(Context context) {
        prefs(context).edit()
                .putBoolean(KEY_ENABLED, true)
                .putInt(KEY_BLUR_RADIUS, DEFAULT_BLUR_RADIUS)
                .putInt(KEY_OPACITY_PERCENT, DEFAULT_OPACITY_PERCENT)
                .putInt(KEY_TINT_COLOR, DEFAULT_TINT_COLOR)
                .putBoolean(KEY_SHOW_WALLPAPER, true)
                .putBoolean(KEY_USE_LOCKSCREEN, true)
                .putBoolean(KEY_SHOW_FLOATING_BUTTON, true)
                .apply();
    }
}
