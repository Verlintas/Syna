package com.syna.app.ui.next.glass

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalView
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.SynaMotion

/**
 * View-level haptics. No vibration permission and no custom effect loops:
 * pressing a control is acknowledged once, releasing a primary action gets a
 * second, lighter tick only when the caller asks for it.
 */
@Stable
class SynaHaptics internal constructor(private val view: View) {
    private fun perform(constant: Int) {
        if (view.isHapticFeedbackEnabled) {
            view.performHapticFeedback(constant)
        }
    }

    fun tap() = perform(HapticFeedbackConstants.KEYBOARD_TAP)

    fun release() = perform(HapticFeedbackConstants.CLOCK_TICK)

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

@Composable
fun rememberSynaHaptics(): SynaHaptics {
    val view = LocalView.current
    return remember(view) { SynaHaptics(view) }
}

/**
 * Shared press physics. The press is short and firm; release springs through a
 * restrained overshoot. The glow is a fixed-position highlight, not a
 * travelling rim: it brightens the top-left of the glass while held and fades
 * out after release. Nothing moves around the edge.
 */
@Stable
class SynaPressState internal constructor(
    val interactionSource: MutableInteractionSource,
    val scale: Animatable<Float, *>,
    val glow: Animatable<Float, *>,
) {
    var releaseTick by mutableIntStateOf(0)
        internal set
}

@Composable
fun rememberSynaPressState(
    enabled: Boolean,
    pressHaptic: Boolean = true,
    releaseHaptic: Boolean = true,
): SynaPressState {
    val reduced = LocalSynaReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptics = rememberSynaHaptics()
    val scale = remember { Animatable(1f) }
    val glow = remember { Animatable(0f) }
    val state = remember(interaction, scale, glow) {
        SynaPressState(interaction, scale, glow)
    }
    var wasPressed by remember { mutableStateOf(false) }

    LaunchedEffect(pressed, enabled) {
        if (!enabled) {
            scale.animateTo(1f, tween(SynaMotion.StateMs))
            glow.animateTo(0f, tween(SynaMotion.StateMs))
            wasPressed = false
            return@LaunchedEffect
        }
        if (pressed) {
            wasPressed = true
            if (pressHaptic) haptics.tap()
            scale.animateTo(
                targetValue = if (reduced) 0.988f else 0.958f,
                animationSpec = tween(SynaMotion.PressMs),
            )
            glow.animateTo(1f, tween(SynaMotion.PressMs))
        } else {
            scale.animateTo(
                targetValue = 1f,
                animationSpec = if (reduced) {
                    spring(dampingRatio = 1f, stiffness = 520f)
                } else {
                    SynaMotion.Release
                },
            )
            glow.animateTo(0f, tween(SynaMotion.GlintMs))
            if (wasPressed) {
                if (releaseHaptic) haptics.release()
                state.releaseTick += 1
                wasPressed = false
            }
        }
    }
    return state
}

/** Applies the press scale at draw time so the glass does not allocate a layer. */
fun Modifier.synaPress(state: SynaPressState): Modifier = drawWithContent {
    val values = state.scale.value
    if (values == 1f) {
        drawContent()
    } else {
        scale(scaleX = values, scaleY = values, pivot = center) {
            this@drawWithContent.drawContent()
        }
    }
}

/** A small convenience for controls that own a press state but not a haptic. */
@Composable
fun rememberSynaTapHaptics(): SynaHaptics = rememberSynaHaptics()
