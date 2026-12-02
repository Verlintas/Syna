package com.syna.app.ui

import com.syna.app.data.ChatMessage
import com.syna.app.data.MessageAttachment
import com.syna.app.data.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupInChatSearchTest {
    private val names = mapOf(
        "self" to "Alice",
        "member-a" to "Ava",
        "member-b" to "Ben",
    )

    private val senderNameFor: (String) -> String = { id -> names[id] ?: id }

    private fun message(
        id: String,
        at: Long,
        text: String = "",
        outgoing: Boolean = false,
        senderId: String = "member-a",
        fileName: String? = null,
        expiresAt: Long = 0,
    ) = ChatMessage(
        id = id,
        peerIdHex = "group",
        outgoing = outgoing,
        text = text,
        timestamp = at,
        status = if (outgoing) MessageStatus.SENT else MessageStatus.RECEIVED,
        kind = if (fileName == null) "text" else "file",
        groupIdHex = "group",
        senderIdHex = senderId,
        attachment = fileName?.let {
            MessageAttachment(
                blobId = "blob-$id",
                key = "",
                noncePrefix = "",
                plaintextSize = 1,
                ciphertextSize = 1,
                sha256 = "sha256-$id",
                mime = "application/pdf",
                fileName = it,
            )
        },
        expiresAt = expiresAt,
    )

    @Test
    fun blankQueriesReturnNoResults() {
        val messages = listOf(message("m1", 1, text = "agenda"))

        assertTrue(groupSearchResults(messages, "", senderNameFor).isEmpty())
        assertTrue(groupSearchResults(messages, "   ", senderNameFor).isEmpty())
        assertTrue(groupSearchResults(messages, " \t\n ", senderNameFor).isEmpty())
    }

    @Test
    fun queryIsTrimmedBeforeMatching() {
        val messages = listOf(message("m1", 1, text = "Quarterly agenda"))

        val results = groupSearchResults(messages, "  quarterly agenda \n", senderNameFor)

        assertEquals(listOf("m1"), results.map { it.messageId })
    }

    @Test
    fun resultsAreNewestFirstAndCappedAtFifty() {
        val messages = (1..60).map { index ->
            message("m$index", index.toLong(), text = "agenda item $index")
        }

        val results = groupSearchResults(messages, "agenda", senderNameFor)

        assertEquals(IN_CHAT_SEARCH_LIMIT, results.size)
        assertEquals("m60", results.first().messageId)
        assertEquals("m11", results.last().messageId)
        assertTrue(
            results.zipWithNext().all { (newer, older) ->
                newer.timestamp > older.timestamp
            },
        )
    }

    @Test
    fun customLimitIsAppliedAndClampedToTheGroupCap() {
        val messages = (1..60).map { index ->
            message("m$index", index.toLong(), text = "agenda item $index")
        }

        assertEquals(
            listOf("m60", "m59"),
            groupSearchResults(messages, "agenda", senderNameFor, limit = 2)
                .map { it.messageId },
        )
        assertEquals(
            IN_CHAT_SEARCH_LIMIT,
            groupSearchResults(messages, "agenda", senderNameFor, limit = 500).size,
        )
        assertTrue(
            groupSearchResults(messages, "agenda", senderNameFor, limit = 0).isEmpty(),
        )
    }

    @Test
    fun resultsCarrySenderNameSnippetAndAttachmentFileName() {
        val messages = listOf(
            message("text", 10, text = "see the quarterly report", senderId = "member-b"),
            message(
                "file",
                20,
                outgoing = true,
                senderId = "self",
                fileName = "Quarterly Report.pdf",
            ),
        )

        val results = groupSearchResults(messages, "  quarterly report ", senderNameFor)

        assertEquals(listOf("file", "text"), results.map { it.messageId })
        assertEquals(listOf("Alice", "Ben"), results.map { it.senderName })
        assertTrue(results.first().outgoing)
        assertTrue(results.first().snippet.contains("Quarterly Report.pdf", ignoreCase = true))
    }

    @Test
    fun expiredMessagesAreExcluded() {
        val messages = listOf(
            message("expired", 10, text = "agenda", expiresAt = 1),
            message("live", 20, text = "agenda"),
        )

        assertEquals(
            listOf("live"),
            groupSearchResults(messages, "agenda", senderNameFor).map { it.messageId },
        )
    }

    @Test
    fun senderDisplayNamePrefersProfileThenContactThenShortId() {
        assertEquals(
            "Alice",
            groupSenderDisplayName("self", "self", "Alice", contactNameFor = { null }),
        )
        assertEquals(
            "You",
            groupSenderDisplayName("self", "self", "  ", contactNameFor = { null }),
        )
        assertEquals(
            "Ava",
            groupSenderDisplayName("member-a", "self", "Alice", contactNameFor = names::get),
        )
        assertEquals(
            "member-zzzzz…",
            groupSenderDisplayName(
                "member-zzzzzzzzzzzz",
                "self",
                "Alice",
                contactNameFor = { null },
            ),
        )
    }

    @Test
    fun statusTextDescribesEmptyAndResultStates() {
        assertEquals("Type to search this group.", groupSearchStatus("  ", 0))
        assertEquals("No results in this group", groupSearchStatus("missing", 0))
        assertEquals("1 result", groupSearchStatus("agenda", 1))
        assertEquals("12 results", groupSearchStatus("agenda", 12))
    }
}
