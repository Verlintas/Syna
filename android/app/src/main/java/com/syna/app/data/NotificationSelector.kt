package com.syna.app.data

import java.security.MessageDigest

/**
 * Pure notification routing for [com.syna.app.SynaDeliveryService].
 *
 * Kept free of Android imports so multi-server bursts, startup baselining,
 * mute/visibility handling and the bounded dedupe set can be unit tested on
 * the JVM.
 */

/** One server snapshot together with the stable relay id it belongs to. */
data class NotificationServerState(
    val serverId: String,
    val state: PersistedState,
)

/** One incoming message that should be reflected in a notification. */
data class IncomingNotification(
    val key: String,
    val serverId: String,
    val conversationId: String,
    val message: ChatMessage,
    val state: PersistedState,
) {
    val notificationId: Int get() = notificationIdFor(serverId, conversationId)
}

data class NotificationSelection(
    /** Notifications to post/update, oldest first. May contain several per conversation. */
    val notifications: List<IncomingNotification>,
    /**
     * Keys observed in this snapshot that are recent enough to matter. Add these
     * to the bounded dedupe set even when no notification was shown (app visible
     * or conversation muted) so they are never replayed later.
     */
    val observedKeys: List<String>,
    /**
     * New per-server high-water timestamps. Persist these; they make evicted
     * dedupe keys and already-read messages unreplayable after the bounded key
     * set forgets them.
     */
    val highWaterMsByServer: Map<String, Long> = emptyMap(),
)

/** Messages older than this when the service starts are baseline, not news. */
const val NOTIFICATION_STARTUP_GRACE_MS = 10_000L

/** Keeps per-conversation notification ids away from the connection notification id. */
const val MESSAGE_NOTIFICATION_ID_BASE = 2_000

/** Keeps per-server summary notification ids in a disjoint range. */
const val MESSAGE_SUMMARY_NOTIFICATION_ID_BASE = 1_100_000

/** Maximum conversation lines shown in one summary's InboxStyle. */
const val NOTIFICATION_SUMMARY_MAX_LINES = 5

/** Upper bound on remembered `serverId:messageId` keys (oldest evicted first). */
const val DEFAULT_NOTIFICATION_KEY_CAPACITY = 1_000

private const val MESSAGE_NOTIFICATION_ID_RANGE = 1_000_000
private const val NOTIFICATION_GROUP_KEY_PREFIX = "syna-messages-"

fun notificationMessageKey(serverId: String, messageId: String): String = "$serverId:$messageId"

/** Conversation id used for notification routing, groups included. */
fun notificationConversationId(message: ChatMessage): String =
    message.groupIdHex?.takeIf { it.isNotBlank() } ?: message.peerIdHex

/**
 * Stable per-conversation notification id. Different conversations on the same
 * server, and the same conversation on different servers, get different ids.
 *
 * The id is derived with SHA-256 instead of [String.hashCode] so unrelated
 * server/conversation pairs are very unlikely to collide in the notification
 * shade.
 */
fun notificationIdFor(serverId: String, conversationId: String): Int {
    val hash = stableNotificationHash("child\u0000$serverId\u0000$conversationId")
    return MESSAGE_NOTIFICATION_ID_BASE + (hash % MESSAGE_NOTIFICATION_ID_RANGE)
}

/**
 * Stable Android notification group key for one server.
 *
 * Only the relay server id is used; a display name can change at any time and
 * must never become part of an internal key. The id is hashed so the key does
 * not expose server metadata.
 */
fun notificationGroupKeyFor(serverId: String): String {
    val hash = stableNotificationHash("group\u0000$serverId")
    return NOTIFICATION_GROUP_KEY_PREFIX + hash.toString(16).padStart(8, '0')
}

/** Stable summary notification id for one server, disjoint from child ids. */
fun notificationSummaryIdFor(serverId: String): Int {
    val hash = stableNotificationHash("summary\u0000$serverId")
    return MESSAGE_SUMMARY_NOTIFICATION_ID_BASE + (hash % MESSAGE_NOTIFICATION_ID_RANGE)
}

private fun stableNotificationHash(value: String): Int {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
    var hash = 0
    for (index in 0 until 4) {
        hash = (hash shl 8) or (digest[index].toInt() and 0xff)
    }
    return hash and 0x7fffffff
}

