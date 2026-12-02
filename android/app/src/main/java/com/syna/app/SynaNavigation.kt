package com.syna.app

import kotlinx.coroutines.flow.MutableStateFlow

/** Small process-local bridge for notification deep links. */
object SynaNavigation {
    const val EXTRA_PEER_ID = "com.syna.app.extra.PEER_ID"
    const val EXTRA_SERVER_ID = "com.syna.app.extra.SERVER_ID"
    val openPeer = MutableStateFlow<String?>(null)
    val openServer = MutableStateFlow<String?>(null)

    fun request(peerIdHex: String?, serverIdHex: String?) {
        if (!serverIdHex.isNullOrBlank()) openServer.value = serverIdHex
        if (!peerIdHex.isNullOrBlank()) openPeer.value = peerIdHex
    }

    fun consumePeer(): String? {
        val value = openPeer.value
        openPeer.value = null
        return value
    }

    fun consumeServer(): String? {
        val value = openServer.value
        openServer.value = null
        return value
    }
}
