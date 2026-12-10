package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MET-06: the push switch must be able to remove the relay endpoint, and a
 * legacy save must keep push on. These are the pure decisions behind the
 * Settings toggle; the network calls are a thin shell around them.
 */
class PushDeliveryPolicyTest {
    @Test
    fun endpointIsMaintainedOnlyWhenEnabledWithEndpointAndSession() {
        assertTrue(
            PushDeliveryPolicy.shouldMaintainEndpoint(
                enabled = true,
                hasEndpoint = true,
                hasSession = true,
            ),
        )
        assertFalse(
            PushDeliveryPolicy.shouldMaintainEndpoint(
                enabled = false,
                hasEndpoint = true,
                hasSession = true,
            ),
        )
        assertFalse(
            PushDeliveryPolicy.shouldMaintainEndpoint(
                enabled = true,
                hasEndpoint = false,
                hasSession = true,
            ),
        )
        assertFalse(
            PushDeliveryPolicy.shouldMaintainEndpoint(
                enabled = true,
                hasEndpoint = true,
                hasSession = false,
            ),
        )
    }

    @Test
    fun disablingUnregistersEvenWithoutACachedEndpoint() {
        assertEquals(
            PushDeliveryPolicy.ToggleAction.UNREGISTER,
            PushDeliveryPolicy.toggleAction(wasEnabled = true, enabled = false, hasSession = true),
        )
    }

    @Test
    fun enablingRegistersImmediately() {
        assertEquals(
            PushDeliveryPolicy.ToggleAction.REGISTER,
            PushDeliveryPolicy.toggleAction(wasEnabled = false, enabled = true, hasSession = true),
        )
    }

    @Test
    fun noTransitionOrNoSessionDoesNothing() {
        assertEquals(
            PushDeliveryPolicy.ToggleAction.NONE,
            PushDeliveryPolicy.toggleAction(wasEnabled = true, enabled = true, hasSession = true),
        )
        assertEquals(
            PushDeliveryPolicy.ToggleAction.NONE,
            PushDeliveryPolicy.toggleAction(wasEnabled = true, enabled = false, hasSession = false),
        )
    }
}
