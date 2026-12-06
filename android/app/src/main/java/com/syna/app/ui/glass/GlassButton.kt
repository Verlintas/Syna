package com.syna.app.ui.glass

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalView

/**
 * A light, quick haptic for taps. Send and primary actions use a heavier
 * confirm tick. These are view-level haptics, so no vibration permission is
 * required.
 */
@Composable
fun rememberGlassHaptic(): GlassHaptic {
    val view = LocalView.current
    return remember(view) { GlassHaptic(view) }
}

class GlassHaptic internal constructor(private val view: View) {
    private fun perform(constant: Int) {
        if (view.isHapticFeedbackEnabled) {
            view.performHapticFeedback(constant)
        }
    }

    /** Immediate tick on press-down. */
    fun tick() = perform(HapticFeedbackConstants.KEYBOARD_TAP)

    /** Very light tick as a control settles after release. */
    fun release() = perform(HapticFeedbackConstants.CLOCK_TICK)

    fun tap() = tick()

    fun longPress() = perform(HapticFeedbackConstants.LONG_PRESS)

    fun confirm() {
        val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        perform(feedback)
    }
}

/**
 * Spring press feedback shared by every control. It scales at draw time so a
 * translucent glass surface does not need an extra offscreen layer.
 */
@Composable
fun Modifier.glassPress(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.955f,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (pressed) {
            tween(durationMillis = 65, easing = LinearEasing)
        } else {
            spring(dampingRatio = 0.52f, stiffness = 700f)
        },
        label = "glass-press",
    )
    return this.drawWithContent {
        if (scale == 1f) {
            drawContent()
        } else {
            scale(scaleX = scale, scaleY = scale, pivot = center) {
                this@drawWithContent.drawContent()
            }
        }
    }
}

/** Sun/moon control; a small glass button in the top-right of Chats and Profile. */
@Composable
fun GlassThemeToggle(
    dark: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassIconButton(
        icon = if (dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
        contentDescription = if (dark) "Switch to light mode" else "Switch to dark mode",
        onClick = onToggle,
        modifier = modifier,
        tint = LocalGlassColors.current.ink,
        onClickLabel = if (dark) "Switch to light mode" else "Switch to dark mode",
        onLongClick = onToggle,
        onLongClickLabel = "Hold to switch theme",
    )
}
