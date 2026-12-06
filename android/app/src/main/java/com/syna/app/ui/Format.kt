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

/**
 * Human-readable server ID used everywhere the UI distinguishes servers.
 *
 * This is deliberately separate from `synaIdHuman`: a server ID is not a user
 * identity, and labelling one as `syna:` makes duplicate-name servers look
 * interchangeable. The prefix is `srv:` and the same groups-of-five layout is
 * used so the value can be compared character by character.
 */
fun formatServerIdHuman(serverIdHex: String): String {
    val normalized = serverIdHex.trim().lowercase(Locale.ROOT)
    if (normalized.isBlank()) return ""
    return "srv:" + formatIdentityGroups(normalized)
}

/**
 * Compact server ID for headers and list rows. Ten hex digits are enough to
 * tell two servers with the same name apart while staying readable in a
 * one-line header.
 */
fun formatShortServerId(serverIdHex: String, hexDigits: Int = 10): String {
    val normalized = serverIdHex.trim().lowercase(Locale.ROOT)
    if (normalized.isBlank()) return ""
    val prefix = normalized.take(hexDigits.coerceAtLeast(1))
    return "srv:" + formatIdentityGroups(prefix)
}

/** A server name plus a short ID so duplicate names stay distinguishable. */
fun serverContextLabel(serverName: String, serverIdHex: String): String {
    val name = serverName.trim().ifBlank { "Syna server" }
    val id = formatShortServerId(serverIdHex)
    return if (id.isBlank()) name else "$name · $id"
}

/** v6 headers use a comma rather than middle dots for server metadata. */
fun v6ServerContextLabel(serverName: String, serverIdHex: String): String {
    val name = serverName.trim().ifBlank { "Syna server" }
    val id = formatShortServerId(serverIdHex)
    return if (id.isBlank()) name else "$name, $id"
}

/** Badge text for an unread count, including the 99+ cap. */
fun unreadBadgeLabel(count: Int): String = when {
    count <= 0 -> ""
    count > 99 -> "99+"
    else -> count.toString()
}

/** TalkBack label for an unread badge, never colour alone. */
fun unreadContentDescription(count: Int): String =
    if (count == 1) "1 unread" else "$count unread"

/**
 * Whether a long list should offer a jump-to-latest control.
 *
 * Kept as a pure function so the empty-chat and scroll-up cases are unit
 * tested without composing a LazyColumn.
 */
internal fun shouldShowJumpToLatest(totalRows: Int, lastVisibleIndex: Int): Boolean =
    totalRows > 0 && lastVisibleIndex < totalRows - 1

private const val FIVE_MINUTES = 5 * 60 * 1000L

@Suppress("unused")
private fun localDate(timestamp: Long): LocalDate =
    Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).toLocalDate()

@Suppress("unused")
private fun localDateTime(timestamp: Long): LocalDateTime =
    Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).toLocalDateTime()
