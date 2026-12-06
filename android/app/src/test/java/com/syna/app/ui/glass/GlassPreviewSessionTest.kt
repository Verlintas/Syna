package com.syna.app.ui.glass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassPreviewSessionTest {
    @Test
    fun sendingAppendsAnOutgoingMessageAndShowsTyping() {
        val conversation = MockConversations.first { it.id == "atlas" }
        val session = GlassPreviewSession()
        val before = session.messages(conversation).size

        session.send(conversation, "  Proofs look good.  ")

        val messages = session.messages(conversation)
        assertEquals(before + 1, messages.size)
        val sent = messages.last()
        assertEquals("Proofs look good.", sent.text)
        assertTrue(sent.fromMe)
        assertEquals("Now", sent.time)
        assertFalse(sent.read)
        assertTrue(session.isTyping(conversation))
    }

    @Test
    fun replyAddsAnIncomingMessageAndStopsTyping() {
        val conversation = MockConversations.first { it.id == "atlas" }
        val session = GlassPreviewSession()
        session.send(conversation, "On my way")
        val before = session.messages(conversation).size

        session.deliverReply(conversation)

        val messages = session.messages(conversation)
        assertEquals(before + 1, messages.size)
        val reply = messages.last()
        assertFalse(reply.fromMe)
        assertEquals(conversation.autoReply, reply.text)
        assertEquals(conversation.autoReplySender, reply.sender)
        assertFalse(session.isTyping(conversation))
    }

    @Test
    fun draftsAreKeptPerConversationAndCanBeCleared() {
        val mira = MockConversations.first { it.id == "mira" }
        val atlas = MockConversations.first { it.id == "atlas" }
        val session = GlassPreviewSession()

        session.setDraft(mira, "See you at seven")
        assertEquals("See you at seven", session.draft(mira))
        assertEquals("", session.draft(atlas))

        session.setDraft(atlas, "Proofs")
        session.setDraft(mira, "")
        assertEquals("", session.draft(mira))
        assertEquals("Proofs", session.draft(atlas))
    }

    @Test
    fun emptySendsAreIgnored() {
        val conversation = MockConversations.first { it.id == "mira" }
        val session = GlassPreviewSession()
        val before = session.messages(conversation).size

        session.send(conversation, "   ")

        assertEquals(before, session.messages(conversation).size)
    }
}
