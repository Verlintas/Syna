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
}
