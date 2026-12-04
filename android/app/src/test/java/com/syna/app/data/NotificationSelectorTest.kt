package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationSelectorTest {
    private val alice = "aa".repeat(16)
    private val bob = "bb".repeat(16)
    private val carol = "cc".repeat(16)

    private fun message(
        id: String,
        peer: String,
        timestamp: Long,
        outgoing: Boolean = false,
    ) = ChatMessage(
        id = id,
        peerIdHex = peer,
        outgoing = outgoing,
        text = "hello",
        timestamp = timestamp,
        status = if (outgoing) MessageStatus.SENT else MessageStatus.RECEIVED,
    )

    private fun server(
        id: String,
        vararg messages: ChatMessage,
        muted: List<String> = emptyList(),
        serverName: String = "Server $id",
    ) = NotificationServerState(
        serverId = id,
        state = PersistedState(
            serverIdHex = id,
            serverName = serverName,
            messages = messages.toList(),
            mutedPeerIds = muted,
        ),
    )

    @Test
    fun notifies_each_message_in_a_burst() {
        val servers = listOf(
            server(
                "s1",
                message("m1", alice, 1_000),
                message("m2", alice, 1_001),
                message("m3", bob, 1_002),
            ),
            server(
                "s2",
                message("m4", carol, 1_003),
                message("m5", bob, 1_004),
            ),
        )

        val selection = selectNewIncoming(
            previousKeys = emptySet(),
            servers = servers,
            sinceMs = 0,
            isAppVisible = false,
        )

        assertEquals(
            listOf("s1:m1", "s1:m2", "s1:m3", "s2:m4", "s2:m5"),
            selection.notifications.map { it.key },
        )
        assertEquals(5, selection.observedKeys.size)
        assertEquals(alice, selection.notifications[0].conversationId)
        assertEquals("s2", selection.notifications[3].serverId)
    }

    @Test
    fun does_not_swallow_first_message_after_service_start() {
        val serviceStartedAt = 1_000_000L
        val since = serviceStartedAt - NOTIFICATION_STARTUP_GRACE_MS
        val servers = listOf(
            server(
                "s1",
                message("old", alice, since - 1),
                message("during-start", bob, serviceStartedAt + 250),
            ),
        )

        val selection = selectNewIncoming(
            previousKeys = emptySet(),
            servers = servers,
            sinceMs = since,
            isAppVisible = false,
        )

        assertEquals(listOf("s1:during-start"), selection.notifications.map { it.key })
        assertEquals(listOf("s1:during-start"), selection.observedKeys)

        val nextPoll = selectNewIncoming(
            previousKeys = selection.observedKeys.toSet(),
            servers = servers,
            sinceMs = since,
            isAppVisible = false,
        )
        assertTrue(nextPoll.notifications.isEmpty())
    }

    @Test
    fun honors_mute_and_visibility() {
        val servers = listOf(
            server(
                "s1",
                message("m1", alice, 1_000),
                message("m2", bob, 1_001),
                muted = listOf(alice),
            ),
        )

        val muted = selectNewIncoming(emptySet(), servers, sinceMs = 0, isAppVisible = false)
        assertEquals(listOf("s1:m2"), muted.notifications.map { it.key })
        assertEquals(listOf("s1:m1", "s1:m2"), muted.observedKeys)

        val visible = selectNewIncoming(emptySet(), servers, sinceMs = 0, isAppVisible = true)
        assertTrue(visible.notifications.isEmpty())
        assertEquals(listOf("s1:m1", "s1:m2"), visible.observedKeys)
    }

    @Test
    fun keys_are_scoped_per_server() {
        val servers = listOf(
            server("s1", message("same-id", alice, 1_000)),
            server("s2", message("same-id", alice, 1_000)),
        )

        val selection = selectNewIncoming(emptySet(), servers, sinceMs = 0, isAppVisible = false)
        assertEquals(setOf("s1:same-id", "s2:same-id"), selection.notifications.map { it.key }.toSet())
        assertEquals(2, selection.notifications.size)

        val onlySecondServerSeen = selectNewIncoming(
            previousKeys = setOf("s1:same-id"),
            servers = servers,
            sinceMs = 0,
            isAppVisible = false,
        )
        assertEquals(listOf("s2:same-id"), onlySecondServerSeen.notifications.map { it.key })
    }

    @Test
    fun bounded_key_set_evicts_oldest() {
        val keys = BoundedKeySet(capacity = 3)
        keys.addAll(listOf("s1:a", "s1:b", "s1:c"))

        assertEquals(3, keys.size)
        assertTrue(keys.contains("s1:a"))

        keys.add("s1:d")
        assertEquals(3, keys.size)
        assertFalse(keys.contains("s1:a"))
        assertEquals(listOf("s1:b", "s1:c", "s1:d"), keys.toList())

        // Re-adding an existing key must not make it "newest" again.
        keys.add("s1:b")
        keys.add("s1:e")
        assertEquals(listOf("s1:c", "s1:d", "s1:e"), keys.toList())
        assertFalse(keys.contains("s1:b"))
    }

    @Test
    fun notification_ids_are_stable_per_server_conversation() {
        val first = notificationIdFor("s1", alice)
        assertEquals(first, notificationIdFor("s1", alice))
        assertNotEquals(first, notificationIdFor("s1", bob))
        assertNotEquals(first, notificationIdFor("s2", alice))
        assertTrue(first >= MESSAGE_NOTIFICATION_ID_BASE)
        assertTrue(first < MESSAGE_SUMMARY_NOTIFICATION_ID_BASE)
        assertTrue(notificationSummaryIdFor("s1") >= MESSAGE_SUMMARY_NOTIFICATION_ID_BASE)
    }

    @Test
    fun outgoing_messages_are_never_notified() {
        val servers = listOf(
            server("s1", message("out", alice, 1_000, outgoing = true)),
        )
        val selection = selectNewIncoming(emptySet(), servers, sinceMs = 0, isAppVisible = false)
        assertTrue(selection.notifications.isEmpty())
        assertTrue(selection.observedKeys.isEmpty())
    }

    @Test
    fun same_conversation_on_two_servers_gets_distinct_ids_and_group_keys() {
        val servers = listOf(
            server("s1", message("same-id", alice, 1_000)),
            server("s2", message("same-id", alice, 1_000)),
        )

        val selection = selectNewIncoming(emptySet(), servers, sinceMs = 0, isAppVisible = false)
        val ids = selection.notifications.map { it.notificationId }
        assertEquals(2, ids.size)
        assertEquals(2, ids.toSet().size)

        val childIds = servers.map { notificationIdFor(it.serverId, alice) }
        assertEquals(2, childIds.toSet().size)
        assertNotEquals(notificationIdFor("s1", alice), notificationSummaryIdFor("s1"))

        val groupKeys = servers.map { notificationGroupKeyFor(it.serverId) }
        assertEquals(2, groupKeys.toSet().size)

        val plan = planNotificationSummaries(
            servers = servers,
            activeConversations = listOf(
                ActiveNotificationConversation("s1", alice, newMessageCount = 1, newestTimestamp = 1_000),
                ActiveNotificationConversation("s2", alice, newMessageCount = 1, newestTimestamp = 1_000),
            ),
            previousSummaryServerIds = setOf("s1", "s2"),
        )
        assertEquals(setOf("s1", "s2"), plan.summaries.map { it.serverId }.toSet())
        assertEquals(2, plan.summaries.map { it.groupKey }.toSet().size)
        assertNotEquals(plan.summaries[0].notificationId, plan.summaries[1].notificationId)
    }

    @Test
    fun group_key_is_stable_and_contains_no_display_names() {
        val key = notificationGroupKeyFor("s1")

        assertEquals(key, notificationGroupKeyFor("s1"))
        assertNotEquals(key, notificationGroupKeyFor("s2"))
        assertTrue(key.startsWith("syna-messages-"))
        assertFalse(key.contains("s1"))
        assertFalse(key.contains("Server"))
        assertFalse(key.contains(alice))
    }

    @Test
    fun private_summary_never_exposes_server_or_sender_names() {
        val summary = buildNotificationSummary(
            serverId = "s1",
            serverName = "Secret Server",
            conversations = listOf(
                NotificationConversationSummary(
                    conversationId = alice,
                    displayName = "Alice Secret",
                    newMessageCount = 2,
                    newestTimestamp = 1_000,
                ),
            ),
            hideDetails = true,
        )

        assertEquals("Syna", summary.title)
        assertEquals("Syna", summary.bigContentTitle)
        assertFalse(summary.text.contains("Secret Server"))
        assertFalse(summary.text.contains("Alice"))
        assertTrue(summary.text.contains("2 new messages"))
        assertTrue(summary.lines.isNotEmpty())
        assertTrue(summary.lines.none { "Secret Server" in it || "Alice" in it })
        assertEquals(1, summary.totalConversations)
        assertEquals(2, summary.totalMessages)
    }

    @Test
    fun visible_summary_includes_server_and_conversation_names() {
        val summary = buildNotificationSummary(
            serverId = "s1",
            serverName = "Work Server",
            conversations = listOf(
                NotificationConversationSummary(
                    conversationId = alice,
                    displayName = "Alice",
                    newMessageCount = 1,
                    newestTimestamp = 1_000,
                ),
            ),
            hideDetails = false,
        )

        assertEquals("Work Server", summary.title)
        assertTrue(summary.text.contains("Work Server"))
        assertTrue(summary.lines.single().contains("Alice"))
    }

    @Test
    fun summary_caps_lines_at_five_and_reports_total() {
        val conversations = (0 until 8).map { index ->
            NotificationConversationSummary(
                conversationId = "conversation-$index",
                displayName = "Person $index",
                newMessageCount = index + 1,
                newestTimestamp = 1_000L + index,
            )
        }

        val summary = buildNotificationSummary(
            serverId = "s1",
            serverName = "Work Server",
            conversations = conversations,
            hideDetails = false,
        )

        assertEquals(NOTIFICATION_SUMMARY_MAX_LINES, summary.lines.size)
        assertEquals(8, summary.totalConversations)
        assertEquals(36, summary.totalMessages)
        assertTrue(summary.lines.first().startsWith("Person 7"))
        assertTrue(summary.text.contains("8 conversations"))
        assertTrue(summary.text.contains("36 new messages"))
    }

    @Test
    fun summary_plan_cancels_servers_left_without_conversations() {
        val s1 = server("s1", message("m1", alice, 1_000), serverName = "Alpha")
        val s2 = server("s2", message("m2", bob, 1_000), serverName = "Beta")
        val active = listOf(
            ActiveNotificationConversation("s1", alice, newMessageCount = 2, newestTimestamp = 1_000),
        )

        val partial = planNotificationSummaries(
            servers = listOf(s1, s2),
            activeConversations = active,
            previousSummaryServerIds = setOf("s1", "s2"),
        )
        assertEquals(listOf("s1"), partial.summaries.map { it.serverId })
        assertEquals(listOf(notificationSummaryIdFor("s2")), partial.summaryIdsToCancel)

        val empty = planNotificationSummaries(
            servers = listOf(s1, s2),
            activeConversations = emptyList(),
            previousSummaryServerIds = setOf("s1", "s2"),
        )
        assertTrue(empty.summaries.isEmpty())
        assertEquals(
            setOf(notificationSummaryIdFor("s1"), notificationSummaryIdFor("s2")),
            empty.summaryIdsToCancel.toSet(),
        )
    }

    @Test
    fun high_water_suppresses_an_evicted_key_on_the_next_selection() {
        val firstServer = server(
            "s1",
            message("old", alice, 1_000),
        )
        val first = selectNewIncoming(emptySet(), listOf(firstServer), sinceMs = 0, isAppVisible = false)
        assertEquals(listOf("s1:old"), first.notifications.map { it.key })
        assertEquals(1_000L, first.highWaterMsByServer["s1"])

        // The bounded key guard forgets the old message, as it would after a
        // long multi-server burst. The persisted high-water must still stop a
        // replay while allowing the genuinely new message through.
        val evictedKeys = BoundedKeySet(capacity = 1)
        val other = selectNewIncoming(
            previousKeys = emptySet(),
            servers = listOf(server("s2", message("filler", bob, 2_000))),
            sinceMs = 0,
            isAppVisible = false,
        )
        evictedKeys.addAll(first.observedKeys + other.observedKeys)
        evictedKeys.add("s3:newer")
        assertFalse(evictedKeys.contains("s1:old"))

        val second = selectNewIncoming(
            previousKeys = evictedKeys.toSet(),
            servers = listOf(
                server(
                    "s1",
                    message("old", alice, 1_000),
                    message("new", alice, 1_001),
                ),
            ),
            sinceMs = 0,
            isAppVisible = false,
            highWaterMsByServer = first.highWaterMsByServer,
        )
        assertEquals(listOf("s1:new"), second.notifications.map { it.key })
        assertEquals(1_001L, second.highWaterMsByServer["s1"])
    }

    @Test
    fun read_messages_never_notify_even_without_a_dedupe_key_or_high_water() {
        val read = message("read", alice, 1_000).copy(read = true)
        val unread = message("unread", alice, 1_001)
        val selection = selectNewIncoming(
            previousKeys = emptySet(),
            servers = listOf(server("s1", read, unread)),
            sinceMs = 0,
            isAppVisible = false,
        )
        assertEquals(listOf("s1:unread"), selection.notifications.map { it.key })
        assertEquals(listOf("s1:unread"), selection.observedKeys)
        assertEquals(1_001L, selection.highWaterMsByServer["s1"])
    }

    @Test
    fun high_water_is_scoped_per_server_and_follows_the_same_timestamp() {
        val selection = selectNewIncoming(
            previousKeys = emptySet(),
            servers = listOf(
                server("s1", message("m1", alice, 1_000)),
                server("s2", message("m2", bob, 1_000)),
            ),
            sinceMs = 0,
            isAppVisible = false,
            highWaterMsByServer = mapOf("s1" to 1_000L),
        )
        assertEquals(listOf("s2:m2"), selection.notifications.map { it.key })
        assertEquals(mapOf("s1" to 1_000L, "s2" to 1_000L), selection.highWaterMsByServer)
    }

    @Test
    fun read_or_cleared_conversation_removes_its_summary() {
        val readServer = server(
            "s1",
            message("m1", alice, 1_000).copy(read = true),
        )

        val plan = planNotificationSummaries(
            servers = listOf(readServer),
            activeConversations = listOf(
                ActiveNotificationConversation(
                    "s1",
                    alice,
                    newMessageCount = 3,
                    newestTimestamp = 1_000,
                ),
            ),
            previousSummaryServerIds = setOf("s1"),
        )

        assertTrue(plan.summaries.isEmpty())
        assertEquals(listOf(notificationSummaryIdFor("s1")), plan.summaryIdsToCancel)

        val clearedServer = server("s1")
        val clearedPlan = planNotificationSummaries(
            servers = listOf(clearedServer),
            activeConversations = listOf(
                ActiveNotificationConversation(
                    "s1",
                    alice,
                    newMessageCount = 3,
                    newestTimestamp = 1_000,
                ),
            ),
            previousSummaryServerIds = setOf("s1"),
        )
        assertTrue(clearedPlan.summaries.isEmpty())
        assertEquals(listOf(notificationSummaryIdFor("s1")), clearedPlan.summaryIdsToCancel)
    }
}
