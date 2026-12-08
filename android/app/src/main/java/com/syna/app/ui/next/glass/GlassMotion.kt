package com.syna.app.ui.next.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.SynaMotion
import kotlinx.coroutines.delay

/**
 * A one-shot reveal for content that appears as a result of navigation or a
 * state change. The motion is transform/alpha only; it never changes layout.
 *
 * Interactive transitions are deliberately at or above
 * [SynaMotion.InteractiveMinMs]; reduced motion starts at the settled frame.
 */
@Composable
fun Modifier.synaReveal(
    enabled: Boolean = true,
    fromScale: Float = 0.98f,
    fromAlpha: Float = 0f,
    rise: Dp = 8.dp,
    delayMs: Int = 0,
): Modifier {
    val reduced = LocalSynaReducedMotion.current
    val progress = remember { Animatable(if (reduced || !enabled) 1f else 0f) }
    LaunchedEffect(enabled, reduced, delayMs) {
        if (!enabled || reduced) {
            progress.snapTo(1f)
        } else {
            progress.snapTo(0f)
            if (delayMs > 0) delay(delayMs.toLong())
            progress.animateTo(1f, SynaMotion.Reveal)
        }
    }
    val density = LocalDensity.current
    return this.graphicsLayer {
        val value = progress.value
        alpha = fromAlpha + (1f - fromAlpha) * value
        scaleX = fromScale + (1f - fromScale) * value
        scaleY = scaleX
        translationY = (1f - value) * with(density) { rise.toPx() }
    }
}

/**
 * A static accent halo, used sparingly on primary controls and the QR frame.
 * This is a colored elevation shadow, not a looping pulse or a travelling rim.
 *
 * When [progress] is supplied, the shadow breathes with the caller's press
 * value: at rest it stays at a low 28% elevation and rises to full elevation
 * over the 260ms press transition. No layer animation runs while idle.
 */
@Composable
fun Modifier.synaAccentGlow(
    shape: Shape,
    color: Color = LocalSynaColors.current.accent,
    elevation: Dp = 18.dp,
    alpha: Float = 0.38f,
    progress: (() -> Float)? = null,
): Modifier {
    val density = LocalDensity.current
    if (alpha <= 0f) return this
    if (progress == null) {
        return this.shadow(
            elevation = elevation,
            shape = shape,
            clip = false,
            ambientColor = color.copy(alpha = alpha),
            spotColor = color.copy(alpha = alpha),
        )
    }
    return this.graphicsLayer {
        val p = progress().coerceIn(0f, 1f)
        clip = false
        this.shape = shape
        shadowElevation = with(density) { (elevation * (0.28f + 0.72f * p)).toPx() }
        ambientShadowColor = color.copy(alpha = alpha)
        spotShadowColor = color.copy(alpha = alpha)
    }
}
