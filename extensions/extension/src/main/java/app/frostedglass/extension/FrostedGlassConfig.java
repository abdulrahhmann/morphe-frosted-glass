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
     * Window background blur radius in pixels (Android 12+ / API 31+).
     */
    public static int getBlurRadius() {
        return 64;
    }

    /**
     * Translucent glass tint color in ARGB format (e.g., 0x8810141C).
     */
    public static int getGlassTintColor() {
        return 0x8810141C;
    }

    /**
     * Target alpha (0-255) for opaque container surfaces so blurred wallpaper shows through.
     * Set to 255 to leave app view backgrounds untouched (window-only glass).
     */
    public static int getSurfaceAlpha() {
        return 155;
    }

    /**
     * Whether to display the system wallpaper behind the app window.
     */
    public static boolean isShowWallpaper() {
        return true;
    }
}
