package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private fun message(
        id: String,
        peer: String,
        text: String,
        at: Long,
        fileName: String? = null,
        outgoing: Boolean = false,
    ) = ChatMessage(
        id = id,
        peerIdHex = peer,
        outgoing = outgoing,
        text = text,
        timestamp = at,
        status = MessageStatus.RECEIVED,
        kind = if (fileName == null) "text" else "file",
        attachment = fileName?.let {
            MessageAttachment(
                blobId = "ab".repeat(16),
                key = "",
                noncePrefix = "",
                plaintextSize = 1,
                ciphertextSize = 1,
                sha256 = "cd".repeat(32),
                mime = "application/pdf",
                fileName = it,
            )
        },
    )

    @Test
    fun matchesTextAndAttachmentNamesNewestFirst() {
        val hits = searchMessages(
            listOf(
                message("1", "alice", "dinner at eight", 10),
                message("2", "bob", "", 20, fileName = "Dinner menu.pdf"),
                message("3", "alice", "nothing here", 30),
            ),
            "dinner",
        )
        assertEquals(listOf("2", "1"), hits.map { it.messageId })
        assertEquals("bob", hits[0].peerIdHex)
        assertTrue(hits[0].snippet.contains("Dinner menu.pdf"))
    }

    @Test
    fun emptyQueryReturnsNothingAndLimitIsApplied() {
        val messages = (1..5).map { message("$it", "alice", "match $it", it.toLong()) }
        assertTrue(searchMessages(messages, "  ").isEmpty())
        assertEquals(2, searchMessages(messages, "match", limit = 2).size)
        assertEquals(
            listOf("5", "4"),
            searchMessages(messages, "match", limit = 2).map { it.messageId },
        )
    }

    @Test
    fun expiredMessagesAreNotSearchable() {
        val expired = message("expired", "alice", "dinner secret", 10)
            .copy(expiresAt = 20)
        val live = message("live", "alice", "dinner plan", 30)
        assertEquals(
            listOf("live"),
            searchMessages(listOf(expired, live), "dinner").map { it.messageId },
        )
    }

    @Test
    fun snippetKeepsContextAroundMatch() {
        val long = "a".repeat(80) + "needle" + "b".repeat(80)
        val snippet = snippetAround(long, "needle")
        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))
        assertTrue(snippet.contains("needle"))
        assertTrue(snippet.length < long.length)
    }
}
