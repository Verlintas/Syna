package com.syna.app

import com.syna.app.data.Contact
import com.syna.app.data.GroupMemberRecord
import com.syna.app.data.PersistedState
import com.syna.app.data.StoredGroup
import com.syna.app.data.notificationIdFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationActionTest {
    private val server = "ab".repeat(16)
    private val peer = "cd".repeat(16)
    private val group = "ef".repeat(16)

    private fun rejection(
        action: String? = NotificationActionContract.ACTION_MARK_READ,
        serverId: String? = server,
        conversationId: String? = peer,
    ): NotificationActionRejection? = (
        NotificationActionPolicy.validate(action, serverId, conversationId)
            as? NotificationActionValidation.Invalid
        )?.reason

    private fun contact(id: String) = Contact(
        synaIdHex = id,
        synaIdHuman = "human-$id",
        displayName = "Contact $id",
    )

    private fun group(id: String) = StoredGroup(
        groupIdHex = id,
        name = "Group $id",
        epoch = 1,
        revision = 1,
        membershipHashHex = "00",
        ownerIdHex = peer,
        members = listOf(GroupMemberRecord(synaIdHex = peer, role = "owner")),
        state = "active",
    )

    private fun stateWithConversations(): PersistedState = PersistedState(
        serverIdHex = server,
        contacts = listOf(contact(peer)),
        groups = listOf(group(group)),
    )

    @Test
    fun missing_or_blank_ids_are_rejected() {
        assertEquals(
            NotificationActionRejection.MISSING_SERVER_ID,
            rejection(serverId = null),
        )
        assertEquals(
            NotificationActionRejection.MISSING_SERVER_ID,
            rejection(serverId = " \t\n "),
        )
        assertEquals(
            NotificationActionRejection.MISSING_CONVERSATION_ID,
            rejection(conversationId = null),
        )
        assertEquals(
            NotificationActionRejection.MISSING_CONVERSATION_ID,
            rejection(conversationId = ""),
        )
    }

    @Test
    fun oversized_ids_are_rejected_by_utf16_code_units() {
        assertEquals(
            NotificationActionRejection.SERVER_ID_TOO_LONG,
            rejection(serverId = "s".repeat(MAX_NOTIFICATION_ACTION_ID_CHARS + 1)),
        )
        assertEquals(
            NotificationActionRejection.CONVERSATION_ID_TOO_LONG,
            rejection(
                conversationId = "c".repeat(MAX_NOTIFICATION_ACTION_ID_CHARS + 1),
            ),
        )
        // 129 surrogate pairs are 258 UTF-16 code units, not 129 characters.
        assertEquals(
            NotificationActionRejection.CONVERSATION_ID_TOO_LONG,
            rejection(conversationId = "😀".repeat(129)),
        )
    }

    @Test
    fun ids_at_the_limit_are_accepted_and_trimmed() {
        val maxId = "😀".repeat(MAX_NOTIFICATION_ACTION_ID_CHARS / 2)
        assertEquals(MAX_NOTIFICATION_ACTION_ID_CHARS, maxId.length)

        val validation = NotificationActionPolicy.validate(
            action = NotificationActionContract.ACTION_ARCHIVE,
            serverId = " $server ",
            conversationId = " $maxId ",
        )
        assertTrue(validation is NotificationActionValidation.Valid)
        val valid = validation as NotificationActionValidation.Valid
        assertEquals(NotificationAction.ARCHIVE, valid.action)
        assertEquals(server, valid.serverId)
        assertEquals(maxId, valid.conversationId)
    }

    @Test
    fun unknown_or_non_action_intents_are_rejected() {
        assertEquals(
            NotificationActionRejection.UNKNOWN_ACTION,
            rejection(action = null),
        )
        assertEquals(
            NotificationActionRejection.UNKNOWN_ACTION,
            rejection(action = ""),
        )
        assertEquals(
            NotificationActionRejection.UNKNOWN_ACTION,
            rejection(action = NotificationReplyContract.ACTION_SEND_REPLY),
        )
        assertEquals(
            NotificationActionRejection.UNKNOWN_ACTION,
            rejection(action = "com.syna.app.action.DISMISS_NOTIFICATION"),
        )
    }

    @Test
    fun action_contract_is_stable_and_distinct() {
        assertEquals(
            "com.syna.app.action.MARK_READ",
            NotificationAction.MARK_READ.intentAction,
        )
        assertEquals(
            "com.syna.app.action.ARCHIVE",
            NotificationAction.ARCHIVE.intentAction,
        )
        assertEquals("Mark read", NotificationAction.MARK_READ.label)
        assertEquals("Archive", NotificationAction.ARCHIVE.label)
        assertEquals(
            NotificationAction.MARK_READ,
            NotificationAction.fromIntentAction(NotificationActionContract.ACTION_MARK_READ),
        )
        assertEquals(
            NotificationAction.ARCHIVE,
            NotificationAction.fromIntentAction(NotificationActionContract.ACTION_ARCHIVE),
        )
        assertNull(NotificationAction.fromIntentAction(null))
        assertNull(NotificationAction.fromIntentAction("com.syna.app.action.OTHER"))

        assertTrue(NotificationActionContract.EXTRA_SERVER_ID.isNotBlank())
        assertTrue(NotificationActionContract.EXTRA_CONVERSATION_ID.isNotBlank())
        assertNotEquals(
            NotificationActionContract.EXTRA_SERVER_ID,
            NotificationActionContract.EXTRA_CONVERSATION_ID,
        )
    }

    @Test
    fun request_codes_are_stable_and_distinct_per_action() {
        val notificationId = notificationIdFor(server, peer)
        val markRead = NotificationActionPolicy.requestCodeFor(
            notificationId,
            NotificationAction.MARK_READ,
        )
        assertEquals(
            markRead,
            NotificationActionPolicy.requestCodeFor(notificationId, NotificationAction.MARK_READ),
        )
        assertNotEquals(
            markRead,
            NotificationActionPolicy.requestCodeFor(notificationId, NotificationAction.ARCHIVE),
        )
        assertNotEquals(
            NotificationActionPolicy.requestCodeFor(
                notificationIdFor(server, group),
                NotificationAction.MARK_READ,
            ),
            markRead,
        )
    }

    @Test
    fun server_must_still_be_active_at_delivery() {
        assertTrue(
            NotificationActionPolicy.isEligible(
                serverId = server,
                activeServerId = server,
                repositoryReady = true,
                conversationKind = NotificationConversationKind.DIRECT,
            ),
        )
        assertTrue(
            NotificationActionPolicy.isEligible(
                serverId = "AB".repeat(16),
                activeServerId = server,
                repositoryReady = true,
                conversationKind = NotificationConversationKind.GROUP,
            ),
        )
        assertFalse(
            NotificationActionPolicy.isEligible(
                serverId = server,
                activeServerId = "ff".repeat(16),
                repositoryReady = true,
                conversationKind = NotificationConversationKind.DIRECT,
            ),
        )
        assertFalse(
            NotificationActionPolicy.isEligible(
                serverId = server,
                activeServerId = " ",
                repositoryReady = true,
                conversationKind = NotificationConversationKind.DIRECT,
            ),
        )
        assertFalse(
            NotificationActionPolicy.isEligible(
                serverId = server,
                activeServerId = server,
                repositoryReady = false,
                conversationKind = NotificationConversationKind.DIRECT,
            ),
        )
        assertFalse(
            NotificationActionPolicy.isEligible(
                serverId = server,
                activeServerId = server,
                repositoryReady = true,
                conversationKind = null,
            ),
        )
    }

    @Test
    fun only_one_to_one_and_group_conversations_are_accepted() {
        val state = stateWithConversations()

        assertEquals(
            NotificationConversationKind.DIRECT,
            NotificationActionPolicy.conversationKindFor(state, peer),
        )
        assertEquals(
            NotificationConversationKind.GROUP,
            NotificationActionPolicy.conversationKindFor(state, group),
        )
        assertNull(NotificationActionPolicy.conversationKindFor(state, "12".repeat(16)))
        assertNull(NotificationActionPolicy.conversationKindFor(state, "   "))

        assertTrue(
            NotificationActionPolicy.isEligible(
                serverId = server,
                activeServerId = server,
                repositoryReady = true,
                conversationKind = NotificationActionPolicy.conversationKindFor(state, peer),
            ),
        )
        assertTrue(
            NotificationActionPolicy.isEligible(
                serverId = server,
                activeServerId = server,
                repositoryReady = true,
                conversationKind = NotificationActionPolicy.conversationKindFor(state, group),
            ),
        )
        assertFalse(
            NotificationActionPolicy.isEligible(
                serverId = server,
                activeServerId = server,
                repositoryReady = true,
                conversationKind = NotificationActionPolicy.conversationKindFor(
                    state,
                    "12".repeat(16),
                ),
            ),
        )
    }
}
