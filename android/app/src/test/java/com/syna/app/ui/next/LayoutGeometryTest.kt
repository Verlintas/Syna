package com.syna.app.ui.next

import com.syna.app.ui.next.controls.GlassPopupPositionProvider
import com.syna.app.ui.next.controls.segmentedLensOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection

/**
 * Geometry gates for the moving lens and the anchored popup. These are pure
 * functions, so the 320dp/200% cases can be checked without an emulator.
 */
class LayoutGeometryTest {
    @Test
    fun segmentedLensStaysInsideRail() {
        val width = 320f
        val pad = 8f
        for (count in 1..5) {
            for (index in 0 until count) {
                val offset = segmentedLensOffset(width, count, index, pad)
                assertTrue("offset=$offset", offset >= pad)
                assertTrue("offset=$offset", offset <= width - pad)
            }
        }
    }

    @Test
    fun segmentedLensSecondItemIsOneThirdAlong() {
        val offset = segmentedLensOffset(widthPx = 324f, itemCount = 3, index = 1, padPx = 12f)
        assertEquals(112f, offset, 0.001f)
    }

    @Test
    fun popupOpensBelowAnchorWhenThereIsRoom() {
        val provider = GlassPopupPositionProvider(gap = 8, margin = 8)
        val anchor = IntRect(left = 40, top = 100, right = 400, bottom = 180)
        val position = provider.calculatePosition(
            anchorBounds = anchor,
            windowSize = IntSize(1080, 2400),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(320, 500),
        )
        assertEquals(188, position.y)
        assertEquals(40, position.x)
    }

    @Test
    fun popupFlipsAboveAnchorNearBottom() {
        val provider = GlassPopupPositionProvider(gap = 8, margin = 8)
        val anchor = IntRect(left = 40, top = 2100, right = 400, bottom = 2180)
        val position = provider.calculatePosition(
            anchorBounds = anchor,
            windowSize = IntSize(1080, 2400),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(320, 500),
        )
        assertEquals(2100 - 500 - 8, position.y)
    }

    @Test
    fun popupClampsHorizontallyAtNarrowWidth() {
        val provider = GlassPopupPositionProvider(gap = 8, margin = 8)
        val anchor = IntRect(left = 280, top = 100, right = 320, bottom = 160)
        val position = provider.calculatePosition(
            anchorBounds = anchor,
            windowSize = IntSize(320, 640),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(300, 200),
        )
        assertEquals(12, position.x)
    }
}
