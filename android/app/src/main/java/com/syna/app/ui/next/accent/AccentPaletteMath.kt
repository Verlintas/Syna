package com.syna.app.ui.next.accent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlin.math.floor

/**
 * The pure colour field used by the AGSL shader, reproduced in Kotlin.
 *
 * Keeping the math in one place gives the unit tests an exact definition of
 * "seamless": palette(0) == palette(1), the derivative is bounded through the
 * wrap, and shifting the phase by one is a no-op.
 *
 * The shader builds the same piecewise palette from the same stop list. If the
 * two ever drift the test still proves periodicity, but the visual contract is
 * documented here.
 */
object AccentPaletteMath {
    /** Positive fractional part; 1.0 wraps to 0.0 exactly. */
    fun wrap(t: Float): Float {
        val f = t - floor(t)
        return if (f >= 1f) 0f else f
    }

    /** Smooth Hermite ramp, identical to AGSL smoothstep(edge0, edge1, x). */
    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 == edge0) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Interpolates a cyclic stop list.
     *
     * Each stop owns one equal slice of the cycle. At t = 0 the result is
     * exactly the first stop; at t = 1 it is the first stop again. A mix chain
     * is used instead of indexing so it maps one-to-one onto portable AGSL.
     */
    fun colorAt(stops: List<Color>, t: Float): Color {
        require(stops.isNotEmpty()) { "An accent palette needs at least one stop" }
        if (stops.size == 1) return stops.first()
        val wrapped = wrap(t)
        val n = stops.size
        var result = stops[0]
        for (i in 0 until n) {
            val edge0 = i.toFloat() / n
            val edge1 = (i + 1).toFloat() / n
            val to = if (i == n - 1) stops[0] else stops[i + 1]
            val amount = smoothstep(edge0, edge1, wrapped)
            result = lerp(result, to, amount)
        }
        return result
    }

    /** Samples the field along a horizontal line for screenshot diagnostics. */
    fun sampleRow(stops: List<Color>, width: Int, phase: Float): List<Color> {
        if (width <= 0) return emptyList()
        val last = (width - 1).coerceAtLeast(1)
        return List(width) { x ->
            colorAt(stops, x.toFloat() / last + phase)
        }
    }

    /**
     * Largest component difference between [phase] and [phase] + 1. A seamless
     * loop must return zero (within float noise) for every phase.
     */
    fun loopGap(stops: List<Color>, phase: Float): Float {
        val a = colorAt(stops, phase)
        val b = colorAt(stops, phase + 1f)
        return maxOf(
            kotlin.math.abs(a.red - b.red),
            kotlin.math.abs(a.green - b.green),
            kotlin.math.abs(a.blue - b.blue),
            kotlin.math.abs(a.alpha - b.alpha),
        )
    }

    /**
     * Largest per-channel delta across a small step. This catches a palette
     * that technically repeats but has a hard cut at the tile boundary.
     */
    fun maxStep(stops: List<Color>, samples: Int = 2048): Float {
        if (stops.size <= 1) return 0f
        var previous = colorAt(stops, 0f)
        var maxDelta = 0f
        for (i in 1..samples) {
            val current = colorAt(stops, i.toFloat() / samples)
            maxDelta = maxOf(
                maxDelta,
                kotlin.math.abs(current.red - previous.red),
                kotlin.math.abs(current.green - previous.green),
                kotlin.math.abs(current.blue - previous.blue),
            )
            previous = current
        }
        return maxDelta
    }
}
