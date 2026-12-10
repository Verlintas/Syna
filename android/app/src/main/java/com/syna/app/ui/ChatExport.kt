package com.syna.app.ui

import com.syna.app.data.ChatMessage
import com.syna.app.data.MessageAttachment
import com.syna.app.data.isExpired
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** MIME type handed to `CreateDocument` for a plain-text chat export. */
internal const val CHAT_EXPORT_MIME_TYPE = "text/plain"

/** Longest contact-name part of the suggested document name. */
internal const val CHAT_EXPORT_NAME_MAX_CHARS = 48

/**
 * First line of every export. A plain-text transcript is readable by any app
 * or person that can open the file, and its name or location may reveal who
 * the conversation is with; the warning is part of the artifact, not only of
 * the confirmation dialog.
 */
internal const val CHAT_EXPORT_WARNING =
    "WARNING: This is an UNENCRYPTED plain-text copy of a Syna chat. " +
        "Anyone who can open this file can read the conversation. It contains no keys, " +
        "tokens, or attachment bytes. Keep it somewhere safe and delete it when you are done."

/** Longest attachment file name shown in a transcript line. */
private const val CHAT_EXPORT_ATTACHMENT_MAX_CHARS = 120

/** Character buffer per export, so a large transcript never becomes one string. */
private const val CHAT_EXPORT_BUFFER_CHARS = 8 * 1024

/**
 * Message kinds that describe user-visible content. Reaction, edit, profile,
 * receipt, typing and other control bodies are never written to an export.
 */
private val CHAT_EXPORT_MESSAGE_KINDS = setOf("text", "image", "file", "voice")

private val CHAT_EXPORT_TIMESTAMP_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
private val CHAT_EXPORT_FILE_NAME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

/** Snapshot taken when the user confirms the export warning. */
internal data class ChatExportRequest(
    val contactName: String,
    val synaId: String,
    val messages: List<ChatMessage>,
    val exportedAtMs: Long,
)

/** Local-time timestamp used by the transcript header and each message line. */
internal fun chatExportTimestamp(
    timestampMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): String = CHAT_EXPORT_TIMESTAMP_FORMAT.format(
    Instant.ofEpochMilli(timestampMs).atZone(zone),
)

/**
 * Safe `CreateDocument` suggestion for a 1:1 chat export, for example
 * `syna-chat-Alice-20261201-140500.txt`.
 *
 * The contact part keeps at most [CHAT_EXPORT_NAME_MAX_CHARS] characters and
 * strips directory components, control characters, bidi overrides and
 * characters rejected by document providers.
 */
internal fun chatExportFileName(
    contactName: String,
    nowMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val stamp = CHAT_EXPORT_FILE_NAME_FORMAT.format(Instant.ofEpochMilli(nowMs).atZone(zone))
    return "syna-chat-${sanitizeChatExportName(contactName)}-$stamp.txt"
}

/**
 * Reduces a contact name to one bounded, single-line file-name component.
 * Path separators are removed first, then control/bidi characters and
 * provider-rejected characters are dropped or replaced, whitespace collapses
 * to `-`, and the result falls back to `chat` when nothing usable remains.
 */
internal fun sanitizeChatExportName(raw: String): String {
    val leaf = raw.replace('\\', '/').substringAfterLast('/')
    val builder = StringBuilder(leaf.length)
    var pendingSpace = false
    for (char in leaf) {
        when {
            char.isISOControl() || isBidiControl(char) -> pendingSpace = false
            char in CHAT_EXPORT_NAME_INVALID -> {
                if (builder.isNotEmpty() && builder.last() != '-') builder.append('-')
                pendingSpace = false
            }
            char.isWhitespace() -> pendingSpace = builder.isNotEmpty()
            else -> {
                if (pendingSpace) builder.append('-')
                pendingSpace = false
                builder.append(char)
            }
        }
    }
    return truncateChatExportText(
        builder.toString().trim { it == '-' || it == '.' || it == ' ' },
        CHAT_EXPORT_NAME_MAX_CHARS,
    )
        .trim { it == '-' || it == '.' || it == ' ' }
        .ifBlank { "chat" }
}

/**
 * One transcript line, or null when the message must not be exported.
 *
 * Format is `[yyyy-MM-dd HH:mm:ss] Me: text` for outgoing messages and the
 * contact display name for incoming ones. Attachments append metadata only
 * (`[image] name`, `[file] name`, `[voice] 0:12`); their bytes and keys are
 * never touched. Edited text is always the current text plus `(edited)`.
 */
internal fun formatChatExportLine(
    message: ChatMessage,
    contactName: String,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
): String? {
    if (!isExportableChatMessage(message, nowMs)) return null
    val sender = if (message.outgoing) {
        "Me"
    } else {
        sanitizeChatExportSingleLine(contactName).ifBlank { "Contact" }
    }
    val parts = mutableListOf<String>()
    val text = normalizeChatExportText(message.text)
    if (text.isNotEmpty()) parts += text
    chatExportAttachmentLabel(message.attachment, message.kind)?.let { parts += it }
    if (parts.isEmpty()) return null
    val edited = if ((message.editedAt ?: 0L) > 0L) " (edited)" else ""
    val stamp = chatExportTimestamp(message.timestamp, zone)
    return "[$stamp] $sender: ${parts.joinToString(" ")}$edited"
}

