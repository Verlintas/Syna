package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerScopedSendTest {
    private val serverA = "aa".repeat(16)
    private val serverB = "bb".repeat(16)
    private val samePeer = "11".repeat(16)

    @Test
    fun samePeerOnTwoServersIsRejectedAfterTheActiveServerChanges() {
        // A notification/share was rendered while server A was active. The
        // expected server is captured with the target; the repository mutex
        // later sees that server B became active, even though the peer id is
        // byte-for-byte identical.
        val captured = NotificationServerState(
            serverId = serverA,
            state = PersistedState(
                serverIdHex = serverA,
                messages = listOf(
                    ChatMessage(
                        id = "m1",
                        peerIdHex = samePeer,
                        outgoing = false,
                        text = "hello",
                        timestamp = 1,
                        status = MessageStatus.RECEIVED,
                    ),
                ),
            ),
        )
        assertEquals(serverA, captured.state.serverIdHex)
        assertEquals(
            "This conversation belongs to another server.",
            serverScopeRejection(
                expectedServerId = captured.serverId,
                activeServerId = serverB,
                message = "This conversation belongs to another server.",
            ),
        )
        assertNull(
            serverScopeRejection(
                expectedServerId = captured.serverId,
                activeServerId = serverA,
                message = "This conversation belongs to another server.",
            ),
        )
        assertNull(
            serverScopeRejection(
                expectedServerId = null,
                activeServerId = serverB,
                message = "This conversation belongs to another server.",
            ),
        )
    }
}
