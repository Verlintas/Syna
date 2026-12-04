package com.syna.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class FormatTest {
    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

    @Test
    fun timestampSeparatorUsesFiveMinuteRule() {
        val first = millis(2026, 11, 30, 12, 0)
        assertTrue(shouldShowStamp(null, first))
        assertFalse(shouldShowStamp(first, first + 60_000))
        assertFalse(shouldShowStamp(first, first + 4 * 60_000))
        assertTrue(shouldShowStamp(first, first + 5 * 60_000))
        assertTrue(shouldShowStamp(first, first + 24 * 60 * 60_000))
    }

    @Test
    fun chatListUsesRelativeDays() {
        val now = millis(2026, 11, 30, 12, 0)
        val today = millis(2026, 11, 30, 9, 15)
        val yesterday = millis(2026, 11, 29, 22, 0)
        assertEquals("09:15", formatChatListTime(today, now))
        assertEquals("Yesterday", formatChatListTime(yesterday, now))
        assertEquals("", formatChatListTime(0, now))
    }

    @Test
    fun messageStampIncludesDateForOlderMessages() {
        val now = millis(2026, 11, 30, 12, 0)
        val older = millis(2026, 11, 28, 8, 5)
        assertTrue(formatMessageStamp(older, now).contains("08:05"))
        assertTrue(formatMessageStamp(older, now).contains("28"))
    }

    @Test
    fun serverIdsUseSrvPrefixAndGroupsOfFive() {
        val id = "0123456789abcdef0123456789abcdef"
        assertEquals("srv:01234-56789-abcde-f0123-45678-9abcd-ef", formatServerIdHuman(id))
        assertEquals("srv:01234-56789", formatShortServerId(id))
        assertEquals("", formatShortServerId(""))
        assertEquals("", formatServerIdHuman("   "))
        assertEquals("srv:aaaaa-aaaaa", formatShortServerId("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"))
    }

    @Test
    fun duplicateServerNamesStayDistinct() {
        val first = serverContextLabel("Syna", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
        val second = serverContextLabel("Syna", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
        assertEquals("Syna · srv:aaaaa-aaaaa", first)
        assertEquals("Syna · srv:bbbbb-bbbbb", second)
        assertTrue(first != second)
    }

    @Test
    fun unreadBadgeCapsAt99AndDescribesTheCount() {
        assertEquals("", unreadBadgeLabel(0))
        assertEquals("1", unreadBadgeLabel(1))
        assertEquals("99+", unreadBadgeLabel(100))
        assertEquals("99+", unreadBadgeLabel(1_000))
        assertEquals("1 unread", unreadContentDescription(1))
        assertEquals("37 unread", unreadContentDescription(37))
    }

    @Test
    fun jumpToLatestHandlesEmptyChatAndScrollUp() {
        assertFalse(shouldShowJumpToLatest(totalRows = 0, lastVisibleIndex = -1))
        assertFalse(shouldShowJumpToLatest(totalRows = 4, lastVisibleIndex = 3))
        assertTrue(shouldShowJumpToLatest(totalRows = 4, lastVisibleIndex = 1))
        // One new row arrives after the user scrolled up: the control appears
        // even though the old row count said they were at the bottom.
        assertTrue(shouldShowJumpToLatest(totalRows = 5, lastVisibleIndex = 3))
    }

    @Test
    fun lockScreenPreviewLabelIsHonestAboutUnknownState() {
        assertEquals("Blocked by Android", lockScreenPreviewLabel(0, null))
        assertEquals("Show, but hide content", lockScreenPreviewLabel(1, 0))
        assertEquals("Show content", lockScreenPreviewLabel(1, 1))
        assertEquals("Controlled by Android", lockScreenPreviewLabel(null, null))
        assertEquals("Controlled by Android", lockScreenPreviewLabel(-1, -1))
    }
}