/**
 * Selects every incoming message that is new since the last poll.
 *
 * [sinceMs] is normally `serviceStartedAtMs - NOTIFICATION_STARTUP_GRACE_MS`:
 * older messages are ignored as a startup baseline while anything newer in the
 * first snapshot notifies once. Messages seen while the app is visible or while
 * their conversation is muted are still returned in [NotificationSelection.observedKeys]
 * so they will not be announced later.
 */
fun selectNewIncoming(
    previousKeys: Set<String>,
    servers: List<NotificationServerState>,
    sinceMs: Long,
    isAppVisible: Boolean,
    nowMs: Long = System.currentTimeMillis(),
    highWaterMsByServer: Map<String, Long> = emptyMap(),
): NotificationSelection {
    val candidates = LinkedHashMap<String, IncomingNotification>()
    // Only servers present in this snapshot keep a high-water entry; a removed
    // server's metadata is dropped instead of being persisted forever.
    val highWater = LinkedHashMap<String, Long>()
    for (server in servers) {
        val previousHighWater = highWaterMsByServer[server.serverId] ?: 0L
        var nextHighWater = previousHighWater
        for (message in server.state.messages) {
            if (message.outgoing) continue
            val timestamp = message.timestamp
            // Old messages are deliberately not remembered: they can never
            // become news, and re-adding them would churn the bounded set.
            if (timestamp < sinceMs) continue
            if (timestamp > nextHighWater) nextHighWater = timestamp
            // Read messages are never news, even when their dedupe key was
            // evicted. Still advance the high-water mark so they stay silent.
            if (message.read) continue
            if (previousHighWater > 0 && timestamp <= previousHighWater) continue
            val key = notificationMessageKey(server.serverId, message.id)
            if (key in previousKeys || candidates.containsKey(key)) continue
            candidates[key] = IncomingNotification(
                key = key,
                serverId = server.serverId,
                conversationId = notificationConversationId(message),
                message = message,
                state = server.state,
            )
        }
        if (nextHighWater > 0) highWater[server.serverId] = nextHighWater
    }

    val ordered = candidates.values.sortedWith(
        compareBy<IncomingNotification> { it.message.timestamp }.thenBy { it.key },
    )
    val observedKeys = ordered.map { it.key }
    if (isAppVisible) {
        return NotificationSelection(
            notifications = emptyList(),
            observedKeys = observedKeys,
            highWaterMsByServer = highWater,
        )
    }
    val notifications = ordered.filter { candidate ->
        !candidate.state.isMutedNow(candidate.conversationId, nowMs)
    }
    return NotificationSelection(
        notifications = notifications,
        observedKeys = observedKeys,
        highWaterMsByServer = highWater,
    )
}

/** Conversations in [state] that still deserve a notification child. */
fun activeConversationIdsFor(
    state: PersistedState,
    nowMs: Long = System.currentTimeMillis(),
): Set<String> =
    state.messages.asSequence()
        .filter { !it.outgoing && !it.read }
        .map(::notificationConversationId)
        .filterNot { state.isMutedNow(it, nowMs) }
        .toSet()

/** One conversation as it should appear in a server's summary notification. */
data class NotificationConversationSummary(
    val conversationId: String,
    val displayName: String,
    val newMessageCount: Int,
    val newestTimestamp: Long = 0,
)

/** Everything the Android layer needs to render one per-server summary. */
data class NotificationSummaryContent(
    val serverId: String,
    val groupKey: String,
    val notificationId: Int,
    val hideDetails: Boolean,
    val title: String,
    val bigContentTitle: String,
    val text: String,
    val lines: List<String>,
    val totalConversations: Int,
    val totalMessages: Int,
)

/**
 * Builds a privacy-safe summary for one server. The caller supplies raw names;
 * when [hideDetails] is set they are never copied into the result.
 */
fun buildNotificationSummary(
    serverId: String,
    serverName: String,
    conversations: List<NotificationConversationSummary>,
    hideDetails: Boolean,
): NotificationSummaryContent {
    val ordered = conversations.sortedWith(
        compareByDescending<NotificationConversationSummary> { it.newestTimestamp }
            .thenBy { it.conversationId },
    )
    val shown = ordered.take(NOTIFICATION_SUMMARY_MAX_LINES)
    val totalConversations = ordered.size
    val totalMessages = ordered.sumOf { it.newMessageCount.coerceAtLeast(1) }
    val publicTitle = serverName.trim().ifBlank { "Syna" }
    val title = if (hideDetails) "Syna" else publicTitle
    val countText = summaryCountText(totalConversations, totalMessages)
    val text = if (hideDetails) countText else "$countText on $publicTitle"
    val lines = shown.map { conversation ->
        val count = conversation.newMessageCount.coerceAtLeast(1)
        val messageText = if (count == 1) "New message" else "$count new messages"
        if (hideDetails) {
            messageText
        } else {
            val name = conversation.displayName.trim().ifBlank { "Syna user" }
            "$name · $messageText"
        }
    }
    return NotificationSummaryContent(
        serverId = serverId,
        groupKey = notificationGroupKeyFor(serverId),
        notificationId = notificationSummaryIdFor(serverId),
        hideDetails = hideDetails,
        title = title,
        bigContentTitle = title,
        text = text,
        lines = lines,
        totalConversations = totalConversations,
        totalMessages = totalMessages,
    )
}

