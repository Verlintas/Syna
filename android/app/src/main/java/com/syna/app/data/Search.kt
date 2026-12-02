package com.syna.app.data

/** One message matching a local search query. */
data class MessageSearchHit(
    val peerIdHex: String,
    val messageId: String,
    val snippet: String,
    val timestamp: Long,
    val outgoing: Boolean,
)

/**
 * Searches decrypted messages already stored on this device.
 *
 * Text and attachment file names are matched case-insensitively. The snippet
 * keeps a little context around the first match so the result row is useful
 * without opening every conversation.
 */
fun searchMessages(
    messages: List<ChatMessage>,
    query: String,
    limit: Int = 50,
): List<MessageSearchHit> {
    val needle = query.trim()
    if (needle.isEmpty() || limit <= 0) return emptyList()
    return messages.asSequence()
        .filterNot { it.isExpired() }
        .mapNotNull { message ->
            val source = when {
                message.text.contains(needle, ignoreCase = true) -> message.text
                message.attachment?.fileName?.contains(needle, ignoreCase = true) == true ->
                    message.attachment.fileName.orEmpty()
                else -> null
            } ?: return@mapNotNull null
            MessageSearchHit(
                peerIdHex = message.peerIdHex,
                messageId = message.id,
                snippet = snippetAround(source, needle),
                timestamp = message.timestamp,
                outgoing = message.outgoing,
            )
        }
        .distinctBy { it.messageId }
        .sortedByDescending { it.timestamp }
        .take(limit)
        .toList()
}

internal fun snippetAround(text: String, needle: String, radius: Int = 36): String {
    val compact = text.replace('\n', ' ').trim()
    if (compact.isEmpty()) return ""
    val index = compact.indexOf(needle, ignoreCase = true)
    if (index < 0) return compact.take(radius * 2)
    val start = (index - radius).coerceAtLeast(0)
    val end = (index + needle.length + radius).coerceAtMost(compact.length)
    val prefix = if (start > 0) "…" else ""
    val suffix = if (end < compact.length) "…" else ""
    return prefix + compact.substring(start, end) + suffix
}
