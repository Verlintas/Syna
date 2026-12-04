package com.syna.app.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing

/**
 * Shared motion tokens so screens do not invent their own timings.
 *
 * Quick is used for press and selection feedback, Standard for page and sheet
 * content, and Slow for larger trust/lifecycle transitions.
 */
internal object SynaMotion {
    const val QUICK_MS = 140
    const val STANDARD_MS = 220
    const val SLOW_MS = 320

    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val Emphasized: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val Decelerate: Easing = CubicBezierEasing(0f, 0f, 0.2f, 1f)
}
