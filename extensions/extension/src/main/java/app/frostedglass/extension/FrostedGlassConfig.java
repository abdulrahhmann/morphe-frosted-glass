package app.frostedglass.extension;

/**
 * Compile-time / patch-time configuration holders.
 * Each getter's return value is replaced by FrostedGlassPatch via Morphe's returnEarly().
 */
@SuppressWarnings("unused")
public final class FrostedGlassConfig {

    private FrostedGlassConfig() {
    }

    /**
     * Compositor blur radius in pixels (Android 12+ / API 31+).
     */
    public static int getBlurRadius() {
        return 40;
    }

    /**
     * Subtle glass tint color in ARGB format (e.g., 0x3310141C for ~20% dark frost).
     */
    public static int getGlassTintColor() {
        return 0x3310141C;
    }

    /**
     * Surface opacity percentage (0-100) for opaque app container backgrounds.
     * Lower values let more of the real-time frosted glass blur shine through.
     */
    public static int getOpacityPercent() {
        return 25;
    }

    /**
     * Whether to display the system wallpaper behind the app window.
     */
    public static boolean isShowWallpaper() {
        return true;
    }
}
