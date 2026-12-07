package com.syna.app.ui.next.state.home

import java.util.Locale

/**
 * Small pure formatting helpers. Keeping these in the state package means the
 * same plural rules and truncation apply to the list, search and accessibility
 * labels instead of each screen inventing its own.
 */
fun initialsFor(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when (words.size) {
        0 -> "?"
        1 -> words.first().take(2).uppercase(Locale.ROOT)
        else -> (words.first().take(1) + words.last().take(1)).uppercase(Locale.ROOT)
    }
}

fun pluralize(count: Int, singular: String, plural: String = singular + "s"): String =
    if (count == 1) "$count $singular" else "$count $plural"

fun unreadLabel(count: Int): String = when {
    count <= 0 -> ""
    count > 999 -> "999+"
    count > 99 -> "99+"
    else -> count.toString()
}

fun conversationCountLabel(count: Int): String = when (count) {
    0 -> "No conversations"
    1 -> "1 conversation"
    else -> "$count conversations"
}

fun unreadTotalLabel(count: Int): String = when {
    count <= 0 -> "All caught up"
    count > 99 -> "99+ unread"
    else -> "$count unread"
}

fun serverHealthLabel(health: ServerHealth): String = when (health) {
    ServerHealth.HEALTHY -> "Connected"
    ServerHealth.SYNCING -> "Syncing"
    ServerHealth.OFFLINE -> "Offline"
    ServerHealth.UNKNOWN -> "Not checked"
}

fun serverRoleDescription(roleLabel: String): String =
    when (roleLabel.lowercase(Locale.ROOT)) {
        "owner" -> "You own this server"
        "admin", "administrator" -> "Administrator"
        "member" -> "Member"
        else -> roleLabel.ifBlank { "Member" }
    }

fun fileKindLabel(kind: SearchFileKind): String = when (kind) {
    SearchFileKind.IMAGE -> "Image"
    SearchFileKind.DOCUMENT -> "Document"
    SearchFileKind.AUDIO -> "Audio"
    SearchFileKind.VIDEO -> "Video"
    SearchFileKind.ARCHIVE -> "Archive"
    SearchFileKind.OTHER -> "File"
}

/** A highlight range in a search snippet, expressed in plain character offsets. */
data class SearchMatchPart(
    val text: String,
    val matched: Boolean,
)

/**
 * Splits one snippet around every case-insensitive occurrence of [query].
 *
 * The screen turns the matched ranges into an accent span. Offset math lives
 * here so the composable never wrestles with `AnnotatedString` index drift.
 */
fun splitSearchMatch(text: String, query: String): List<SearchMatchPart> {
    val needle = query.trim()
    if (needle.isEmpty()) return listOf(SearchMatchPart(text, false))
    val parts = mutableListOf<SearchMatchPart>()
    var cursor = 0
    while (cursor < text.length) {
        val index = text.indexOf(needle, startIndex = cursor, ignoreCase = true)
        if (index < 0) {
            parts += SearchMatchPart(text.substring(cursor), false)
            break
        }
        if (index > cursor) parts += SearchMatchPart(text.substring(cursor, index), false)
        parts += SearchMatchPart(text.substring(index, index + needle.length), true)
        cursor = index + needle.length
    }
    return if (parts.isEmpty()) listOf(SearchMatchPart(text, false)) else parts
}

/** The safest character count for a call-to-action that must fit a row. */
fun compactName(name: String, limit: Int = 28): String {
    val trimmed = name.trim()
    if (trimmed.length <= limit) return trimmed
    return "${trimmed.take(limit - 1).trimEnd()}…"
}

/** A readable label for a group avatar when no initials were supplied. */
fun groupInitials(title: String, memberCount: Int): String {
    if (memberCount <= 0) return initialsFor(title)
    return initialsFor(title)
}
