package com.syna.app.ui.next

import com.syna.app.ui.next.accent.AccentPaletteMath
import com.syna.app.ui.next.accent.accentShaderSource
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAccentTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The accent loop is defined mathematically so it can be tested without a
 * device: palette(0) and palette(1) must be the same colour, and the largest
 * per-step delta through the wrap must stay small. The shader is generated from
 * the same stop lists, so these tests guard the visual contract.
 */
class AccentLoopTest {
    @Test
    fun everyAccentPaletteClosesOnItself() {
        for (accent in SynaAccent.options) {
            for (dark in listOf(true, false)) {
                val stops = SynaAccentTokens.stops(accent, dark)
                val start = AccentPaletteMath.colorAt(stops, 0f)
                val end = AccentPaletteMath.colorAt(stops, 1f)
                assertEquals(
                    "$accent dark=$dark red must wrap",
                    start.red,
                    end.red,
                    0.000001f,
                )
                assertEquals(
                    "$accent dark=$dark green must wrap",
                    start.green,
                    end.green,
                    0.000001f,
                )
                assertEquals(
                    "$accent dark=$dark blue must wrap",
                    start.blue,
                    end.blue,
                    0.000001f,
                )
            }
        }
    }

    @Test
    fun phasePlusOneIsInvisible() {
        for (accent in SynaAccent.options) {
            for (dark in listOf(true, false)) {
                val stops = SynaAccentTokens.stops(accent, dark)
                var phase = 0.03f
                while (phase < 1f) {
                    val gap = AccentPaletteMath.loopGap(stops, phase)
                    assertTrue(
                        "$accent dark=$dark phase=$phase loop gap=$gap",
                        gap < 0.00001f,
                    )
                    phase += 0.071f
                }
            }
        }
    }

    @Test
    fun paletteHasNoHardTileCut() {
        for (accent in SynaAccent.options) {
            for (dark in listOf(true, false)) {
                val stops = SynaAccentTokens.stops(accent, dark)
                val step = AccentPaletteMath.maxStep(stops)
                assertTrue(
                    "$accent dark=$dark largest sampled step=$step",
                    step < 0.02f,
                )
            }
        }
    }

    @Test
    fun tiledFallbackClosesAndRepeatsFirstStop() {
        for (accent in SynaAccent.options) {
            for (dark in listOf(true, false)) {
                val tiled = SynaAccentTokens.tiledStops(accent, dark)
                assertEquals(tiled.first(), tiled.last())
            }
        }
    }

    @Test
    fun shaderUsesDrawTimeUniformAndPeriodicWrap() {
        val source = accentShaderSource(SynaAccentTokens.stops(SynaAccent.RAINBOW, true))
        assertTrue(source.contains("uniform float uTime"))
        assertTrue(source.contains("fract(t)"))
        assertTrue(source.contains("uTile"))
        assertTrue(source.contains("smoothstep"))
        // The shader must not carry a per-frame phase reset or a CPU loop.
        assertTrue(!source.contains("while"))
        assertTrue(!source.contains("for ("))
    }
}
