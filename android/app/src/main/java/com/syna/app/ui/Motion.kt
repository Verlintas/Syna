package com.syna.app.ui

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * Shared motion tokens so screens do not invent their own timings.
 *
 * These values match docs/ui/design-system.md and docs/ui/motion.md:
 * micro/fast 120ms, standard 180ms, sheet/screen 240ms, onboarding 320ms.
 * Compose applies the system animator duration scale to these durations.
 */
internal object SynaMotion {
    const val MICRO_MS = 120
    const val QUICK_MS = MICRO_MS
    const val SWITCHER_MS = 160
    const val STANDARD_MS = 180
    const val SERVER_SWITCH_MS = 200
    const val SHEET_MS = 240
    const val SCREEN_MS = 240
    const val SLOW_MS = 320

    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val Emphasized: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val Decelerate: Easing = CubicBezierEasing(0f, 0f, 0.2f, 1f)
}

/**
 * The system animator duration scale.
 *
 * Android exposes this through `Settings.Global.ANIMATOR_DURATION_SCALE`
 * ("Remove animations" is 0). Compose already multiplies standard animation
 * specs by the same scale; we read it as a boolean so looping/decorative
 * motion can be replaced with a short crossfade or a static frame.
 */
@Composable
internal fun rememberSystemAnimationScale(): Float {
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
    return scale
}

/** True when the user removed or reduced system animations. */
@Composable
internal fun isReducedMotion(): Boolean = rememberSystemAnimationScale() < 0.99f

private fun readAnimatorScale(context: Context): Float = runCatching {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
}.getOrDefault(1f)
