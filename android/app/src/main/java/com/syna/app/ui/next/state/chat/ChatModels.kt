package com.syna.app.ui.next.state.chat

import androidx.compose.runtime.Immutable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

/**
 * Presentation models for the milestone-3 chat surfaces.
 *
 * These types are deliberately free of repository, protocol and Android
 * dependencies. Milestone 4 maps `ChatMessage`, `StoredGroup` and the system
 * event log onto this model; the composables only ever see this contract.
 * Keeping the mapping explicit means a media download state or a reaction can
 * never be faked by the UI layer: every visible state has to exist in the
 * presentation model first.
 */

enum class ChatKind {
    DIRECT,
    GROUP,
}

/** Presence is a person property, not a dot colour. */
enum class ChatPresence {
    ONLINE,
    AWAY,
    OFFLINE,
}

/** Local delivery state of an outgoing message. */
enum class DeliveryState {
    QUEUED,
    SENDING,
    SENT,
    DELIVERED,
    READ,
    FAILED,
}

enum class MessageKind {
    TEXT,
    VOICE,
    IMAGE,
    FILE,
    MEDIA,
}

/** Download state for a file or media attachment. */
enum class AttachmentTransfer {
    NONE,
    DOWNLOADING,
    READY,
    FAILED,
}

/**
 * Typed message bodies. A bubble cannot accidentally render a file as a text
 * message, and the search index can see every kind without guessing from a
 * `kind` string.
 */
@Immutable
sealed interface MessageContent {
    val kind: MessageKind

    /** Text used by the in-chat search. */
    val searchableText: String

    /** One-line text used by reply quotes, pinned rows and notifications. */
    val previewText: String

    @Immutable
    data class Text(val text: String) : MessageContent {
        override val kind: MessageKind = MessageKind.TEXT
        override val searchableText: String get() = text
        override val previewText: String get() = text
    }

    @Immutable
    data class Voice(
        val durationMs: Long,
        val waveform: List<Float>,
        val transcript: String? = null,
        val blobId: String? = null,
        val serverId: String = "",
    ) : MessageContent {
        override val kind: MessageKind = MessageKind.VOICE
        override val searchableText: String
            get() = listOfNotNull(transcript, "Voice message").joinToString(" ")
        override val previewText: String
            get() = transcript?.take(96) ?: "Voice message · ${formatDuration(durationMs)}"
    }

    @Immutable
    data class Image(
        val caption: String? = null,
        val aspectRatio: Float = 4f / 3f,
        val seed: Int = 0,
        val blobId: String? = null,
        val serverId: String = "",
    ) : MessageContent {
        override val kind: MessageKind = MessageKind.IMAGE
        override val searchableText: String
            get() = listOfNotNull(caption, "Photo").joinToString(" ")
        override val previewText: String get() = caption?.take(96) ?: "Photo"
    }

    @Immutable
    data class File(
        val fileName: String,
        val mime: String,
        val bytes: Long,
        val caption: String? = null,
        val blobId: String? = null,
        val serverId: String = "",
    ) : MessageContent {
        override val kind: MessageKind = MessageKind.FILE
        override val searchableText: String
            get() = listOfNotNull(fileName, mime, caption).joinToString(" ")
        override val previewText: String
            get() = caption?.take(96) ?: "$fileName · ${formatFileSize(bytes)}"
    }

    @Immutable
    data class Media(
        val title: String,
        val durationMs: Long,
        val caption: String? = null,
        val seed: Int = 0,
    ) : MessageContent {
        override val kind: MessageKind = MessageKind.MEDIA
        override val searchableText: String
            get() = listOfNotNull(title, caption, "Video").joinToString(" ")
        override val previewText: String
            get() = caption?.take(96) ?: "$title · ${formatDuration(durationMs)}"
    }
}

@Immutable
data class ReactionUi(
    val emoji: String,
    val count: Int,
    val selfReacted: Boolean = false,
)

@Immutable
data class ReplySnippet(
    val messageId: String,
    val senderName: String,
    val preview: String,
    val outgoing: Boolean,
)

/**
 * Burn-after-read is represented explicitly rather than as a boolean plus a
 * timer hidden in the screen. That keeps the reveal gesture honest: an
 * unrevealed message has no readable body anywhere in the model.
 */
@Immutable
data class BurnUi(
    val afterReadMs: Long,
    val remainingMs: Long? = null,
    val revealed: Boolean = true,
    /** Wall-clock expiry for the local copy, when the relay has started it. */
    val expiresAtMs: Long? = null,
)

