package dev.emufleet.core.avd

/**
 * A screen in its natural orientation: [width] x [height] pixels at [density] dpi.
 * Tablets are naturally landscape (wider than tall), phones portrait.
 */
data class Screen(val width: Int, val height: Int, val density: Int) {
    /**
     * Android's "smallest width" in dp; 600 and above is a tablet. A device whose density could not
     * be read has no dp size at all, so it is reported as 0 (a phone) instead of dividing by zero.
     */
    val smallestWidthDp: Int get() = if (density <= 0) 0 else minOf(width, height) * 160 / density
    val isTablet: Boolean get() = smallestWidthDp >= 600
    val isLandscape: Boolean get() = width > height

    fun isValid(): Boolean = width in MIN_SIDE..MAX_SIDE && height in MIN_SIDE..MAX_SIDE && density in MIN_DENSITY..MAX_DENSITY

    companion object {
        const val MIN_SIDE = 320
        const val MAX_SIDE = 4096
        const val MIN_DENSITY = 120
        const val MAX_DENSITY = 640
    }
}

/** Ready-made screens for new instances, modeled on common real devices. */
enum class DevicePreset(val label: String, val description: String, val screen: Screen) {
    PHONE("Phone", "6.4\" · 1080×2400", Screen(1080, 2400, 420)),
    LARGE_PHONE("Large phone", "6.8\" · 1440×3120", Screen(1440, 3120, 560)),
    SMALL_TABLET("Small tablet", "8\" · 1920×1200", Screen(1920, 1200, 240)),
    TABLET("Tablet", "11\" · 2560×1600", Screen(2560, 1600, 320)),
    ;

    companion object {
        /** The preset matching [screen], or null when it is a custom size. */
        fun of(screen: Screen): DevicePreset? = entries.firstOrNull { it.screen == screen }
    }
}
