package dev.syna.servergui.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertTrue

/** Guards the WCAG contrast floors documented beside the palette tokens. */
class SynaColorsContrastTest {
    private fun channel(component: Int): Double {
        val srgb = component / 255.0
        return if (srgb <= 0.04045) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Color): Double {
        val argb = color.toArgb()
        return 0.2126 * channel((argb shr 16) and 0xFF) +
            0.7152 * channel((argb shr 8) and 0xFF) +
            0.0722 * channel(argb and 0xFF)
    }

    private fun contrast(foreground: Color, background: Color): Double {
        val lighter = maxOf(luminance(foreground), luminance(background))
        val darker = minOf(luminance(foreground), luminance(background))
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun assertContrastAtLeast(
        minimum: Double,
        foreground: Color,
        background: Color,
        label: String,
    ) {
        val ratio = contrast(foreground, background)
        assertTrue(ratio >= minimum, "$label contrast $ratio is below $minimum")
    }

    @Test
    fun faintTextMeetsAaOnEveryCardSurface() {
        assertContrastAtLeast(4.5, SynaColors.Faint, SynaColors.Surface, "Faint on Surface")
        assertContrastAtLeast(4.5, SynaColors.Faint, SynaColors.Background, "Faint on Background")
        assertContrastAtLeast(4.5, SynaColors.Faint, SynaColors.SurfaceRaised, "Faint on SurfaceRaised")
        assertContrastAtLeast(4.5, SynaColors.Muted, SynaColors.Surface, "Muted on Surface")
    }

    @Test
    fun faintStaysQuieterThanMuted() {
        val faint = contrast(SynaColors.Faint, SynaColors.Surface)
        val muted = contrast(SynaColors.Muted, SynaColors.Surface)
        assertTrue(faint < muted, "Faint ($faint) should stay dimmer than Muted ($muted)")
    }

    @Test
    fun focusRingMeetsNonTextContrast() {
        assertContrastAtLeast(3.0, SynaColors.FocusRing, SynaColors.Surface, "Focus ring on Surface")
        assertContrastAtLeast(3.0, SynaColors.FocusRing, SynaColors.Background, "Focus ring on Background")
        assertContrastAtLeast(3.0, SynaColors.FocusRing, SynaColors.SurfaceRaised, "Focus ring on SurfaceRaised")
    }
}
