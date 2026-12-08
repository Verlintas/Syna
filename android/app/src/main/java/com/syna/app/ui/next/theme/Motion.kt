package com.syna.app.ui.next.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

/**
 * Motion tokens.
 *
 * The UI moves for three reasons only: acknowledgement (press), state change
 * (selection, focus, sheet), and the one continuous element the design asks
 * for (the rainbow accent). Everything else is still. Durations are short
 * enough to feel physical and long enough to hide frame drops on a 60Hz panel.
 */
object SynaMotion {
    /**
     * Minimum duration for a state change the user is meant to perceive.
     * Human visual reaction time is roughly 200–250ms; a 120ms transition can
     * be over before it is registered. Press feedback is the one exception:
     * direct manipulation must acknowledge the finger immediately.
     */
    const val InteractiveMinMs = 260

    /**
     * Press-in feedback: the pressed state and haptic start on the first frame,
     * but the visible scale/tint/light settles over this duration. A 90ms
     * visible press animation is below the perception floor and reads as a
     * dropped frame, so press is held to the same minimum as any other visible
     * state change.
     */
    const val PressMs = 260
    /** Release, selection and entry transitions never go below the floor. */
    const val ReleaseMs = 260
    const val GlintMs = 320
    const val StateMs = 260
    const val StateSlowMs = 300
    const val SwitcherMs = 280
    const val ScreenMs = 320
    const val SheetMs = 320
    const val ToastMs = 280
    const val TooltipMs = 260
    const val RevealMs = 280
    const val StaggerMs = 60
    const val LoadingMs = 900
    const val ProgressMs = 1600

    /**
     * One full seamless turn of the rainbow field. A capture longer than this
     * necessarily contains the wrap; the shader field is identical on both
     * sides, so the wrap cannot be seen.
     */
    const val AccentLoopMs = 9_000

    /** Frozen phase for reduced motion and API <33 fallbacks. */
    const val AccentFreezePhase = 0.38f

    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val Emphasized: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val Decelerate: Easing = CubicBezierEasing(0f, 0f, 0.2f, 1f)
    val Accelerate: Easing = CubicBezierEasing(0.4f, 0f, 1f, 1f)

    /** Press-in: firm, linear-ish, no bounce. */
    val Press = tween<Float>(PressMs, easing = Accelerate)

    /** Release: a small physical overshoot, then settle. */
    val Release = spring<Float>(
        dampingRatio = 0.62f,
        stiffness = 720f,
        visibilityThreshold = 0.001f,
    )

    val Settle = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 520f,
        visibilityThreshold = 0.001f,
    )

    val Lens = spring<Float>(
        dampingRatio = 0.82f,
        stiffness = 430f,
        visibilityThreshold = 0.001f,
    )

    val Entry = spring<Float>(
        dampingRatio = 0.88f,
        stiffness = 380f,
        visibilityThreshold = 0.001f,
    )

    val Sheet = spring<Float>(
        dampingRatio = 0.86f,
        stiffness = 340f,
        visibilityThreshold = 0.001f,
    )

    val Fade = tween<Float>(StateMs, easing = Standard)
    val FadeOut = tween<Float>(StateMs, easing = Accelerate)
    val ScreenFade = tween<Float>(ScreenMs, easing = Standard)
    val Reveal = tween<Float>(RevealMs, easing = Decelerate)
}

/**
 * A local override for reduced motion. The gallery uses it to demonstrate the
 * reduced state without changing a device setting; the app resolves it from
 * the system animator scale by default.
 */
val LocalSynaReducedMotion = staticCompositionLocalOf { false }

/**
 * Reads `Settings.Global.ANIMATOR_DURATION_SCALE`. "Remove animations" is 0.
 * Compose already scales its own durations; this boolean lets us replace
 * continuous motion with a still frame.
 */
@Composable
fun rememberSynaSystemReducedMotion(): Boolean {
    val context = LocalContext.current.applicationContext
    var scale by remember(context) { mutableFloatStateOf(readAnimatorScale(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                scale = readAnimatorScale(context)
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer,
            )
        }
        onDispose {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }
    return scale < 0.99f
}

private fun readAnimatorScale(context: Context): Float = runCatching {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
}.getOrDefault(1f)
