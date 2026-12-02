package com.syna.app.ui

import com.syna.app.data.ChatMessage
import com.syna.app.data.isExpired

/** How many links Chat Info shows at most. */
const val MEDIA_INDEX_LINK_LIMIT = 12

private val URL_PATTERN = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
private const val TRAILING_URL_PUNCTUATION = ".,;:!?'\"]}>"

/**
 * Image attachments from [messages], newest first.
 *
 * The returned messages still carry their [ChatMessage.attachment], so callers can
 * use [ChatMessage.id] for download/open actions.
 */
fun imageAttachments(messages: List<ChatMessage>): List<ChatMessage> =
    messages
        .filter { !it.isExpired() && isImageAttachment(it) }
        .sortedByDescending { it.timestamp }

/**
 * Non-image attachments (files and voice messages) from [messages], newest first.
 */
fun fileAttachments(messages: List<ChatMessage>): List<ChatMessage> =
    messages
        .filter { !it.isExpired() && it.attachment != null && !isImageAttachment(it) }
        .sortedByDescending { it.timestamp }

/**
 * Deduplicated http(s) links found in message text, newest first and capped at [limit].
 *
 * The first (newest) occurrence wins when the same link appears more than once.
 */
fun extractLinks(messages: List<ChatMessage>, limit: Int = MEDIA_INDEX_LINK_LIMIT): List<String> {
    if (limit <= 0) return emptyList()
    val links = LinkedHashSet<String>()
    for (message in messages.sortedByDescending { it.timestamp }) {
        if (message.isExpired()) continue
        for (match in URL_PATTERN.findAll(message.text)) {
            val link = trimLink(match.value)
            if (link.length > "http://".length && links.add(link) && links.size == limit) {
                return links.toList()
            }
        }
    }
    return links.toList()
}

private fun isImageAttachment(message: ChatMessage): Boolean {
    val attachment = message.attachment ?: return false
    return when {
        message.kind.equals("image", ignoreCase = true) -> true
        message.kind.equals("voice", ignoreCase = true) -> false
        else -> attachment.mime.startsWith("image/", ignoreCase = true)
    }
}

private fun trimLink(raw: String): String {
    var end = raw.length
    while (end > 0 && raw[end - 1] in TRAILING_URL_PUNCTUATION) end--
    // Keep balanced parentheses inside paths such as /wiki/Foo_(bar), but drop
    // punctuation that wraps the link in prose, e.g. "(see https://example.com)".
    while (end > 0 && raw[end - 1] == ')') {
        val prefix = raw.substring(0, end)
        if (prefix.count { it == '(' } >= prefix.count { it == ')' }) break
        end--
    }
    return raw.substring(0, end)
}
