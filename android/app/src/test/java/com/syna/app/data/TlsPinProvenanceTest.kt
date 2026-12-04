package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsPinProvenanceTest {
    private val pinA = "aa".repeat(32)
    private val pinB = "bb".repeat(32)
    private val serverId = "11".repeat(16)

    @Test
    fun olderStateDefaultsToNoPinSource() {
        val serverJson = """
            {
              "serverUrl":"https://relay.example.test",
              "serverIdHex":"$serverId",
              "tlsFingerprintHex":"$pinA",
              "messages":[]
            }
        """.trimIndent()
        val server = stateStorageCodec.decodeFromString(
            PersistedServerState.serializer(),
            serverJson,
        )
        assertEquals(TlsPinSource.NONE, server.tlsPinSource)

        val stateJson = """
            {
              "version":2,
              "activeServerId":"$serverId",
              "serverIdHex":"$serverId",
              "tlsFingerprintHex":"$pinA"
            }
        """.trimIndent()
        val state = stateStorageCodec.decodeFromString(PersistedState.serializer(), stateJson)
        assertEquals(TlsPinSource.NONE, state.tlsPinSource)
    }

    @Test
    fun connectAndRecordTransitionsKeepTheCorrectProvenance() {
        assertEquals(
            TlsPinSource.SCANNED,
            tlsPinSourceAfterConnect(
                scannedFingerprint = true,
                trustingFirstUse = true,
                previousSource = TlsPinSource.ROTATION,
            ),
        )
        assertEquals(
            TlsPinSource.FIRST_USE,
            tlsPinSourceAfterConnect(
                scannedFingerprint = false,
                trustingFirstUse = true,
                previousSource = TlsPinSource.SCANNED,
            ),
        )
        assertEquals(
            TlsPinSource.ROTATION,
            tlsPinSourceAfterConnect(
                scannedFingerprint = false,
                trustingFirstUse = false,
                previousSource = TlsPinSource.ROTATION,
            ),
        )
        assertEquals(
            TlsPinSource.ADDRESS_CHANGE,
            tlsPinSourceAfterRecording(
                previousFingerprint = "",
                newFingerprint = pinB,
                previousSource = TlsPinSource.NONE,
                recordedSource = TlsPinSource.ADDRESS_CHANGE,
            ),
        )
        assertEquals(
            TlsPinSource.SCANNED,
            tlsPinSourceAfterRecording(
                previousFingerprint = pinA,
                newFingerprint = pinA,
                previousSource = TlsPinSource.SCANNED,
                recordedSource = TlsPinSource.ADDRESS_CHANGE,
            ),
        )
        assertEquals(
            TlsPinSource.NONE,
            tlsPinSourceAfterRecording(
                previousFingerprint = pinA,
                newFingerprint = "",
                previousSource = TlsPinSource.SCANNED,
                recordedSource = TlsPinSource.ADDRESS_CHANGE,
            ),
        )
    }

    @Test
    fun addressChangeKeepsSourceForTheSameCertificateAndMarksARePin() {
        val base = PersistedState(
            activeServerId = serverId,
            serverIdHex = serverId,
            serverUrl = "https://old.example.test",
            tlsFingerprintHex = pinA,
            tlsPinSource = TlsPinSource.SCANNED,
            serverStates = mapOf(
                serverId to PersistedServerState(
                    serverIdHex = serverId,
                    serverUrl = "https://old.example.test",
                    tlsFingerprintHex = pinA,
                    tlsPinSource = TlsPinSource.SCANNED,
                ),
            ),
        )

        val sameCertificate = base.withServerAddressChange(
            newServerUrl = "https://new.example.test",
            newServerName = "Same server",
            newTlsFingerprintHex = pinA,
        )
        assertEquals(TlsPinSource.SCANNED, sameCertificate.tlsPinSource)
        assertEquals(TlsPinSource.SCANNED, sameCertificate.serverStates[serverId]?.tlsPinSource)

        val changedCertificate = base.withServerAddressChange(
            newServerUrl = "https://new.example.test",
            newServerName = "Same server",
            newTlsFingerprintHex = pinB,
        )
        assertEquals(TlsPinSource.ADDRESS_CHANGE, changedCertificate.tlsPinSource)
        assertEquals(
            TlsPinSource.ADDRESS_CHANGE,
            changedCertificate.serverStates[serverId]?.tlsPinSource,
        )

        val upgradedFromHttp = base.copy(
            serverUrl = "http://old.example.test",
            tlsFingerprintHex = "",
            tlsPinSource = TlsPinSource.NONE,
        ).withServerAddressChange(
            newServerUrl = "https://new.example.test",
            newServerName = "Same server",
            newTlsFingerprintHex = pinA,
        )
        assertEquals(TlsPinSource.ADDRESS_CHANGE, upgradedFromHttp.tlsPinSource)
    }

    @Test
    fun serverSnapshotRoundTripPreservesPinSource() {
        val state = PersistedState(
            activeServerId = serverId,
            serverIdHex = serverId,
            serverUrl = "https://relay.example.test",
            tlsFingerprintHex = pinA,
            tlsPinSource = TlsPinSource.FIRST_USE,
        )
        val snapshot = state.toServerState()
        assertEquals(TlsPinSource.FIRST_USE, snapshot.tlsPinSource)
        assertEquals(
            TlsPinSource.FIRST_USE,
            PersistedState().withServerState(snapshot).tlsPinSource,
        )

        val json = stateStorageCodec.encodeToString(PersistedServerState.serializer(), snapshot)
        assertTrue(json.contains("\"tlsPinSource\":\"FIRST_USE\""))
        val decoded = stateStorageCodec.decodeFromString(
            PersistedServerState.serializer(),
            json,
        )
        assertEquals(TlsPinSource.FIRST_USE, decoded.tlsPinSource)

        val flatJson = stateStorageCodec.encodeToString(PersistedState.serializer(), state)
        val decodedFlat = stateStorageCodec.decodeFromString(
            PersistedState.serializer(),
            flatJson,
        )
        assertEquals(TlsPinSource.FIRST_USE, decodedFlat.tlsPinSource)
    }
}
