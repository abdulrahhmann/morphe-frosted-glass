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
            "Invalid Glass tint hex color '$input'. Expected #AARRGGBB (e.g. #3310141C) or #RRGGBB."
        )
    val hex = match.groupValues[1]
    val argbHex = if (hex.length == 6) "33$hex" else hex
    return argbHex.toLong(16).toInt()
}

@Suppress("unused")
val universalFrostedGlassPatch = patch(
    name = "Universal frosted glass",
    description = "Applies a real-time Android 12+ compositor frosted glass blur effect (BackgroundBlurDrawable) to any Android app.",
    default = false
) {
    // Omitting compatibleWith(...) makes this a universal Morphe patch applicable to any app.
    extendWith("extensions/frosted-glass.mpe")

    val blurLevelOption = intOption(
        key = "blurLevel",
        default = 40,
        values = mapOf(
            "Off (0px - translucent only)" to 0,
            "Light (20px)" to 20,
            "Medium (40px)" to 40,
            "Strong (70px)" to 70,
            "Heavy (110px)" to 110,
            "Ultra (160px)" to 160,
        ),
        title = "Blur level (0-160 px)",
        description = "Controls the real-time frosted glass blur intensity in pixels on Android 12+ (API 31+). Pick a preset or enter any custom value from 0 to 160.",
        required = true,
    )

    val opacityPercentOption = intOption(
        key = "opacityPercent",
        default = 25,
        values = mapOf(
            "Clear glass (10%)" to 10,
            "Frosted (25%)" to 25,
            "Balanced (40%)" to 40,
            "Tinted (60%)" to 60,
            "Subtle (80%)" to 80,
            "Window only (100%)" to 100,
        ),
        title = "Surface opacity (0-100%)",
        description = "Opacity of opaque app backgrounds so the blurred backdrop shows through. Lower values (15-30%) look most like frosted glass.",
        required = true,
    )

    val glassTintOption = stringOption(
        key = "glassTint",
        default = "#3310141C",
        values = mapOf(
            "Dark Frost (20%)" to "#3310141C",
            "Midnight Glass (35%)" to "#59080A0F",
            "Light Frost (25%)" to "#40F2F5FA",
            "Warm Smoke (25%)" to "#401A1614",
            "Ocean Ice (25%)" to "#400B1C2C",
            "Pure Clear (0%)" to "#00000000",
        ),
        title = "Glass tint color",
        description = "Subtle translucent tint in #AARRGGBB hex format layered over the real-time blur.",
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
        val blurRadius = blurLevelOption.value!!.coerceIn(0, 160)
        val opacityPercent = opacityPercentOption.value!!.coerceIn(0, 100)
        val glassTintColor = parseArgbHex(glassTintOption.value!!)
        val showWallpaper = showWallpaperOption.value!!

        // 1. Bake user options directly into FrostedGlassConfig bytecode.
        val configClass = mutableClassDefBy(EXTENSION_CONFIG_CLASS)
        configClass.methods.forEach { method ->
            when (method.name) {
                "getBlurRadius" -> method.returnEarly(blurRadius)
                "getOpacityPercent" -> method.returnEarly(opacityPercent)
                "getGlassTintColor" -> method.returnEarly(glassTintColor)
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