@Immutable
data class ChatMessageUi(
    val id: String,
    val senderId: String,
    val senderName: String,
    val senderInitials: String,
    val outgoing: Boolean,
    val timestampMs: Long,
    val content: MessageContent,
    val delivery: DeliveryState = DeliveryState.READ,
    val editedAtMs: Long? = null,
    val reply: ReplySnippet? = null,
    val reactions: List<ReactionUi> = emptyList(),
    val burn: BurnUi? = null,
    val pinned: Boolean = false,
    val transfer: AttachmentTransfer = AttachmentTransfer.READY,
    val transferProgress: Float = 0f,
    val failedReason: String? = null,
) {
    val isEdited: Boolean get() = editedAtMs != null

    val isPending: Boolean
        get() = delivery == DeliveryState.QUEUED ||
            delivery == DeliveryState.SENDING ||
            delivery == DeliveryState.FAILED

    val canEdit: Boolean
        get() = outgoing &&
            delivery != DeliveryState.FAILED &&
            delivery != DeliveryState.QUEUED &&
            content is MessageContent.Text

    val canDownload: Boolean
        get() = content is MessageContent.File &&
            transfer != AttachmentTransfer.READY &&
            transfer != AttachmentTransfer.DOWNLOADING

    val hasAttachment: Boolean
        get() = content is MessageContent.File ||
            content is MessageContent.Image ||
            content is MessageContent.Media ||
            content is MessageContent.Voice

    fun reaction(emoji: String): ReactionUi? = reactions.firstOrNull { it.emoji == emoji }
}

/** A system row in a group timeline. */
enum class SystemEventKind {
    CREATED,
    JOINED,
    LEFT,
    ADDED,
    REMOVED,
    NAME_CHANGED,
    ROLE_CHANGED,
    OWNER_CHANGED,
    SECURITY,
    PINNED,
    INVITE,
}

@Immutable
data class ChatSystemEventUi(
    val id: String,
    val timestampMs: Long,
    val kind: SystemEventKind,
    val actorName: String,
    val targetName: String? = null,
    val detail: String? = null,
)

/**
 * The timeline is a single ordered list so a day separator, an unread marker
 * and a system event can never be laid out twice by two independent lists.
 */
@Immutable
sealed interface ChatTimelineItem {
    val key: String

    @Immutable
    data class Day(
        val epochDay: Long,
        val label: String,
    ) : ChatTimelineItem {
        override val key: String = "day-$epochDay"
    }

    @Immutable
    data class Message(val message: ChatMessageUi) : ChatTimelineItem {
        override val key: String = "message-${message.id}"
    }

    @Immutable
    data object Unread : ChatTimelineItem {
        override val key: String = "unread"
    }

    @Immutable
    data class System(val event: ChatSystemEventUi) : ChatTimelineItem {
        override val key: String = "system-${event.id}"
    }
}

@Immutable
data class ChatSearchHit(
    val messageId: String,
    val senderName: String,
    val snippet: String,
    val timestampMs: Long,
    val outgoing: Boolean,
    val kind: MessageKind,
)

@Immutable
data class DayLabel(
    val epochDay: Long,
    val label: String,
)

/**
 * Build the visible timeline.
 *
 * Ordering uses the messages' own timestamps; the caller is not required to
 * pre-sort. The unread marker is placed after the message the user last read,
 * and is omitted when that message is no longer present (for example after a
 * local delete). This is a pure function, so the 320dp and 200% gates can be
 * exercised without a repository.
 */
fun buildChatTimeline(
    messages: List<ChatMessageUi>,
    systemEvents: List<ChatSystemEventUi> = emptyList(),
    unreadAfterMessageId: String? = null,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): List<ChatTimelineItem> {
    if (messages.isEmpty() && systemEvents.isEmpty()) return emptyList()
    val entries = buildList<TimelineEntry> {
        messages.forEach { add(TimelineEntry.MessageEntry(it)) }
        systemEvents.forEach { add(TimelineEntry.SystemEntry(it)) }
    }.sortedWith(
        compareBy<TimelineEntry> { it.timestampMs }.thenBy { it.tieBreaker },
    )

    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    // Localized weekday names carry no English "Today"/"Yesterday" literals and
    // still read as a day header. Older days fall back to the locale's short date.
    val recentFormatter = DateTimeFormatter.ofPattern("EEEE", locale)
    val labelFormatter = DateTimeFormatter.ofPattern("EEEE, MMM d", locale)
    val olderFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", locale)
    val result = ArrayList<ChatTimelineItem>(entries.size + 4)
    var currentDay: LocalDate? = null
    var unreadInserted = false

    for (entry in entries) {
        val day = Instant.ofEpochMilli(entry.timestampMs).atZone(zone).toLocalDate()
        if (day != currentDay) {
            currentDay = day
            val label = when {
                day == today || day == today.minusDays(1) -> day.format(recentFormatter)
                day.year == today.year -> day.format(labelFormatter)
                else -> day.format(olderFormatter)
            }
            result += ChatTimelineItem.Day(day.toEpochDay(), label)
        }
        when (entry) {
            is TimelineEntry.MessageEntry -> {
                result += ChatTimelineItem.Message(entry.message)
                if (!unreadInserted &&
                    unreadAfterMessageId != null &&
                    entry.message.id == unreadAfterMessageId
                ) {
                    result += ChatTimelineItem.Unread
                    unreadInserted = true
                }
            }

            is TimelineEntry.SystemEntry -> result += ChatTimelineItem.System(entry.event)
        }
    }
    return result
}