/** True for unexpired user-visible messages; control bodies are excluded. */
internal fun isExportableChatMessage(
    message: ChatMessage,
    nowMs: Long = System.currentTimeMillis(),
): Boolean {
    if (message.kind !in CHAT_EXPORT_MESSAGE_KINDS) return false
    if (message.isExpired(nowMs)) return false
    return message.text.isNotBlank() || message.attachment != null
}

/** Attachment metadata label, or null when there is no exportable attachment. */
internal fun chatExportAttachmentLabel(
    attachment: MessageAttachment?,
    kind: String,
): String? {
    if (attachment == null) return null
    return when (kind) {
        "image" -> "[image] ${chatExportAttachmentName(attachment)}"
        "file" -> "[file] ${chatExportAttachmentName(attachment)}"
        "voice" -> "[voice] ${formatVoiceTotal(attachment.durationMs ?: 0L)}"
        else -> null
    }
}

/**
 * Writes the transcript oldest-first to [output] through a small character
 * buffer. The caller owns [output] and closes it; this function only flushes.
 *
 * No attachment bytes, keys, nonces, blob IDs, server URLs or tokens are
 * written. Each message is formatted and emitted immediately, so memory use is
 * bounded by the buffered writer rather than the transcript size.
 */
internal fun writeChatExport(
    output: OutputStream,
    contactName: String,
    synaId: String,
    messages: List<ChatMessage>,
    exportedAtMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val writer = BufferedWriter(
        OutputStreamWriter(output, Charsets.UTF_8),
        CHAT_EXPORT_BUFFER_CHARS,
    )
    val safeContact = sanitizeChatExportSingleLine(contactName).ifBlank { "Syna user" }
    writer.write("Syna chat export\n")
    writer.write("$CHAT_EXPORT_WARNING\n")
    writer.write("Exported at: ${chatExportTimestamp(exportedAtMs, zone)}\n")
    writer.write("Contact: $safeContact\n")
    writer.write("Syna ID: ${sanitizeChatExportSingleLine(synaId).ifBlank { "unknown" }}\n")
    writer.write("\n")
    messages.asSequence()
        .sortedBy { it.timestamp }
        .forEach { message ->
            val line = formatChatExportLine(message, contactName, exportedAtMs, zone)
                ?: return@forEach
            writer.write(line)
            writer.write("\n")
        }
    writer.flush()
}

private fun chatExportAttachmentName(attachment: MessageAttachment): String {
    val cleaned = sanitizeChatExportSingleLine(attachment.fileName.orEmpty())
    return if (cleaned.isBlank()) {
        "(unnamed)"
    } else {
        truncateChatExportText(cleaned, CHAT_EXPORT_ATTACHMENT_MAX_CHARS)
    }
}

/** Replaces line breaks/controls with spaces, drops bidi overrides, and trims. */
internal fun sanitizeChatExportSingleLine(raw: String): String {
    if (raw.isEmpty()) return ""
    val builder = StringBuilder(raw.length)
    var pendingSpace = false
    for (char in raw) {
        when {
            char.isWhitespace() || char.isISOControl() -> pendingSpace = builder.isNotEmpty()
            isBidiControl(char) -> Unit
            else -> {
                if (pendingSpace) builder.append(' ')
                pendingSpace = false
                builder.append(char)
            }
        }
    }
    return builder.toString().trim()
}

/** Keeps user text readable while removing carriage returns and controls. */
private fun normalizeChatExportText(raw: String): String {
    if (raw.isEmpty()) return ""
    val builder = StringBuilder(raw.length)
    var previousWasCarriageReturn = false
    for (char in raw) {
        when {
            char == '\r' -> {
                builder.append('\n')
                previousWasCarriageReturn = true
            }
            char == '\n' -> {
                if (!previousWasCarriageReturn) builder.append('\n')
                previousWasCarriageReturn = false
            }
            char == '\t' -> {
                builder.append('\t')
                previousWasCarriageReturn = false
            }
            char.isISOControl() -> {
                builder.append(' ')
                previousWasCarriageReturn = false
            }
            else -> {
                builder.append(char)
                previousWasCarriageReturn = false
            }
        }
    }
    return builder.toString().trim()
}

/** Truncates by UTF-16 units without splitting a surrogate pair. */
private fun truncateChatExportText(value: String, maxChars: Int): String {
    if (value.length <= maxChars) return value
    var end = maxChars
    if (end > 0 && value[end - 1].isHighSurrogate()) end -= 1
    return value.substring(0, end)
}

private fun isBidiControl(char: Char): Boolean =
    char in '\u202A'..'\u202E' ||
        char in '\u2066'..'\u2069' ||
        char == '\u200E' ||
        char == '\u200F' ||
        char == '\u061C'

private val CHAT_EXPORT_NAME_INVALID = setOf(
    '/',
    '\\',
    ':',
    '*',
    '?',
    '"',
    '<',
    '>',
    '|',
)
