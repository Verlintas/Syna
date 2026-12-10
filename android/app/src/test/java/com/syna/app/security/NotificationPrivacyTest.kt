package com.syna.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPrivacyTest {
    @Test
    fun normalNotificationNamesTheSenderAndServer() {
        val plan = NotificationPrivacy.plan(
            displayName = "Alice",
            newMessageCount = 1,
            serverName = "Home",
            hideDetails = false,
            appLockArmed = false,
        )
        assertEquals("Alice", plan.title)
        assertEquals("New message on Home", plan.text)
        assertFalse(plan.redacted)
        assertTrue(plan.actionsAllowed)
    }

    @Test
    fun hiddenDetailsStillCountsMessages() {
        val plan = NotificationPrivacy.plan(
            displayName = "Alice",
            newMessageCount = 3,
            serverName = "Home",
            hideDetails = true,
            appLockArmed = false,
        )
        assertEquals("Syna", plan.title)
        assertEquals("3 new messages", plan.text)
        assertTrue(plan.redacted)
        assertFalse(plan.actionsAllowed)
    }

    @Test
    fun appLockRedactsEvenWhenDetailsAreAllowed() {
        val plan = NotificationPrivacy.plan(
            displayName = "Alice",
            newMessageCount = 1,
            serverName = "Home",
            hideDetails = false,
            appLockArmed = true,
        )
        assertEquals("Syna", plan.title)
        assertEquals("New message", plan.text)
        assertTrue(plan.redacted)
        assertFalse(plan.actionsAllowed)
    }

    @Test
    fun publicVersionIsAlwaysRedacted() {
        val plan = NotificationPrivacy.plan(
            displayName = "Alice",
            newMessageCount = 1,
            serverName = "Home",
            hideDetails = false,
            appLockArmed = false,
        )
        assertEquals("Syna", plan.publicTitle)
        assertEquals("New message", plan.publicText)
    }

    @Test
    fun publicVersionNeverContainsSenderOrServer() {
        val plan = NotificationPrivacy.plan(
            displayName = "Bob",
            newMessageCount = 4,
            serverName = "Work",
            hideDetails = false,
            appLockArmed = false,
        )
        assertFalse(plan.publicTitle.contains("Bob"))
        assertFalse(plan.publicText.contains("Work"))
    }

    @Test
    fun summariesAreRedactedWhileLocked() {
        assertTrue(NotificationPrivacy.shouldHideSummaryDetails(false, true))
        assertTrue(NotificationPrivacy.shouldHideSummaryDetails(true, false))
        assertFalse(NotificationPrivacy.shouldHideSummaryDetails(false, false))
    }

    @Test
    fun redactedTitlesUseTheNeutralAppName() {
        assertEquals(
            NotificationPrivacy.REDACTED_APP_NAME,
            NotificationPrivacy.plan("Alice", 1, "Home", true, true).title,
        )
    }
}