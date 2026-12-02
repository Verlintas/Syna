package com.syna.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SynaApiTest {
    @Test
    fun defaultsSchemeLessAddressesToHttps() {
        assertEquals("https://192.168.1.10:8443", normalizeServerUrl("192.168.1.10:8443"))
        assertEquals("https://relay.example.test:9443", normalizeServerUrl("relay.example.test:9443"))
        assertEquals("https://relay.example.test", normalizeServerUrl("relay.example.test"))
    }

    @Test
    fun preservesExplicitHttpForDevelopment() {
        assertEquals("http://10.0.2.2:8443", normalizeServerUrl("http://10.0.2.2:8443/"))
        assertEquals("http://relay.example.test:9443", normalizeServerUrl("http://relay.example.test:9443"))
    }

    @Test
    fun preservesHttpsAndHostname() {
        assertEquals("https://relay.example.test", normalizeServerUrl("https://relay.example.test/"))
    }

    @Test
    fun rejectsUnsupportedOrAmbiguousAddresses() {
        assertThrows(IllegalArgumentException::class.java) {
            normalizeServerUrl("ftp://relay.example.test")
        }
        assertThrows(IllegalArgumentException::class.java) {
            normalizeServerUrl("https://relay.example.test/syna")
        }
        assertThrows(IllegalArgumentException::class.java) {
            normalizeServerUrl("https://relay.example.test?x=1")
        }
        assertThrows(IllegalArgumentException::class.java) {
            normalizeServerUrl("")
        }
    }

    @Test
    fun serverNameIncludesNonDefaultPort() {
        assertEquals("relay.example.test:8443", serverDisplayName("https://relay.example.test:8443"))
        assertEquals("relay.example.test", serverDisplayName("https://relay.example.test"))
    }

    @Test
    fun parsesResumableRangeOffsets() {
        assertEquals(0L, parseContentRangeStart("bytes 0-99/100"))
        assertEquals(262_160L, parseContentRangeStart("bytes 262160-299999/300000"))
        assertEquals(null, parseContentRangeStart(null))
        assertEquals(null, parseContentRangeStart("bytes */100"))
        assertEquals(null, parseContentRangeStart("minnows"))
    }

    @Test
    fun groupEventHistoryRequiresEveryServerField() {
        val json = Json { ignoreUnknownKeys = true }
        val parsed = json.decodeFromString<GroupEventHistoryDto>(
            """
            {
              "events": [{
                "event_seq": 7,
                "event": "AAEC",
                "event_actor": "aabb",
                "event_actor_public": "AAEC",
                "created_at": 1234
              }],
              "latest_event_seq": 7
            }
            """.trimIndent(),
        )
        assertEquals(7L, parsed.latestEventSeq)
        assertEquals(7L, parsed.events.single().eventSeq)
        assertEquals("aabb", parsed.events.single().eventActor)

        assertThrows(Exception::class.java) {
            json.decodeFromString<GroupEventHistoryDto>(
                """{"events":[{"event_seq":1,"event":"AAEC"}],"latest_event_seq":1}""",
            )
        }
        assertThrows(Exception::class.java) {
            json.decodeFromString<GroupEventHistoryDto>("""{"events":[]}""")
        }
    }
}
