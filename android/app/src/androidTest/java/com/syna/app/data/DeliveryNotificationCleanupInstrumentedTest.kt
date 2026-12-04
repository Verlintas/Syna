package com.syna.app.data

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Local wipe/reset cleanup must remove plaintext delivery metadata even when
 * the delivery service is not running.
 */
@RunWith(AndroidJUnit4::class)
class DeliveryNotificationCleanupInstrumentedTest {
    @Test
    fun clearAllRemovesServerAndMessageMetadataAndRotatesTheEpoch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences(
            DeliveryNotifications.PREFERENCES,
            Context.MODE_PRIVATE,
        )
        prefs.edit()
            .putString(
                DeliveryNotifications.PREF_SEEN_MESSAGE_KEYS,
                "server-a:message-1\nserver-b:message-2",
            )
            .putLong(DeliveryNotifications.highWaterPreferenceKey("server-a"), 123L)
            .commit()
        val beforeEpoch = NotificationIdentityEpoch.current()

        DeliveryNotifications.clearAll(context)

        val after = context.getSharedPreferences(
            DeliveryNotifications.PREFERENCES,
            Context.MODE_PRIVATE,
        )
        assertNull(after.getString(DeliveryNotifications.PREF_SEEN_MESSAGE_KEYS, null))
        assertEquals(0L, after.getLong(DeliveryNotifications.highWaterPreferenceKey("server-a"), 0L))
        assertNotEquals(beforeEpoch, NotificationIdentityEpoch.current())
    }

    @Test
    fun removingOneServerKeepsOtherServersDedupeEntries() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences(
            DeliveryNotifications.PREFERENCES,
            Context.MODE_PRIVATE,
        )
        prefs.edit()
            .putString(
                DeliveryNotifications.PREF_SEEN_MESSAGE_KEYS,
                "server-a:message-1\nserver-b:message-2",
            )
            .putLong(DeliveryNotifications.highWaterPreferenceKey("server-a"), 123L)
            .putLong(DeliveryNotifications.highWaterPreferenceKey("server-b"), 456L)
            .commit()

        DeliveryNotifications.clearServerDedupe(context, "server-a")

        val after = context.getSharedPreferences(
            DeliveryNotifications.PREFERENCES,
            Context.MODE_PRIVATE,
        )
        assertEquals(
            "server-b:message-2",
            after.getString(DeliveryNotifications.PREF_SEEN_MESSAGE_KEYS, null),
        )
        assertEquals(0L, after.getLong(DeliveryNotifications.highWaterPreferenceKey("server-a"), 0L))
        assertEquals(456L, after.getLong(DeliveryNotifications.highWaterPreferenceKey("server-b"), 0L))
    }
}
