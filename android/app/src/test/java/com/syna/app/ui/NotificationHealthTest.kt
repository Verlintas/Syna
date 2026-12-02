package com.syna.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationHealthTest {
    private fun signals(
        enabled: Boolean? = true,
        permissionDenied: Boolean = false,
        permanentlyDenied: Boolean = false,
        channelPresent: Boolean = true,
        channelBlocked: Boolean = false,
        importance: NotificationChannelImportance = NotificationChannelImportance.DEFAULT,
    ) = NotificationHealthSignals(
        notificationsEnabled = enabled,
        permissionDenied = permissionDenied,
        permissionPermanentlyDenied = permanentlyDenied,
        channelPresent = channelPresent,
        channelBlocked = channelBlocked,
        channelImportance = importance,
    )

    @Test
    fun unreadableStatusClassifiesAsUnknown() {
        assertEquals(
            NotificationHealthState.UNKNOWN,
            NotificationHealth.classify(signals(enabled = null)),
        )
    }

    @Test
    fun deniedPostNotificationsPermissionClassifiesAsPermissionDenied() {
        assertEquals(
            NotificationHealthState.PERMISSION_DENIED,
            NotificationHealth.classify(signals(permissionDenied = true)),
        )
    }

    @Test
    fun disabledAppNotificationsClassifyAsDisabled() {
        assertEquals(
            NotificationHealthState.DISABLED,
            NotificationHealth.classify(signals(enabled = false)),
        )
    }

    @Test
    fun blockedMessageChannelClassifiesAsChannelBlocked() {
        assertEquals(
            NotificationHealthState.CHANNEL_BLOCKED,
            NotificationHealth.classify(
                signals(
                    channelBlocked = true,
                    importance = NotificationChannelImportance.NONE,
                ),
            ),
        )
    }

    @Test
    fun blockedChannelFlagWithoutAChannelDoesNotBlockStatus() {
        assertEquals(
            NotificationHealthState.ENABLED,
            NotificationHealth.classify(
                signals(channelPresent = false, channelBlocked = true),
            ),
        )
    }

    @Test
    fun permissionDenialTakesPrecedenceOverABlockedChannel() {
        assertEquals(
            NotificationHealthState.PERMISSION_DENIED,
            NotificationHealth.classify(
                signals(permissionDenied = true, channelBlocked = true),
            ),
        )
    }

    @Test
    fun enabledWhenPermissionAndChannelAreHealthy() {
        assertEquals(
            NotificationHealthState.ENABLED,
            NotificationHealth.classify(signals()),
        )
    }

    @Test
    fun appSettingsIsNeededForSystemLevelBlocks() {
        assertTrue(NotificationHealth.needsAppSettings(signals(enabled = false)))
        assertTrue(
            NotificationHealth.needsAppSettings(
                signals(channelBlocked = true, importance = NotificationChannelImportance.NONE),
            ),
        )
        assertTrue(
            NotificationHealth.needsAppSettings(
                signals(enabled = null),
            ),
        )
        assertTrue(
            NotificationHealth.needsAppSettings(
                signals(permissionDenied = true, permanentlyDenied = true),
            ),
        )
    }

    @Test
    fun permissionPromptIsPreferredWhileThePermissionCanStillBeRequested() {
        assertFalse(
            NotificationHealth.needsAppSettings(
                signals(permissionDenied = true, permanentlyDenied = false),
            ),
        )
        assertFalse(NotificationHealth.needsAppSettings(signals()))
    }

    @Test
    fun titlesMatchTheThreeUserFacingStatuses() {
        assertEquals("Notifications on", NotificationHealth.report(signals()).title)
        assertEquals(
            "Message channel blocked",
            NotificationHealth.report(
                signals(channelBlocked = true, importance = NotificationChannelImportance.NONE),
            ).title,
        )
        assertEquals(
            "Notifications off",
            NotificationHealth.report(signals(enabled = false)).title,
        )
        assertEquals(
            "Notifications off",
            NotificationHealth.report(signals(permissionDenied = true)).title,
        )
        assertEquals(
            "Notifications off",
            NotificationHealth.report(signals(enabled = null)).title,
        )
    }

    @Test
    fun reportKeepsPermissionAndChannelDetails() {
        val report = NotificationHealth.report(
            signals(
                permissionDenied = true,
                permanentlyDenied = true,
                channelBlocked = true,
                importance = NotificationChannelImportance.NONE,
            ),
        )

        assertEquals(NotificationHealthState.PERMISSION_DENIED, report.state)
        assertTrue(report.permissionDenied)
        assertTrue(report.permissionPermanentlyDenied)
        assertTrue(report.channelPresent)
        assertTrue(report.channelBlocked)
        assertEquals(NotificationChannelImportance.NONE, report.channelImportance)
        assertTrue(report.needsAppSettings)
    }

    @Test
    fun quietChannelIsReportedWithoutChangingTheEnabledStatus() {
        val report = NotificationHealth.report(
            signals(importance = NotificationChannelImportance.LOW),
        )

        assertEquals(NotificationHealthState.ENABLED, report.state)
        assertEquals("Notifications on", report.title)
        assertTrue(report.explanation.contains("quieted"))
    }

    @Test
    fun mapsAndroidImportanceValues() {
        assertEquals(
            NotificationChannelImportance.UNKNOWN,
            NotificationChannelImportance.fromPlatformValue(null),
        )
        assertEquals(
            NotificationChannelImportance.UNKNOWN,
            NotificationChannelImportance.fromPlatformValue(-1000),
        )
        assertEquals(
            NotificationChannelImportance.NONE,
            NotificationChannelImportance.fromPlatformValue(0),
        )
        assertEquals(
            NotificationChannelImportance.MIN,
            NotificationChannelImportance.fromPlatformValue(1),
        )
        assertEquals(
            NotificationChannelImportance.LOW,
            NotificationChannelImportance.fromPlatformValue(2),
        )
        assertEquals(
            NotificationChannelImportance.DEFAULT,
            NotificationChannelImportance.fromPlatformValue(3),
        )
        assertEquals(
            NotificationChannelImportance.HIGH,
            NotificationChannelImportance.fromPlatformValue(4),
        )
        assertEquals(
            NotificationChannelImportance.HIGH,
            NotificationChannelImportance.fromPlatformValue(5),
        )
    }
}
