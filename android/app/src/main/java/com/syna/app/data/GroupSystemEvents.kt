package com.syna.app.data

import com.syna.core.GroupEventInfo
import kotlinx.serialization.Serializable

/**
 * A verified group membership event retained for the system timeline.
 *
 * Values only reach this model after the Rust core verified the signed event
 * against its actor's Ed25519 key and the relay's actor label. The server's
 * sequence is the dedupe key and the local retention cursor.
 */
@Serializable
data class GroupSystemEvent(
    /** Relay-assigned event sequence; always greater than zero. */
    val eventSeq: Long,
    /** `create`, `add`, `remove`, `leave`, `update_name`, `update_avatar`, `role_change`, or `transfer_owner`. */
    val action: String,
    /** Verified actor Syna ID as lowercase hex. */
    val actorIdHex: String,
    /** Target member Syna ID as lowercase hex, for add/remove/leave. */
    val targetIdHex: String? = null,
    /** Signed group name, bounded by the core decoder. */
    val name: String? = null,
    /** Signed event time in Unix milliseconds. */
    val timestamp: Long,
    /** `owner`, `admin`, or `member`, for create/add. */
    val role: String? = null,
    /** Server receipt time in Unix milliseconds, used to order if needed. */
    val createdAt: Long = 0,
    /** Previous membership hash as lowercase hex. */
    val previousHashHex: String = "",
    /** Whether an avatar event carries a new photo (`false` clears it). */
    val avatarPresent: Boolean = false,
) {
    /** Effective timeline time: the signed event time, or server receipt time. */
    val timelineTimestamp: Long
        get() = timestamp.takeIf { it > 0 } ?: createdAt
}

/** Maximum number of system events retained locally per group. */
const val MAX_GROUP_SYSTEM_EVENTS_PER_GROUP = 500

/** Maximum number of characters of a group or member name shown in a system row. */
const val MAX_GROUP_SYSTEM_EVENT_NAME_CHARS = 64

/**
 * PRO-05 removal limitation, shown wherever a member is removed.
 *
 * Removal advances the MLS epoch, so the removed member stops receiving new
 * messages. It is not cryptographic erasure: a removed member who keeps their
 * old epoch state can still decrypt what was sent before the removal.
 */
const val GROUP_REMOVAL_READ_WARNING =
    "This member can still read messages sent before their removal."

/** Stable signed action names emitted by the core decoder. */
object GroupEventAction {
    const val CREATE = "create"
    const val ADD = "add"
    const val REMOVE = "remove"
    const val LEAVE = "leave"
    const val UPDATE_NAME = "update_name"
    const val UPDATE_AVATAR = "update_avatar"
    const val TRANSFER_OWNER = "transfer_owner"

    /** Owner-signed promotion or demotion of a member. */
    const val ROLE_CHANGE = "role_change"
}

/**
 * Merges freshly verified events into the locally retained list.
 *
 * Events are deduped by [GroupSystemEvent.eventSeq], keeping the newest
 * verified copy, sorted by sequence, and bounded to
 * [MAX_GROUP_SYSTEM_EVENTS_PER_GROUP]. Input order does not matter.
 */
fun mergeGroupSystemEvents(
    existing: List<GroupSystemEvent>,
    incoming: List<GroupSystemEvent>,
): List<GroupSystemEvent> {
    val bySeq = LinkedHashMap<Long, GroupSystemEvent>(existing.size + incoming.size)
    for (event in existing) {
        if (event.eventSeq > 0) bySeq[event.eventSeq] = event
    }
    for (event in incoming) {
        if (event.eventSeq > 0) bySeq[event.eventSeq] = event
    }
    return bySeq.values
        .sortedBy { it.eventSeq }
        .takeLast(MAX_GROUP_SYSTEM_EVENTS_PER_GROUP)
}

/** Locally retained, verified events for one group, oldest first. */
fun PersistedState.groupEventsFor(groupIdHex: String): List<GroupSystemEvent> =
    groupEventsByGroup[groupIdHex]
        .orEmpty()
        .filter { it.eventSeq > 0 }
        .distinctBy { it.eventSeq }
        .sortedWith(compareBy({ it.eventSeq }, { it.timelineTimestamp }))
        .takeLast(MAX_GROUP_SYSTEM_EVENTS_PER_GROUP)

/** Highest retained event sequence for a group, or zero when none is known. */
fun PersistedState.groupEventCursorFor(groupIdHex: String): Long =
    groupEventsByGroup[groupIdHex].orEmpty()
        .maxOfOrNull { it.eventSeq }
        ?.coerceAtLeast(0)
        ?: 0L

/**
 * Maps one core-verified history record into the retained local model.
 *
 * Returns `null` for a non-monotonic sequence or a sequence that cannot be
 * represented as a positive [Long]. Oversized signed/server timestamps are
 * flattened so ordering stays total instead of wrapping negative.
 */
fun groupSystemEventFromInfo(info: GroupEventInfo): GroupSystemEvent? {
    if (info.eventSeq == 0uL || info.eventSeq > Long.MAX_VALUE.toULong()) return null
    return GroupSystemEvent(
        eventSeq = info.eventSeq.toLong(),
        action = info.action,
        actorIdHex = info.actorIdHex,
        targetIdHex = info.targetIdHex,
        name = info.name,
        timestamp = info.timestamp.toSafeTimelineLong(),
        role = info.role,
        createdAt = info.createdAt.toSafeTimelineLong(),
        previousHashHex = info.previousHashHex,
        avatarPresent = info.avatarPresent,
    )
}

