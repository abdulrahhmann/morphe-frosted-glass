package app.frostedglass.patches.universal

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.booleanOption
import app.morphe.patcher.patch.intOption
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.packageMetadata
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceXml
import app.morphe.patcher.patch.stringOption
import app.morphe.patcher.util.returnEarly

private const val EXTENSION_CONFIG_CLASS = "Lapp/frostedglass/extension/FrostedGlassConfig;"
private const val INIT_PROVIDER_CLASS = "app.frostedglass.extension.FrostedGlassInitProvider"

private val HEX_COLOR_REGEX = Regex("^#?([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")

private fun parseArgbHex(input: String): Int {
    val match = HEX_COLOR_REGEX.matchEntire(input.trim())
        ?: throw PatchException(
            "Invalid Glass tint hex color '$input'. Expected #AARRGGBB (e.g. #8810141C) or #RRGGBB."
        )
    val hex = match.groupValues[1]
    val argbHex = if (hex.length == 6) "88$hex" else hex
    return argbHex.toLong(16).toInt()
}

@Suppress("unused")
val universalFrostedGlassPatch = patch(
    name = "Universal frosted glass",
    description = "Applies a real-time frosted glass / translucent blur UI effect to any Android app (real blur requires Android 12+).",
    default = false
) {
    // Omitting compatibleWith(...) makes this a universal Morphe patch applicable to any app.
    extendWith("extensions/frosted-glass.mpe")

    val blurLevelOption = intOption(
        key = "blurLevel",
        default = 64,
        values = mapOf(
            "Off (0px - translucent only)" to 0,
            "Light (20px)" to 20,
            "Subtle (40px)" to 40,
            "Medium (64px)" to 64,
            "Strong (100px)" to 100,
            "Heavy (140px)" to 140,
            "Ultra (200px)" to 200,
        ),
        title = "Blur level (0-300 px)",
        description = "Controls the frosted glass blur intensity in pixels on Android 12+ (API 31+). Pick a preset or enter any custom value from 0 to 300.",
        required = true,
    )

    val glassTintOption = stringOption(
        key = "glassTint",
        default = "#8810141C",
        values = mapOf(
            "Dark Frost" to "#8810141C",
            "Midnight Obsidian" to "#A6080A0F",
            "Light Frost" to "#78F2F5FA",
            "Warm Smoke" to "#881A1614",
            "Ocean Ice" to "#800B1C2C",
            "Clear Glass" to "#33000000",
        ),
        title = "Glass tint color",
        description = "Semi-transparent tint color in #AARRGGBB hex format layered over the blurred background.",
        required = true,
    )

    val surfaceAlphaOption = intOption(
        key = "surfaceAlpha",
        default = 155,
        values = mapOf(
            "Very transparent (100)" to 100,
            "Balanced (155)" to 155,
            "Subtle (205)" to 205,
            "Window only (255)" to 255,
        ),
        title = "Surface opacity (0-255)",
        description = "Maximum opacity for opaque app container backgrounds so the frosted glass shows through. Use 255 to leave app view backgrounds untouched.",
        required = true,
    )

    val showWallpaperOption = booleanOption(
        key = "showWallpaper",
        default = true,
        title = "Show wallpaper behind app",
        description = "Displays your home screen wallpaper blurred behind the app window.",
        required = true,
    )

    execute {
        val blurRadius = blurLevelOption.value!!.coerceIn(0, 300)
        val glassTintColor = parseArgbHex(glassTintOption.value!!)
        val surfaceAlpha = surfaceAlphaOption.value!!.coerceIn(0, 255)
        val showWallpaper = showWallpaperOption.value!!

        // 1. Bake user options directly into FrostedGlassConfig bytecode.
        val configClass = mutableClassDefBy(EXTENSION_CONFIG_CLASS)
        configClass.methods.forEach { method ->
            when (method.name) {
                "getBlurRadius" -> method.returnEarly(blurRadius)
                "getGlassTintColor" -> method.returnEarly(glassTintColor)
                "getSurfaceAlpha" -> method.returnEarly(surfaceAlpha)
                "isShowWallpaper" -> method.returnEarly(showWallpaper)
            }
        }

        // 2. Register FrostedGlassInitProvider in AndroidManifest.xml so the hook initializes
        //    automatically in any app without needing app-specific fingerprints.
        resourceXml("AndroidManifest.xml").use { manifest ->
            val application = manifest.elements("application").firstOrNull()
                ?: throw PatchException("AndroidManifest.xml is missing an <application> element.")

            val alreadyRegistered = manifest.elements("provider").any {
                it.attribute("android:name") == INIT_PROVIDER_CLASS
            }

            if (!alreadyRegistered) {
                val authority = "${packageMetadata.packageName}.frostedglass.init"
                application.appendChild("provider") {
                    setAttribute("android:name", INIT_PROVIDER_CLASS)
                    setAttribute("android:authorities", authority)
                    setAttribute("android:exported", "false")
                    setAttribute("android:initOrder", "999")
                }
            }
        }
    }
}
