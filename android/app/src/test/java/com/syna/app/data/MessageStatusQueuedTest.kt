package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageStatusQueuedTest {
    @Test
    fun queueableFailuresAreQueuedAndPermanentFailuresAreFailed() {
        assertEquals(MessageStatus.QUEUED, messageStatusAfterSendFailure(queued = true))
        assertEquals(MessageStatus.FAILED, messageStatusAfterSendFailure(queued = false))
    }

    @Test
    fun queuedStatusRoundTripsThroughMessageJson() {
        val message = ChatMessage(
            id = "message-1",
            peerIdHex = "peer",
            outgoing = true,
            text = "queued",
            timestamp = 1,
            status = MessageStatus.QUEUED,
        )
        val json = stateStorageCodec.encodeToString(ChatMessage.serializer(), message)
        assertTrue(json.contains("\"status\":\"QUEUED\""))
        val decoded = stateStorageCodec.decodeFromString(ChatMessage.serializer(), json)
        assertEquals(MessageStatus.QUEUED, decoded.status)
    }

    @Test
    fun oldMessagesKeepTheirPersistedStatus() {
        val json = """
            {
              "id":"message-1","peerIdHex":"peer","outgoing":true,"text":"old",
              "timestamp":1,"status":"SENDING"
            }
        """.trimIndent()
        val decoded = stateStorageCodec.decodeFromString(ChatMessage.serializer(), json)
        assertEquals(MessageStatus.SENDING, decoded.status)
    }
}
