package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryNotificationPolicyTest {
    @Test
    fun navigationExtrasRequireInternalNonceOrCurrentEpoch() {
        assertTrue(
            NavigationIntentPolicy.isTrusted(
                hasNavigationExtras = false,
                suppliedNonce = null,
                expectedNonce = "nonce",
                suppliedEpoch = null,
                expectedEpoch = "epoch",
            ),
        )
        assertTrue(
            NavigationIntentPolicy.isTrusted(
                hasNavigationExtras = true,
                suppliedNonce = "nonce",
                expectedNonce = "nonce",
                suppliedEpoch = null,
                expectedEpoch = "epoch",
            ),
        )
        assertTrue(
            NavigationIntentPolicy.isTrusted(
                hasNavigationExtras = true,
                suppliedNonce = null,
                expectedNonce = "nonce",
                suppliedEpoch = "epoch",
                expectedEpoch = "epoch",
            ),
        )
        assertFalse(
            NavigationIntentPolicy.isTrusted(
                hasNavigationExtras = true,
                suppliedNonce = null,
                expectedNonce = "nonce",
                suppliedEpoch = null,
                expectedEpoch = "epoch",
            ),
        )
        assertFalse(
            NavigationIntentPolicy.isTrusted(
                hasNavigationExtras = true,
                suppliedNonce = "forged",
                expectedNonce = "nonce",
                suppliedEpoch = "other-epoch",
                expectedEpoch = "epoch",
            ),
        )
    }

    @Test
    fun identityEpochRotatesAndOnlyMatchesTheCurrentValue() {
        val first = NotificationIdentityEpoch.current()
        assertTrue(NotificationIdentityEpoch.matches(first))
        val rotated = NotificationIdentityEpoch.rotate()
        assertNotEquals(first, rotated)
        assertFalse(NotificationIdentityEpoch.matches(first))
        assertTrue(NotificationIdentityEpoch.matches(rotated))
        assertFalse(NotificationIdentityEpoch.matches(null))
        assertFalse(NotificationIdentityEpoch.matches(""))
    }

    @Test
    fun legacyNotificationReceiverActionsFailClosedWithoutCurrentEpoch() {
        // Notifications posted by older builds have no epoch extra, and any
        // fabricated/stale value must be rejected before reply/read/archive.
        assertFalse(NotificationIdentityEpoch.matches(null))
        assertFalse(NotificationIdentityEpoch.matches(""))
        assertFalse(NotificationIdentityEpoch.matches("0"))
        assertFalse(NotificationIdentityEpoch.matches("legacy"))
        assertTrue(NotificationIdentityEpoch.matches(NotificationIdentityEpoch.current()))
    }

    @Test
    fun replyFailureIdIsStableAndDisjointPerConversation() {
        val first = DeliveryNotifications.replyFailureNotificationIdFor("s1", "peer")
        assertEquals(first, DeliveryNotifications.replyFailureNotificationIdFor("s1", "peer"))
        assertNotEquals(first, DeliveryNotifications.replyFailureNotificationIdFor("s2", "peer"))
        assertNotEquals(first, DeliveryNotifications.replyFailureNotificationIdFor("s1", "other"))
        assertTrue(first >= MESSAGE_SUMMARY_NOTIFICATION_ID_BASE)
    }

    @Test
    fun highWaterKeysAreServerQualified() {
        assertEquals(
            "high-water:s1",
            DeliveryNotifications.highWaterPreferenceKey("s1"),
        )
        assertNotEquals(
            DeliveryNotifications.highWaterPreferenceKey("s1"),
            DeliveryNotifications.highWaterPreferenceKey("s2"),
        )
    }
}
