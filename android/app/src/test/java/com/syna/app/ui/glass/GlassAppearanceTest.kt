package com.syna.app.ui.glass

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassAppearanceTest {
    @Test
    fun deepGreyRainbowIsTheDefault() {
        assertEquals(GlassAppearance.DEEP_GREY, GlassAppearance.default)
        assertEquals(GlassAccent.RAINBOW, GlassAccent.default)
    }

    @Test
    fun onlyPurePaperIsLight() {
        assertFalse(GlassAppearance.PURE_BLACK.isLight)
        assertFalse(GlassAppearance.DEEP_GREY.isLight)
        assertTrue(GlassAppearance.PURE_PAPER.isLight)
        assertFalse(GlassAppearance.NEBULA_ION.isLight)
        assertFalse(GlassAppearance.NEBULA_EMBER.isLight)

        assertTrue(glassColorsFor(GlassAppearance.PURE_PAPER).isDark.not())
        assertTrue(glassColorsFor(GlassAppearance.DEEP_GREY).isDark)
        assertTrue(glassColorsFor(GlassAppearance.NEBULA_EMBER).isDark)
    }

    @Test
    fun ivoryOutgoingBubbleKeepsItsOwnDarkInkInDarkMode() {
        val colors = glassColorsFor(GlassAppearance.DEEP_GREY)
        assertEquals(Color(0xFFF1EDE4), colors.bubbleOutgoing)
        assertEquals(Color(0xFF111214), colors.bubbleOutgoingInk)
        assertNotEquals(colors.bubbleOutgoing, colors.bubbleOutgoingInk)
        assertNotEquals(colors.ink, colors.bubbleOutgoingInk)
    }

    @Test
    fun paperReversesTheBubblePair() {
        val colors = glassColorsFor(GlassAppearance.PURE_PAPER)
        assertEquals(Color(0xFFFFFFFF), colors.bubbleIncoming)
        assertEquals(Color(0xFF111214), colors.bubbleIncomingInk)
        assertEquals(Color(0xFF111214), colors.bubbleOutgoing)
        assertEquals(Color(0xFFF7F7F8), colors.bubbleOutgoingInk)
    }

    @Test
    fun rainbowPaletteIsFullSpectrumAndLoops() {
        val colors = glassAccentColors(GlassAccent.RAINBOW, dark = true)
        assertEquals(8, colors.size)
        assertEquals(colors.first(), colors.last())
        assertTrue(colors.contains(Color(0xFFFF6B5F)))
        assertTrue(colors.contains(Color(0xFF7DF9D2)))
    }

    @Test
    fun rainbowUnreadPillUsesPastelWashAndDarkInk() {
        val colors = glassUnreadColors(GlassAccent.RAINBOW, dark = true)
        assertEquals(5, colors.size)
        assertEquals(Color(0xFF0B0B0C), glassUnreadInk(GlassAccent.RAINBOW, dark = true))
        assertEquals(Color(0xFF0B0B0C), glassAccentInk(GlassAccent.RAINBOW, dark = true))
    }

    @Test
    fun monoInkFlipsOnPaper() {
        assertEquals(Color(0xFF0B0B0C), glassAccentInk(GlassAccent.MONO, dark = true))
        assertEquals(Color(0xFFF7F7F8), glassAccentInk(GlassAccent.MONO, dark = false))
    }
}
