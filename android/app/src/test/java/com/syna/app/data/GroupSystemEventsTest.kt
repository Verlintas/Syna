package com.syna.app.data

import com.syna.core.GroupEventInfo
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupSystemEventsTest {
    private val serverId = "11".repeat(16)
    private val alice = "aa".repeat(16)
    private val bob = "bb".repeat(16)
    private val carol = "cc".repeat(16)
    private val groupId = "dd".repeat(16)

    private fun event(
        seq: Long,
        action: String,
        actor: String = alice,
        target: String? = null,
        name: String? = null,
        role: String? = null,
        timestamp: Long = seq * 1_000,
        createdAt: Long = timestamp,
    ) = GroupSystemEvent(
        eventSeq = seq,
        action = action,
        actorIdHex = actor,
        targetIdHex = target,
        name = name,
        timestamp = timestamp,
        role = role,
        createdAt = createdAt,
    )

    private fun message(id: String, timestamp: Long, outgoing: Boolean = false) = ChatMessage(
        id = id,
        peerIdHex = groupId,
        outgoing = outgoing,
        text = "hello",
        timestamp = timestamp,
        status = if (outgoing) MessageStatus.SENT else MessageStatus.RECEIVED,
    )

    @Test
    fun labelsCoverEverySignedAction() {
        assertEquals(
            "Alice created the group ‘Core Team’",
            groupSystemEventLabel(
                event(1, GroupEventAction.CREATE, name = "Core Team"),
                actorName = "Alice",
            ),
        )
        assertEquals(
            "Alice added Bob",
            groupSystemEventLabel(
                event(2, GroupEventAction.ADD, target = bob),
                actorName = "Alice",
                targetName = "Bob",
            ),
        )
        assertEquals(
            "Alice removed Bob. $GROUP_REMOVAL_READ_WARNING",
            groupSystemEventLabel(
                event(3, GroupEventAction.REMOVE, target = bob),
                actorName = "Alice",
                targetName = "Bob",
            ),
        )
        assertEquals(
            "Bob left",
            groupSystemEventLabel(
                event(4, GroupEventAction.LEAVE, actor = bob, target = bob),
                actorName = "Bob",
                targetName = "Bob",
            ),
        )
        assertEquals(
            "Alice renamed the group to ‘Renamed’",
            groupSystemEventLabel(
                event(5, GroupEventAction.UPDATE_NAME, name = "Renamed"),
                actorName = "Alice",
            ),
        )
        assertEquals(
            "Alice changed the group photo",
            groupSystemEventLabel(
                event(6, GroupEventAction.UPDATE_AVATAR),
                actorName = "Alice",
            ),
        )
    }

    @Test
    fun removalCopyStatesTheReadLimitationWithoutErasingHistory() {
        val label = groupSystemEventLabel(
            event(15, GroupEventAction.REMOVE, target = bob),
            actorName = "Alice",
            targetName = "Bob",
        )
        assertTrue(label.contains(GROUP_REMOVAL_READ_WARNING))
        assertTrue(label.contains("can still read"))
        assertFalse(label.contains("deleted", ignoreCase = true))
        assertFalse(label.contains("erased", ignoreCase = true))
        assertFalse(label.contains("cannot read", ignoreCase = true))
    }

    @Test
    fun roleChangeLabelUsesBoundedRoleName() {
        assertEquals(
            "Alice changed Bob’s role to admin",
            groupSystemEventLabel(
                event(7, GroupEventAction.ROLE_CHANGE, target = bob, role = "ADMIN"),
                actorName = "Alice",
                targetName = "Bob",
            ),
        )
        assertEquals(
            "Alice changed Bob’s role to member",
            groupSystemEventLabel(
                event(8, GroupEventAction.ROLE_CHANGE, target = bob, role = "unexpected"),
                actorName = "Alice",
                targetName = "Bob",
            ),
        )
    }

    @Test
    fun namesFallBackToShortSynaIdsAndAreSanitized() {
        assertEquals(
            "Alice removed ${shortSynaId(bob)}. $GROUP_REMOVAL_READ_WARNING",
            groupSystemEventLabel(
                event(9, GroupEventAction.REMOVE, target = bob),
                actorName = "Alice",
                targetName = "",
            ),
        )
        val weird = "Core\nTeam \u202Eevil"
        val label = groupSystemEventLabel(
            event(10, GroupEventAction.UPDATE_NAME, name = weird),
            actorName = "Alice",
        )
        assertEquals("Alice renamed the group to ‘Core Team evil’", label)
        assertFalse(label.contains('\n'))
        assertFalse(label.contains('\u202E'))
    }

    @Test
    fun longNamesAreTruncatedWithEllipsis() {
        val label = groupSystemEventLabel(
            event(11, GroupEventAction.UPDATE_NAME, name = "x".repeat(120)),
            actorName = "Alice",
        )
        val renderedName = label.substringAfter("‘").substringBefore("’")
        assertEquals(MAX_GROUP_SYSTEM_EVENT_NAME_CHARS, renderedName.length)
        assertTrue(renderedName.endsWith("…"))
    }

    @Test
    fun actorAndTargetUseSelfContactNicknameAndShortId() {
        val state = PersistedState(
            serverIdHex = serverId,
            contacts = listOf(
                Contact(
                    synaIdHex = bob,
                    synaIdHuman = "syna:bbb",
                    displayName = "Bob",
                ),
            ),
            settings = Settings(
                contactNicknames = mapOf(contactNicknameKey(serverId, bob) to "Bobby"),
            ),
        )
        assertEquals(
            "Mei added Bobby",
            state.groupSystemEventText(
                event(12, GroupEventAction.ADD, actor = alice, target = bob),
                selfIdHex = alice,
                selfName = "Mei",
            ),
        )
        assertEquals(
            "Mei removed ${shortSynaId(carol)}. $GROUP_REMOVAL_READ_WARNING",
            state.groupSystemEventText(
                event(13, GroupEventAction.REMOVE, actor = alice, target = carol),
                selfIdHex = alice,
                selfName = "Mei",
            ),
        )
        assertEquals(
            "Mei left",
            state.groupSystemEventText(
                event(14, GroupEventAction.LEAVE, actor = alice, target = alice),
                selfIdHex = alice,
                selfName = "Mei",
            ),
        )
    }

    @Test
    fun mergeDedupesBySequenceAndKeepsNewestCopy() {
        val existing = listOf(
            event(1, GroupEventAction.CREATE, name = "Old"),
            event(2, GroupEventAction.ADD, target = bob),
        )
        val incoming = listOf(
            event(2, GroupEventAction.ADD, target = bob, role = "admin"),
            event(3, GroupEventAction.UPDATE_NAME, name = "New"),
        )
        val merged = mergeGroupSystemEvents(existing, incoming)
        assertEquals(listOf(1L, 2L, 3L), merged.map { it.eventSeq })
        assertEquals("admin", merged[1].role)
        assertEquals("New", merged[2].name)
    }

    @Test
    fun mergeBoundsRetainedEventsToNewestFiveHundred() {
        val existing = (1L..600L).map { event(it, GroupEventAction.ADD, target = bob) }
        val merged = mergeGroupSystemEvents(emptyList(), existing)
        assertEquals(MAX_GROUP_SYSTEM_EVENTS_PER_GROUP, merged.size)
        assertEquals(101L, merged.first().eventSeq)
        assertEquals(600L, merged.last().eventSeq)
        assertEquals(merged.map { it.eventSeq }.distinct().size, merged.size)
    }

    @Test
    fun timelineInterleavesByTimestampAndPutsEventsFirstOnTies() {
        val messages = listOf(
            message("m1", 10_000),
            message("m2", 20_000),
            message("m3", 30_000),
        )
        val events = listOf(
            event(1, GroupEventAction.ADD, target = bob, timestamp = 15_000),
            event(2, GroupEventAction.UPDATE_NAME, name = "G", timestamp = 20_000),
        )
        val timeline = groupTimeline(messages, events)
        assertEquals(5, timeline.size)
        assertTrue(timeline[0] is GroupTimelineItem.Message)
        assertTrue(timeline[1] is GroupTimelineItem.SystemEvent)
        assertTrue(timeline[2] is GroupTimelineItem.SystemEvent)
        assertEquals(20_000, timeline[2].timestamp)
        assertTrue(timeline[3] is GroupTimelineItem.Message)
        assertEquals(30_000, timeline[4].timestamp)
    }

    @Test
    fun timelineSkipsDuplicateAndZeroSequenceEvents() {
        val timeline = groupTimeline(
            messages = listOf(message("m1", 1_000)),
            events = listOf(
                event(1, GroupEventAction.CREATE, name = "G", timestamp = 500),
                event(1, GroupEventAction.CREATE, name = "G", timestamp = 500),
                event(0, GroupEventAction.CREATE, name = "G", timestamp = 700),
            ),
        )
        assertEquals(2, timeline.size)
        assertTrue(timeline[0] is GroupTimelineItem.SystemEvent)
        assertTrue(timeline[1] is GroupTimelineItem.Message)
    }

    @Test
    fun groupEventsForSortsBySequenceAndRetainsCursor() {
        val state = PersistedState(
            groupEventsByGroup = mapOf(
                groupId to listOf(
                    event(3, GroupEventAction.UPDATE_NAME, name = "Latest"),
                    event(1, GroupEventAction.CREATE, name = "Group"),
                    event(2, GroupEventAction.ADD, target = bob),
                ),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L), state.groupEventsFor(groupId).map { it.eventSeq })
        assertEquals(3L, state.groupEventCursorFor(groupId))
        assertEquals(0L, state.groupEventCursorFor("ee".repeat(16)))
    }

    @Test
    fun eventsArePersistedPerServer() {
        val otherGroup = "ee".repeat(16)
        val serverA = PersistedState(
            serverIdHex = serverId,
            activeServerId = serverId,
            groupEventsByGroup = mapOf(
                groupId to listOf(event(1, GroupEventAction.CREATE, name = "A")),
            ),
        )
        val serverB = PersistedState(
            serverIdHex = "22".repeat(16),
            activeServerId = "22".repeat(16),
            groupEventsByGroup = mapOf(
                otherGroup to listOf(event(1, GroupEventAction.CREATE, name = "B")),
            ),
        )
        val snapshots = serverA.copy(
            serverStates = mapOf("22".repeat(16) to serverB.toServerState()),
        )
        val encoded = Json.encodeToString(snapshots)
        val decoded = Json.decodeFromString<PersistedState>(encoded)
        assertEquals(
            "B",
            decoded.serverStates["22".repeat(16)]
                ?.groupEventsByGroup
                ?.get(otherGroup)
                ?.single()
                ?.name,
        )
        val switched = decoded.withServerState(decoded.serverStates.getValue("22".repeat(16)))
        assertEquals("B", switched.groupEventsByGroup[otherGroup]?.single()?.name)
        assertTrue(switched.groupEventsByGroup[groupId].isNullOrEmpty())
        assertEquals(
            "switching servers must not mutate the previous server's flat state",
            "A",
            decoded.groupEventsByGroup[groupId]?.single()?.name,
        )
    }

    @Test
    fun verifiedCoreInfoMapsToRetainedEventAndRejectsBadSequence() {
        val info = GroupEventInfo(
            eventSeq = 5uL,
            groupIdHex = groupId,
            action = GroupEventAction.ADD,
            actorIdHex = alice,
            targetIdHex = bob,
            role = "member",
            name = null,
            timestamp = 123uL,
            createdAt = 456uL,
            previousHashHex = "ff".repeat(32),
            avatarPresent = false,
            epoch = 2uL,
            revision = 3uL,
        )
        val mapped = groupSystemEventFromInfo(info)
        requireNotNull(mapped)
        assertEquals(5L, mapped.eventSeq)
        assertEquals(GroupEventAction.ADD, mapped.action)
        assertEquals(alice, mapped.actorIdHex)
        assertEquals(bob, mapped.targetIdHex)
        assertEquals("member", mapped.role)
        assertEquals(123L, mapped.timestamp)
        assertEquals(456L, mapped.createdAt)
        assertEquals("ff".repeat(32), mapped.previousHashHex)

        assertNull(groupSystemEventFromInfo(info.copy(eventSeq = 0uL)))
        val oversized = groupSystemEventFromInfo(
            info.copy(timestamp = ULong.MAX_VALUE, createdAt = ULong.MAX_VALUE),
        )
        requireNotNull(oversized)
        assertEquals(0L, oversized.timestamp)
        assertEquals(0L, oversized.createdAt)
    }

    @Test
    fun legacyStateDefaultsToNoGroupEvents() {
        val decoded = Json.decodeFromString<PersistedState>("""{"version":2}""")
        assertTrue(decoded.groupEventsByGroup.isEmpty())
        assertTrue(decoded.serverStates.isEmpty())
    }
}