private fun summaryCountText(conversations: Int, messages: Int): String = when {
    conversations == 1 && messages == 1 -> "1 new message"
    conversations == 1 -> "$messages new messages"
    else -> "$conversations conversations · $messages new messages"
}

/** One live child notification, kept so summaries can be rebuilt or removed. */
data class ActiveNotificationConversation(
    val serverId: String,
    val conversationId: String,
    val newMessageCount: Int,
    val newestTimestamp: Long,
)

/** Summaries to post now plus stale summary ids that must be cancelled. */
data class NotificationSummaryPlan(
    val summaries: List<NotificationSummaryContent>,
    val summaryIdsToCancel: List<Int>,
)

/**
 * Pure reconciliation for per-server summaries.
 *
 * Active children whose conversation was read, muted or deleted disappear from
 * the plan; when a server is left with no children its old summary id is
 * returned in [NotificationSummaryPlan.summaryIdsToCancel].
 */
fun planNotificationSummaries(
    servers: List<NotificationServerState>,
    activeConversations: List<ActiveNotificationConversation>,
    previousSummaryServerIds: Set<String>,
    nowMs: Long = System.currentTimeMillis(),
): NotificationSummaryPlan {
    val serversById = servers.associateBy { it.serverId }
    val activeByServer = activeConversations
        .filter { it.serverId in serversById }
        .groupBy { it.serverId }

    val summaries = activeByServer.mapNotNull { (serverId, active) ->
        val server = serversById[serverId] ?: return@mapNotNull null
        val state = server.state
        val stillActive = activeConversationIdsFor(state, nowMs)
        val conversations = active
            .filter { it.conversationId in stillActive }
            .groupBy { it.conversationId }
            .map { (conversationId, entries) ->
                NotificationConversationSummary(
                    conversationId = conversationId,
                    displayName = state.displayNameFor(conversationId),
                    newMessageCount = entries.sumOf { it.newMessageCount.coerceAtLeast(1) },
                    newestTimestamp = entries.maxOf { it.newestTimestamp },
                )
            }
        if (conversations.isEmpty()) return@mapNotNull null
        buildNotificationSummary(
            serverId = serverId,
            serverName = state.serverName,
            conversations = conversations,
            // App lock hides conversation names in the summary too; the pure
            // policy keeps the two suppression reasons in one place.
            hideDetails = com.syna.app.security.NotificationPrivacy.shouldHideSummaryDetails(
                hideDetails = state.settings.hideNotificationDetails,
                appLockArmed = state.settings.appLockEnabled,
            ),
        )
    }

    val currentServerIds = summaries.mapTo(linkedSetOf()) { it.serverId }
    val summaryIdsToCancel = (previousSummaryServerIds - currentServerIds)
        .sorted()
        .map(::notificationSummaryIdFor)
    return NotificationSummaryPlan(
        summaries = summaries,
        summaryIdsToCancel = summaryIdsToCancel,
    )
}

/**
 * Insertion-ordered bounded key set. Re-adding an existing key does not refresh
 * it, so the oldest remembered message is evicted first.
 */
class BoundedKeySet(private val capacity: Int = DEFAULT_NOTIFICATION_KEY_CAPACITY) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val order = ArrayDeque<String>()
    private val values = HashSet<String>()

    val size: Int get() = values.size

    fun add(key: String): Boolean {
        if (!values.add(key)) return false
        order.addLast(key)
        while (order.size > capacity) {
            values.remove(order.removeFirst())
        }
        return true
    }

    fun addAll(keys: Iterable<String>) {
        for (key in keys) add(key)
    }

    fun contains(key: String): Boolean = key in values

    /** Oldest to newest. */
    fun toList(): List<String> = order.toList()

    fun toSet(): Set<String> = values.toSet()
}
