package com.syna.app.ui.next.theme

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every visible animation must clear the human perception floor. The pressed
 * state and haptic may start on the first frame, but the visible press motion
 * must still run for the same minimum as any other state change.
 */
class MotionTokensTest {
    @Test
    fun `interactive transitions are at least 250ms`() {
        assertTrue(SynaMotion.InteractiveMinMs >= 250)
        assertTrue(SynaMotion.PressMs >= 250)
        assertTrue(SynaMotion.ReleaseMs >= 250)
        assertTrue(SynaMotion.StateMs >= 250)
        assertTrue(SynaMotion.StateSlowMs >= 250)
        assertTrue(SynaMotion.SwitcherMs >= 250)
        assertTrue(SynaMotion.ScreenMs >= 250)
        assertTrue(SynaMotion.SheetMs >= 250)
        assertTrue(SynaMotion.ToastMs >= 250)
        assertTrue(SynaMotion.TooltipMs >= 250)
        assertTrue(SynaMotion.RevealMs >= 250)
        assertTrue(SynaMotion.GlintMs >= 250)
    }
}