private sealed interface TimelineEntry {
    val timestampMs: Long
    val tieBreaker: Long

    data class MessageEntry(val message: ChatMessageUi) : TimelineEntry {
        override val timestampMs: Long get() = message.timestampMs
        override val tieBreaker: Long = 1L
    }

    data class SystemEntry(val event: ChatSystemEventUi) : TimelineEntry {
        override val timestampMs: Long get() = event.timestampMs
        override val tieBreaker: Long = 0L
    }
}

/**
 * Case-insensitive message search across text, captions, file names and voice
 * transcripts. Results are newest first; the draft message and transient
 * states never reach this function because the caller passes persisted items.
 */
fun searchChatMessages(
    messages: List<ChatMessageUi>,
    query: String,
    limit: Int = 40,
): List<ChatSearchHit> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return messages.asReversed().asSequence()
        .mapNotNull { message ->
            val haystack = buildString {
                append(message.senderName)
                append(' ')
                append(message.content.searchableText)
                message.reply?.let {
                    append(' ')
                    append(it.preview)
                }
                message.reactions.forEach {
                    append(' ')
                    append(it.emoji)
                }
            }
            val index = haystack.indexOf(needle, ignoreCase = true)
            if (index < 0) return@mapNotNull null
            ChatSearchHit(
                messageId = message.id,
                senderName = if (message.outgoing) "You" else message.senderName,
                snippet = snippetAround(haystack, index, needle.length),
                timestampMs = message.timestampMs,
                outgoing = message.outgoing,
                kind = message.content.kind,
            )
        }
        .take(limit.coerceAtLeast(0))
        .toList()
}

private fun snippetAround(text: String, index: Int, needleLength: Int): String {
    val before = 26
    val after = 58
    val start = (index - before).coerceAtLeast(0)
    val end = (index + needleLength + after).coerceAtMost(text.length)
    return buildString {
        if (start > 0) append('…')
        append(text.substring(start, end).trim())
        if (end < text.length) append('…')
    }
}

/** A stable, compact one-line message preview for a pinned banner. */
fun previewForMessage(message: ChatMessageUi): String = when (val content = message.content) {
    is MessageContent.Voice -> content.previewText
    is MessageContent.Image -> content.previewText
    is MessageContent.File -> content.previewText
    is MessageContent.Media -> content.previewText
    is MessageContent.Text -> content.text.replace('\n', ' ').take(120)
}

/** 00:07, 03:42, 1:02:03. */
fun formatDuration(durationMs: Long, locale: Locale = Locale.getDefault()): String {
    val totalSeconds = (max(0L, durationMs) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(locale, hours, minutes, seconds)
    } else {
        "%d:%02d".format(locale, minutes, seconds)
    }
}

/** 950 B, 12.4 KB, 4.8 MB, 1.2 GB. */
fun formatFileSize(bytes: Long, locale: Locale = Locale.getDefault()): String {
    val safe = max(0L, bytes)
    if (safe < 1024L) return "$safe B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = safe.toDouble() / 1024.0
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val pattern = if (value >= 100.0) "%.0f %s" else "%.1f %s"
    return String.format(locale, pattern, value, units[unit])
}

/** 24s, 4m, 2h. Used by burn-after-read and invite expiry. */
fun formatShortCountdown(remainingMs: Long): String {
    val seconds = ceil(max(0L, remainingMs) / 1000.0).toLong()
    return when {
        seconds < 60L -> "${seconds}s"
        seconds < 3600L -> "${seconds / 60L}m"
        seconds < 86_400L -> "${seconds / 3600L}h"
        else -> "${seconds / 86_400L}d"
    }
}

/** A deterministic clock label in the 24-hour form used across the new UI. */
fun formatClock(
    timestampMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = DateTimeFormatter
    .ofPattern("HH:mm", locale)
    .withZone(zone)
    .format(Instant.ofEpochMilli(timestampMs))

/** A longer timestamp for media and message details, formatted for the locale. */
fun formatDateTime(
    timestampMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = DateTimeFormatter
    .ofPattern("MMM d, HH:mm", locale)
    .withZone(zone)
    .format(Instant.ofEpochMilli(timestampMs))

/** The initials shown by avatars, capped so a long name cannot overflow a disc. */
fun initialsFor(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return "?"
    return when {
        words.size == 1 -> words[0].take(2).uppercase(Locale.getDefault())
        else -> (words.first().take(1) + words.last().take(1)).uppercase(Locale.getDefault())
    }
}

/** Approximate read progress for a voice waveform at a playback position. */
fun waveformProgress(positionMs: Long, durationMs: Long): Float =
    if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
