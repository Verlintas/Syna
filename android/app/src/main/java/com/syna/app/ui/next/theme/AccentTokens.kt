package com.syna.app.ui.next.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Accent palettes.
 *
 * A palette is cyclic: the last stop flows back into the first. The fallback
 * gradient therefore duplicates the first colour at the end, and the AGSL
 * shader wraps with `fract(t)`. No phase reset is needed at the loop boundary
 * because the colour field at t = 1 is exactly the field at t = 0.
 *
 * Literal colours are legal only in the theme package; the shader generator
 * reads these stop lists rather than declaring its own hex values.
 */
internal object SynaAccentTokens {
    private val RainbowDark = listOf(
        Color(0xFF59E3FF),
        Color(0xFF5B8CFF),
        Color(0xFFA46BFF),
        Color(0xFFFF64C8),
        Color(0xFFFF7A59),
        Color(0xFFFFD166),
        Color(0xFF6EF2C0),
    )

    private val RainbowLight = listOf(
        Color(0xFF007F9F),
        Color(0xFF315BFF),
        Color(0xFF7A3BFF),
        Color(0xFFD61F8E),
        Color(0xFFE24A2B),
        Color(0xFFAA7000),
        Color(0xFF00876B),
    )

    private val EmberDark = listOf(
        Color(0xFFFF7A59),
        Color(0xFFFF9F43),
        Color(0xFFFFD166),
        Color(0xFFFF6B6B),
    )

    private val EmberLight = listOf(
        Color(0xFFE04A2E),
        Color(0xFFD97A00),
        Color(0xFFB88A00),
        Color(0xFFC42D45),
    )

    private val AuroraDark = listOf(
        Color(0xFF58F0D0),
        Color(0xFF43C6FF),
        Color(0xFF6B7BFF),
        Color(0xFFB06BFF),
    )

    private val AuroraLight = listOf(
        Color(0xFF008A75),
        Color(0xFF0078B8),
        Color(0xFF3B4EDB),
        Color(0xFF7A3BFF),
    )

    private val MonoDark = listOf(
        Color(0xFFF7F7F8),
        Color(0xFFC9CBD2),
        Color(0xFF8D9099),
        Color(0xFFE2E3E7),
    )

    private val MonoLight = listOf(
        Color(0xFF111214),
        Color(0xFF4A4D55),
        Color(0xFF8A8D96),
        Color(0xFF303238),
    )

    private val RainbowUnreadDark = listOf(
        Color(0xFFB9F6FF),
        Color(0xFFD5C8FF),
        Color(0xFFFFD1F0),
        Color(0xFFFFD6CC),
        Color(0xFFFFE9B8),
    )

    private val RainbowUnreadLight = listOf(
        Color(0xFFA8EAFF),
        Color(0xFFCBB8FF),
        Color(0xFFFFC1E8),
        Color(0xFFFFC9BF),
        Color(0xFFFFE3A3),
    )

    fun stops(accent: SynaAccent, dark: Boolean): List<Color> = when (accent) {
        SynaAccent.RAINBOW -> if (dark) RainbowDark else RainbowLight
        SynaAccent.EMBER -> if (dark) EmberDark else EmberLight
        SynaAccent.AURORA -> if (dark) AuroraDark else AuroraLight
        SynaAccent.MONO -> if (dark) MonoDark else MonoLight
    }

    fun scheme(accent: SynaAccent, dark: Boolean): SynaAccentColors {
        val stops = stops(accent, dark)
        val primary = stops[stops.size / 2]
        val secondary = stops[(stops.size / 2 + 1) % stops.size]
        val onAccent = when {
            !dark -> Color(0xFFFFFFFF)
            else -> Color(0xFF111214)
        }
        val unreadStops = when (accent) {
            SynaAccent.RAINBOW -> if (dark) RainbowUnreadDark else RainbowUnreadLight
            else -> stops + stops.first()
        }
        val unreadInk = if (accent == SynaAccent.RAINBOW) {
            Color(0xFF111214)
        } else {
            onAccent
        }
        return SynaAccentColors(
            accent = accent,
            stops = stops,
            primary = primary,
            secondary = secondary,
            onAccent = onAccent,
            unreadStops = unreadStops,
            unreadInk = unreadInk,
        )
    }

    /**
     * The tiled fallback palette. The duplicate first stop closes the tile so a
     * `TileMode.Repeated` gradient has no visible seam. It is static on API
     * below 33, which is explicitly allowed by the design contract.
     */
    fun tiledStops(accent: SynaAccent, dark: Boolean): List<Color> {
        val stops = stops(accent, dark)
        return stops + stops.first()
    }
}

/**
 * A small immutable snapshot used by the appearance gallery and by future
 * settings screens. It deliberately contains no Compose state.
 */
@Immutable
data class SynaAccentChoice(
    val accent: SynaAccent,
    val label: String,
    val description: String,
) {
    companion object {
        val all: List<SynaAccentChoice> = SynaAccent.options.map {
            SynaAccentChoice(it, it.label, it.description)
        }
    }
}
