package com.syna.app.ui.next.glass

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.SynaMotion
import kotlinx.coroutines.flow.collect

/**
 * View-level haptics. No vibration permission and no custom effect loops.
 *
 * The vocabulary is intentionally small and semantic: a light tap acknowledges
 * a press, a selection tick marks a step, a toggle marks a two-state change,
 * confirm marks a committed action, warn marks a destructive arm/choice and
 * reject marks validation failure. Callers must issue exactly one of these per
 * intentional action.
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

    /** A committed action: send, choose, finish. */
    fun confirm() {
        val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        perform(feedback)
    }

    /** A rejected action: wrong PIN, failed validation, refused gesture. */
    fun reject() {
        val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        perform(feedback)
    }

    /** A destructive warning before the action commits. */
    fun warn() {
        val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        perform(feedback)
    }

    /** A two-state change: switch, checkbox, filter chip. */
    fun toggle(on: Boolean) {
        val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        perform(feedback)
    }

    /** One step of a selection: radio, tab, nav destination, slider step. */
    fun selectionTick() = perform(HapticFeedbackConstants.CLOCK_TICK)
}

@Composable
fun rememberSynaHaptics(): SynaHaptics {
    val view = LocalView.current
    return remember(view) { SynaHaptics(view) }
}

/**
 * Shared press physics. The pressed state and its haptic start on the first
 * frame of the gesture; the visible scale and light settle over
 * [SynaMotion.PressMs]. Release springs back; cancel returns to rest without a
 * release tick, so a scroll that starts on a control never buzzes on lift.
 *
 * The glow is a fixed-position highlight, not a travelling rim: it brightens
 * the top-left of the glass while held and fades out after release.
 */
@Stable
class SynaPressState internal constructor(
    val interactionSource: MutableInteractionSource,
    val scale: Animatable<Float, *>,
    val glow: Animatable<Float, *>,
) {
    /** True from the press event until release or cancel, for tint/alpha. */
    var pressed by mutableStateOf(false)
        internal set

    var releaseTick by mutableIntStateOf(0)
        internal set
}

@Composable
fun rememberSynaPressState(
    enabled: Boolean,
    pressHaptic: Boolean = true,
    releaseHaptic: Boolean = false,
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
    var acceptedPress by remember { mutableStateOf(false) }

    // Haptic and release accounting needs the concrete interaction type:
    // Release is an intentional lift, Cancel is a scroll/gesture takeover.
    LaunchedEffect(interaction, enabled, pressHaptic, releaseHaptic) {
        interaction.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> {
                    if (enabled) {
                        acceptedPress = true
                        state.pressed = true
                        if (pressHaptic) haptics.tap()
                    }
                }
                is PressInteraction.Release -> {
                    if (enabled && acceptedPress) {
                        state.releaseTick += 1
                        if (releaseHaptic) haptics.release()
                    }
                    acceptedPress = false
                    state.pressed = false
                }
                is PressInteraction.Cancel -> {
                    acceptedPress = false
                    state.pressed = false
                }
            }
        }
    }

    LaunchedEffect(pressed, enabled, reduced) {
        if (!enabled) {
            acceptedPress = false
            state.pressed = false
            if (reduced) {
                scale.snapTo(1f)
                glow.snapTo(0f)
            } else {
                scale.animateTo(1f, tween(SynaMotion.StateMs))
                glow.animateTo(0f, tween(SynaMotion.StateMs))
            }
            return@LaunchedEffect
        }
        if (pressed) {
            if (reduced) {
                // Reduced motion snaps the transform; the pressed state is
                // still visible because the tint/rim change immediately.
                scale.snapTo(0.988f)
                glow.snapTo(1f)
            } else {
                scale.animateTo(
                    targetValue = 0.958f,
                    animationSpec = tween(SynaMotion.PressMs),
                )
                glow.animateTo(1f, tween(SynaMotion.PressMs))
            }
        } else {
            if (reduced) {
                scale.snapTo(1f)
                glow.snapTo(0f)
            } else {
                scale.animateTo(
                    targetValue = 1f,
                    animationSpec = SynaMotion.Release,
                )
                glow.animateTo(0f, tween(SynaMotion.GlintMs))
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

/**
 * The shared focus ring: a 2dp accent outline that grows in over the same
 * 260ms state transition as every other control. `border` draws inside the
 * element's bounds, so the ring never clips at 320dp.
 */
@Composable
fun Modifier.synaFocusRing(
    visible: Boolean,
    shape: Shape,
    color: Color = LocalSynaColors.current.accent,
    width: Dp = 2.dp,
): Modifier {
    val reduced = LocalSynaReducedMotion.current
    val alphaSpec = if (reduced) {
        tween<Float>(1)
    } else {
        tween(SynaMotion.StateMs, easing = SynaMotion.Standard)
    }
    val widthSpec = if (reduced) {
        tween<Dp>(1)
    } else {
        tween(SynaMotion.StateMs, easing = SynaMotion.Standard)
    }
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = alphaSpec,
        label = "syna-focus-alpha",
    )
    val animatedWidth by animateDpAsState(
        targetValue = if (visible) width else 0.dp,
        animationSpec = widthSpec,
        label = "syna-focus-width",
    )
    // A zero-width border can still draw as a hairline in Skia, so skip the
    // modifier until the ring has perceptible width.
    return if (animatedWidth > 0.25.dp && alpha > 0.01f) {
        this.border(animatedWidth, color.copy(alpha = alpha), shape)
    } else {
        this
    }
}

/**
 * The shared disabled crossfade. Controls dim as a whole over 260ms so the
 * leading mark, label, supporting copy and trailing accessory all recede
 * together instead of only the outer label changing colour.
 */
@Composable
fun synaEnabledAlpha(enabled: Boolean, disabledAlpha: Float = 0.42f): Float {
    val reduced = LocalSynaReducedMotion.current
    val alpha by animateFloatAsState(
        targetValue = if (enabled) 1f else disabledAlpha,
        animationSpec = if (reduced) {
            tween(1)
        } else {
            tween(SynaMotion.StateMs, easing = SynaMotion.Standard)
        },
        label = "syna-enabled-alpha",
    )
    return alpha
}

/** A small convenience for controls that own a press state but not a haptic. */
@Composable
fun rememberSynaTapHaptics(): SynaHaptics = rememberSynaHaptics()