private fun ULong.toSafeTimelineLong(): Long =
    if (this > Long.MAX_VALUE.toULong()) 0L else toLong()

/** One row of a group chat timeline, before date-stamp decoration. */
sealed interface GroupTimelineItem {
    /** Time used to interleave messages and system events. */
    val timestamp: Long

    /** A decrypted group message. */
    data class Message(val message: ChatMessage) : GroupTimelineItem {
        override val timestamp: Long get() = message.timestamp
    }

    /** A verified membership/system event. */
    data class SystemEvent(val event: GroupSystemEvent) : GroupTimelineItem {
        override val timestamp: Long get() = event.timelineTimestamp
    }
}

/**
 * Interleaves messages and verified system events by timestamp.
 *
 * At an identical timestamp the system event sorts first: the membership change
 * existed before any message that could rely on it. Message order is preserved
 * for equal timestamps.
 */
fun groupTimeline(
    messages: List<ChatMessage>,
    events: List<GroupSystemEvent>,
): List<GroupTimelineItem> =
    (messages.map { GroupTimelineItem.Message(it) } +
        events
            .filter { it.eventSeq > 0 }
            .distinctBy { it.eventSeq }
            .map { GroupTimelineItem.SystemEvent(it) })
        .sortedWith(
            compareBy<GroupTimelineItem> { it.timestamp }
                .thenBy { if (it is GroupTimelineItem.SystemEvent) 0 else 1 },
        )

/**
 * Resolves a system row's text with local display names.
 *
 * The local user is shown by their own display name, contacts use the local
 * nickname before the signed display name, and unknown identities fall back to
 * a shortened Syna ID.
 */
fun PersistedState.groupSystemEventText(
    event: GroupSystemEvent,
    selfIdHex: String,
    selfName: String,
): String {
    val actorName = replySenderNameFor(event.actorIdHex, selfIdHex, selfName)
    val targetName = event.targetIdHex
        ?.takeIf { it.isNotBlank() }
        ?.let { replySenderNameFor(it, selfIdHex, selfName) }
    return groupSystemEventLabel(event, actorName, targetName)
}

/**
 * Builds the human-readable label for a verified system event.
 *
 * Names are sanitized and bounded here as a second line of defense: signed
 * group names are already validated by the core, but local contact names and
 * older persisted state are not trusted for layout.
 */
fun groupSystemEventLabel(
    event: GroupSystemEvent,
    actorName: String,
    targetName: String? = null,
): String {
    val actor = boundedSystemEventName(actorName)
        .ifBlank { shortSynaId(event.actorIdHex) }
    val target = boundedSystemEventName(targetName.orEmpty())
        .ifBlank {
            event.targetIdHex
                ?.takeIf { it.isNotBlank() }
                ?.let(::shortSynaId)
                ?: "a member"
        }
    val groupName = boundedSystemEventName(event.name.orEmpty())
        .ifBlank { "the group" }
    return when (event.action) {
        GroupEventAction.CREATE ->
            "$actor created the group ‘$groupName’"
        GroupEventAction.ADD ->
            "$actor added $target"
        GroupEventAction.REMOVE ->
            "$actor removed $target. $GROUP_REMOVAL_READ_WARNING"
        GroupEventAction.LEAVE ->
            "$target left"
        GroupEventAction.UPDATE_NAME ->
            "$actor renamed the group to ‘$groupName’"
        GroupEventAction.UPDATE_AVATAR ->
            "$actor changed the group photo"
        GroupEventAction.TRANSFER_OWNER ->
            "$actor transferred ownership to $target"
        GroupEventAction.ROLE_CHANGE ->
            "$actor changed $target’s role to ${event.role?.let(::roleDisplayName) ?: "member"}"
        else ->
            "$actor updated the group"
    }
}

/** Lowercase-safe role label for system rows. */
fun roleDisplayName(role: String): String = when (role.trim().lowercase()) {
    "owner" -> "owner"
    "admin" -> "admin"
    else -> "member"
}

/**
 * Removes control and bidi-formatting characters, collapses whitespace, and
 * bounds a name used inside a system chip.
 */
internal fun boundedSystemEventName(raw: String): String {
    val cleaned = buildString(raw.length.coerceAtMost(MAX_GROUP_SYSTEM_EVENT_NAME_CHARS)) {
        raw.forEach { character ->
            when {
                character == '\n' || character == '\r' || character == '\t' -> append(' ')
                character.isISOControl() -> Unit
                character in BIDI_FORMAT_CHARS -> Unit
                else -> append(character)
            }
        }
    }.replace(WHITESPACE_RUN, " ").trim()
    if (cleaned.codePointCount(0, cleaned.length) <= MAX_GROUP_SYSTEM_EVENT_NAME_CHARS) {
        return cleaned
    }
    // Reserve one scalar for the ellipsis and never split a surrogate pair.
    var index = 0
    var remaining = MAX_GROUP_SYSTEM_EVENT_NAME_CHARS - 1
    while (index < cleaned.length && remaining > 0) {
        index += Character.charCount(cleaned.codePointAt(index))
        remaining -= 1
    }
    return cleaned.substring(0, index).trimEnd() + "…"
}

private val WHITESPACE_RUN = Regex("\\s+")

private val BIDI_FORMAT_CHARS: Set<Char> = setOf(
    '\u061c',
    '\u200e',
    '\u200f',
    '\u202a',
    '\u202b',
    '\u202c',
    '\u202d',
    '\u202e',
    '\u2066',
    '\u2067',
    '\u2068',
    '\u2069',
)
