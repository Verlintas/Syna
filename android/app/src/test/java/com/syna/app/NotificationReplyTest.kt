package com.syna.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationReplyTest {
    private val server = "ab".repeat(16)
    private val peer = "cd".repeat(16)
    private val group = "ef".repeat(16)

    private fun rejectedReason(
        serverId: String? = server,
        conversationId: String? = peer,
        text: String? = "hello",
        isGroup: Boolean = false,
    ): ReplyRejection? = (
        NotificationReplyPolicy.validate(serverId, conversationId, text, isGroup)
            as? ReplyValidation.Invalid
        )?.reason

    @Test
    fun blank_and_whitespace_text_are_rejected() {
        assertEquals(ReplyRejection.EMPTY_TEXT, rejectedReason(text = ""))
        assertEquals(ReplyRejection.EMPTY_TEXT, rejectedReason(text = "   \n\t "))
        assertEquals(ReplyRejection.EMPTY_TEXT, rejectedReason(text = null))
    }

    @Test
    fun blank_or_oversized_ids_are_rejected() {
        assertEquals(
            ReplyRejection.MISSING_SERVER_ID,
            rejectedReason(serverId = "  "),
        )
        assertEquals(
            ReplyRejection.SERVER_ID_TOO_LONG,
            rejectedReason(serverId = "s".repeat(MAX_REPLY_SERVER_ID_CHARS + 1)),
        )
        assertEquals(
            ReplyRejection.MISSING_CONVERSATION_ID,
            rejectedReason(conversationId = ""),
        )
        assertEquals(
            ReplyRejection.CONVERSATION_ID_TOO_LONG,
            rejectedReason(conversationId = "c".repeat(MAX_REPLY_CONVERSATION_ID_CHARS + 1)),
        )
    }

    @Test
    fun oversized_text_is_rejected_by_scalars_and_bytes() {
        // 8,001 ASCII scalars: over the scalar limit, under the byte limit.
        assertEquals(
            ReplyRejection.TEXT_TOO_LONG,
            rejectedReason(text = "a".repeat(MAX_REPLY_TEXT_SCALARS + 1)),
        )
        // 4,001 emoji: 4,001 scalars but 16,004 UTF-8 bytes.
        assertEquals(
            ReplyRejection.TEXT_TOO_LONG,
            rejectedReason(text = "😀".repeat(4_001)),
        )
        // 8,001 UTF-16 code units made of two-byte scalars exceeds both limits.
        assertEquals(
            ReplyRejection.TEXT_TOO_LONG,
            rejectedReason(text = "é".repeat(8_001)),
        )
    }

    @Test
    fun text_at_the_limits_is_accepted_and_trimmed() {
        val validation = NotificationReplyPolicy.validate(
            serverId = " $server ",
            conversationId = " $group ",
            text = "  ${"a".repeat(MAX_REPLY_TEXT_SCALARS)}  ",
            isGroup = true,
        )
        assertTrue(validation is ReplyValidation.Valid)
        val reply = (validation as ReplyValidation.Valid).reply
        assertEquals(server, reply.serverId)
        assertEquals(group, reply.conversationId)
        assertEquals(MAX_REPLY_TEXT_SCALARS, reply.text.length)
        assertEquals(MAX_REPLY_TEXT_SCALARS, reply.text.codePointCount(0, reply.text.length))
        assertEquals(MAX_REPLY_TEXT_SCALARS, reply.text.toByteArray(Charsets.UTF_8).size)

        val emojiAtByteLimit = NotificationReplyPolicy.validate(
            serverId = server,
            conversationId = peer,
            text = "😀".repeat(4_000),
            isGroup = false,
        )
        assertTrue(emojiAtByteLimit is ReplyValidation.Valid)
        val emojiReply = (emojiAtByteLimit as ReplyValidation.Valid).reply
        assertEquals(MAX_REPLY_TEXT_BYTES, emojiReply.text.toByteArray(Charsets.UTF_8).size)
    }

    @Test
    fun reply_is_rejected_when_the_active_server_changed() {
        assertTrue(
            NotificationReplyPolicy.isEligible(
                serverId = server,
                activeServerId = server,
                repositoryReady = true,
                conversationExists = true,
            ),
        )
        assertTrue(
            NotificationReplyPolicy.isEligible(
                serverId = "AB".repeat(16),
                activeServerId = server,
                repositoryReady = true,
                conversationExists = true,
            ),
        )
        assertFalse(
            NotificationReplyPolicy.isEligible(
                serverId = server,
                activeServerId = "ff".repeat(16),
                repositoryReady = true,
                conversationExists = true,
            ),
        )
        assertFalse(
            NotificationReplyPolicy.isEligible(
                serverId = server,
                activeServerId = server,
                repositoryReady = false,
                conversationExists = true,
            ),
        )
        assertFalse(
            NotificationReplyPolicy.isEligible(
                serverId = server,
                activeServerId = server,
                repositoryReady = true,
                conversationExists = false,
            ),
        )
    }

    @Test
    fun one_to_one_and_group_replies_route_differently() {
        assertEquals(
            ReplyDestination(ReplyTarget.PEER, peer),
            NotificationReplyPolicy.destinationFor(peer, isGroup = false),
        )
        assertEquals(
            ReplyDestination(ReplyTarget.GROUP, group),
            NotificationReplyPolicy.destinationFor(group, isGroup = true),
        )

        val groupValidation = NotificationReplyPolicy.validate(
            serverId = server,
            conversationId = group,
            text = "hello",
            isGroup = true,
        )
        val groupReply = (groupValidation as ReplyValidation.Valid).reply
        assertEquals(ReplyTarget.GROUP, groupReply.target)
        assertEquals(group, groupReply.conversationId)

        val peerValidation = NotificationReplyPolicy.validate(
            serverId = server,
            conversationId = peer,
            text = "hello",
            isGroup = false,
        )
        val peerReply = (peerValidation as ReplyValidation.Valid).reply
        assertEquals(ReplyTarget.PEER, peerReply.target)
        assertEquals(peer, peerReply.conversationId)
    }

    @Test
    fun failure_copy_never_contains_reply_text() {
        val secret = "the-secret-message-text"
        val publicCopy = NotificationReplyPolicy.failureCopy(hideDetails = false)
        assertEquals("Reply not sent", publicCopy.title)
        assertEquals("Open Syna to try again.", publicCopy.text)
        assertFalse(publicCopy.title.contains(secret))
        assertFalse(publicCopy.text.contains(secret))

        val privateCopy = NotificationReplyPolicy.failureCopy(hideDetails = true)
        assertEquals("Syna", privateCopy.title)
        assertTrue(privateCopy.text.contains("Reply not sent"))
        assertFalse(privateCopy.title.contains(secret))
        assertFalse(privateCopy.text.contains(secret))
    }

    @Test
    fun remote_input_contract_uses_the_reply_label() {
        assertEquals("Reply", NotificationReplyContract.REMOTE_INPUT_LABEL)
        assertTrue(NotificationReplyContract.REMOTE_INPUT_KEY.isNotBlank())
        assertEquals(
            "com.syna.app.action.SEND_REPLY",
            NotificationReplyContract.ACTION_SEND_REPLY,
        )
    }
}
