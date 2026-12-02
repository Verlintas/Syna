package com.syna.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StateMigrationsTest {
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun versionOneStateGetsActiveServerMirror() {
        val migrated = migratePersistedStateJson(
            """{"version":1,"serverIdHex":"abcd","serverUrl":"https://relay.test","unknown":"keep"}""",
            codec,
        )
        val state = codec.decodeFromString(PersistedState.serializer(), migrated)
        assertEquals(CURRENT_PERSISTED_STATE_VERSION, state.version)
        assertEquals("abcd", state.activeServerId)
        assertEquals("https://relay.test", state.serverUrl)
        assertTrue(state.serverStates.isEmpty())
        assertTrue(migrated.contains("\"unknown\""))
    }

    @Test
    fun missingVersionIsTreatedAsVersionOne() {
        val migrated = migratePersistedStateJson("""{"serverIdHex":"ef01"}""", codec)
        val root = codec.parseToJsonElement(migrated).jsonObject
        assertEquals(2, root["version"]?.jsonPrimitive?.content?.toInt())
        assertEquals("ef01", root["activeServerId"]?.jsonPrimitive?.content)
    }

    @Test
    fun currentStateRoundTrips() {
        val state = PersistedState(
            version = CURRENT_PERSISTED_STATE_VERSION,
            activeServerId = "aa",
            serverIdHex = "aa",
        )
        val encoded = codec.encodeToString(PersistedState.serializer(), state)
        val migrated = migratePersistedStateJson(encoded, codec)
        val decoded = codec.decodeFromString(PersistedState.serializer(), migrated)
        assertEquals(state.activeServerId, decoded.activeServerId)
        assertEquals(state.version, decoded.version)
    }

    @Test
    fun newerStateIsRejected() {
        assertThrows(StateMigrationException::class.java) {
            migratePersistedStateJson("""{"version":99}""", codec)
        }
    }

    @Test
    fun invalidVersionTypeIsRejected() {
        assertThrows(StateMigrationException::class.java) {
            migratePersistedStateJson("""{"version":{"nested":1}}""", codec)
        }
        assertThrows(StateMigrationException::class.java) {
            migratePersistedStateJson("""{"version":"abc"}""", codec)
        }
    }
}
