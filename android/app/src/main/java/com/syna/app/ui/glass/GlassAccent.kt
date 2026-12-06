package com.syna.app.ui.glass

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.syna.app.ui.isReducedMotion

/**
 * Theme colours for controls. They are brushes, never panel fills: the lens,
 * rim, specular and press response of the glass stay exactly as they are and
 * only the surface tint becomes the accent.
 */
fun glassAccentColors(accent: GlassAccent, dark: Boolean): List<Color> = when (accent) {
    GlassAccent.RAINBOW -> if (dark) {
        listOf(
            Color(0xFF4DE1FF),
            Color(0xFF7C5CFF),
            Color(0xFFC44BFF),
            Color(0xFFFF4F9A),
            Color(0xFFFF6B5F),
            Color(0xFFFFD08A),
            Color(0xFF7DF9D2),
            Color(0xFF4DE1FF),
        )
    } else {
        listOf(
            Color(0xFF0B96BF),
            Color(0xFF7C5CFF),
            Color(0xFFC44BFF),
            Color(0xFFFF4F9A),
            Color(0xFFFF5F52),
            Color(0xFFFFC46B),
            Color(0xFF17B394),
            Color(0xFF0B96BF),
        )
    }

    GlassAccent.EMBER -> if (dark) {
        listOf(Color(0xFFFF6B5F), Color(0xFFFF9D4D), Color(0xFFFFD08A))
    } else {
        listOf(Color(0xFFFF5F52), Color(0xFFFF9D4D), Color(0xFFFFC46B))
    }

    GlassAccent.AURORA -> if (dark) {
        listOf(Color(0xFF4DE1FF), Color(0xFF7C5CFF), Color(0xFFC44BFF))
    } else {
        listOf(Color(0xFF0B96BF), Color(0xFF7C5CFF), Color(0xFFA855F7))
    }

    GlassAccent.MONO -> if (dark) {
        listOf(Color(0xFFF5F5F7), Color(0xFFA9A9B2))
    } else {
        listOf(Color(0xFF111214), Color(0xFF5A5B63))
    }
}

/** Ink that stays legible on the accent fill. Nearly black on all colour. */
fun glassAccentInk(accent: GlassAccent, dark: Boolean): Color = when {
    accent == GlassAccent.MONO && !dark -> Color(0xFFF7F7F8)
    else -> Color(0xFF0B0B0C)
}

/**
 * Pastel rainbow for count pills: the dark count stays readable on the light
 * wash. Other accents use their own gradient.
 */
fun glassUnreadColors(accent: GlassAccent, dark: Boolean): List<Color> = when (accent) {
    GlassAccent.RAINBOW -> if (dark) {
        listOf(
            Color(0xFFB9F6FF),
            Color(0xFFD5C8FF),
            Color(0xFFFFD1F0),
            Color(0xFFFFD6CC),
            Color(0xFFFFE9B8),
        )
    } else {
        listOf(
            Color(0xFFA8EAFF),
            Color(0xFFCBB8FF),
            Color(0xFFFFC1E8),
            Color(0xFFFFC9BF),
            Color(0xFFFFE3A3),
        )
    }

    else -> glassAccentColors(accent, dark)
}

fun glassUnreadInk(accent: GlassAccent, dark: Boolean): Color =
    if (accent == GlassAccent.RAINBOW) Color(0xFF0B0B0C) else glassAccentInk(accent, dark)

/**
 * The flowing theme-colour brush. Rainbow animates over ~7 seconds; the other
 * accents are calm, static gradients. Reduced motion freezes rainbow.
 *
 * The phase is read here, in composition, so call this inside the small control
 * that paints it (never around a whole screen) to keep the rest of the UI
 * still.
 */
@Composable
fun rememberGlassAccentBrush(
    accent: GlassAccent,
    dark: Boolean,
): Brush {
    val reduced = isReducedMotion()
    val moving = accent == GlassAccent.RAINBOW && !reduced
    val phase: Float = if (moving) {
        val transition = rememberInfiniteTransition(label = "accent-flow")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = GlassMotion.ACCENT_MS,
                    easing = LinearEasing,
                ),
            ),
            label = "accent-flow-phase",
        )
        value
    } else {
        0.58f
    }
    val colors = glassAccentColors(accent, dark)
    val span = 300f
    val startX = -span * 0.5f + phase * span
    return remember(accent, dark, phase, reduced) {
        Brush.linearGradient(
            colors = colors,
            start = Offset(startX, 0f),
            end = Offset(startX + span, span),
        )
    }
}

/** Full-spectrum preview for the appearance chips. */
@Composable
fun rememberGlassAccentChipBrush(
    accent: GlassAccent,
    dark: Boolean,
): Brush {
    val colors = glassAccentColors(accent, dark)
    return remember(accent, dark) { Brush.sweepGradient(colors) }
}

/** Static pastel wash for unread counts and the nav cue. */
@Composable
fun rememberGlassUnreadBrush(
    accent: GlassAccent,
    dark: Boolean,
): Brush {
    val colors = glassUnreadColors(accent, dark)
    return remember(accent, dark) { Brush.horizontalGradient(colors) }
}
