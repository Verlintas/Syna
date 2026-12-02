package com.syna.app.ui

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
private val dayFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
private val fullDayFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault())

fun formatChatListTime(timestamp: Long, now: Long = System.currentTimeMillis()): String {
    if (timestamp <= 0) return ""
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(timestamp).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when {
        time.toLocalDate() == today -> timeFormatter.format(time)
        time.toLocalDate() == today.minusDays(1) -> "Yesterday"
        time.year == today.year -> dayFormatter.format(time)
        else -> fullDayFormatter.format(time)
    }
}

fun formatMessageStamp(timestamp: Long, now: Long = System.currentTimeMillis()): String {
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(timestamp).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when {
        time.toLocalDate() == today -> "Today ${timeFormatter.format(time)}"
        time.toLocalDate() == today.minusDays(1) -> "Yesterday ${timeFormatter.format(time)}"
        time.year == today.year -> "${dayFormatter.format(time)}, ${timeFormatter.format(time)}"
        else -> "${fullDayFormatter.format(time)}, ${timeFormatter.format(time)}"
    }
}

fun shouldShowStamp(previous: Long?, current: Long): Boolean {
    if (previous == null) return true
    if (current - previous >= FIVE_MINUTES) return true
    val zone = ZoneId.systemDefault()
    val previousDay = Instant.ofEpochMilli(previous).atZone(zone).toLocalDate()
    val currentDay = Instant.ofEpochMilli(current).atZone(zone).toLocalDate()
    return previousDay != currentDay
}

fun formatIdentityGroups(value: String): String {
    if (value.length <= 5) return value
    return value.chunked(5).joinToString("-")
}

private const val FIVE_MINUTES = 5 * 60 * 1000L

@Suppress("unused")
private fun localDate(timestamp: Long): LocalDate =
    Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).toLocalDate()

@Suppress("unused")
private fun localDateTime(timestamp: Long): LocalDateTime =
    Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).toLocalDateTime()
