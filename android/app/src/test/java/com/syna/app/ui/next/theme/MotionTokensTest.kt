package com.syna.app.ui.next.theme

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Interactive state changes must be perceptible against human reaction time.
 * Press acknowledgement is the only immediate exception; the test makes the
 * policy hard to regress by accident.
 */
class MotionTokensTest {
    @Test
    fun `interactive transitions are at least 250ms`() {
        assertTrue(SynaMotion.InteractiveMinMs >= 250)
        assertTrue(SynaMotion.ReleaseMs >= 250)
        assertTrue(SynaMotion.StateMs >= 250)
        assertTrue(SynaMotion.StateSlowMs >= 250)
        assertTrue(SynaMotion.SwitcherMs >= 250)
        assertTrue(SynaMotion.ScreenMs >= 250)
        assertTrue(SynaMotion.SheetMs >= 250)
        assertTrue(SynaMotion.ToastMs >= 250)
        assertTrue(SynaMotion.RevealMs >= 250)
        assertTrue(SynaMotion.GlintMs >= 250)
    }

    @Test
    fun `press acknowledgement stays immediate`() {
        assertTrue(SynaMotion.PressMs < 250)
    }
}
