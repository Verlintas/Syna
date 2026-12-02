package com.syna.app.ui

import com.syna.app.data.ChatMessage
import com.syna.app.data.MessageAttachment
import com.syna.app.data.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InChatSearchTest {
    private fun message(
        id: String,
        at: Long,
        text: String = "",
        outgoing: Boolean = false,
        fileName: String? = null,
        expiresAt: Long = 0,
    ) = ChatMessage(
        id = id,
        peerIdHex = "peer",
        outgoing = outgoing,
        text = text,
        timestamp = at,
        status = if (outgoing) MessageStatus.SENT else MessageStatus.RECEIVED,
        kind = if (fileName == null) "text" else "file",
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
    fun queryNormalizationTrimsOnlyOuterWhitespace() {
        assertEquals("dinner", normalizeInChatQuery("  dinner \n"))
        assertEquals("", normalizeInChatQuery(" \t\n "))
        assertEquals(
            "two  words",
            normalizeInChatQuery("  two  words  "),
        )
        assertEquals(
            IN_CHAT_SEARCH_QUERY_MAX,
            normalizeInChatQuery("x".repeat(IN_CHAT_SEARCH_QUERY_MAX + 25)).length,
        )
    }

    @Test
    fun blankQueriesReturnNoHits() {
        val messages = listOf(message("m1", 1, text = "dinner"))
        assertTrue(inChatSearchHits(messages, "").isEmpty())
        assertTrue(inChatSearchHits(messages, "   ").isEmpty())
        assertTrue(inChatSearchHits(messages, " \n ").isEmpty())
    }

    @Test
    fun resultsAreNewestFirstAndCappedAtFifty() {
        val messages = (1..60).map { index ->
            message("m$index", index.toLong(), text = "needle $index")
        }

        val hits = inChatSearchHits(messages, "needle")

        assertEquals(IN_CHAT_SEARCH_LIMIT, hits.size)
        assertEquals("m60", hits.first().messageId)
        assertEquals("m11", hits.last().messageId)
        assertTrue(hits.zipWithNext().all { (newer, older) -> newer.timestamp > older.timestamp })
    }

    @Test
    fun customLimitIsAppliedAndClampedToThePanelCap() {
        val messages = (1..60).map { index ->
            message("m$index", index.toLong(), text = "needle $index")
        }

        assertEquals(
            listOf("m60", "m59"),
            inChatSearchHits(messages, "needle", limit = 2).map { it.messageId },
        )
        assertEquals(
            IN_CHAT_SEARCH_LIMIT,
            inChatSearchHits(messages, "needle", limit = 500).size,
        )
        assertTrue(inChatSearchHits(messages, "needle", limit = 0).isEmpty())
    }

    @Test
    fun attachmentFileNamesAndOutgoingMarkerAreSearched() {
        val messages = listOf(
            message("text", 10, text = "see the quarterly report"),
            message(
                "file",
                20,
                outgoing = true,
                fileName = "Quarterly Report.pdf",
            ),
        )

        val hits = inChatSearchHits(messages, "  quarterly report ")

        assertEquals(listOf("file", "text"), hits.map { it.messageId })
        assertTrue(hits.first().outgoing)
        assertTrue(hits.first().snippet.contains("Quarterly Report.pdf", ignoreCase = true))
    }

    @Test
    fun expiredMessagesAreNotShown() {
        val messages = listOf(
            message("expired", 10, text = "needle", expiresAt = 1),
            message("live", 20, text = "needle"),
        )

        assertEquals(
            listOf("live"),
            inChatSearchHits(messages, "needle").map { it.messageId },
        )
    }

    @Test
    fun statusTextDescribesEmptyAndResultStates() {
        assertEquals("Type to search this chat.", inChatSearchStatus("  ", 0))
        assertEquals("No results", inChatSearchStatus("missing", 0))
        assertEquals("1 result", inChatSearchStatus("needle", 1))
        assertEquals("12 results", inChatSearchStatus("needle", 12))
    }
}
