package com.syna.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

    @Test
    fun groupEventsWakeThePoller() {
        assertTrue(
            isEventStreamWake("""{"type":"group","group_id":"${"ab".repeat(16)}","seq":42}"""),
        )
        assertTrue(isEventStreamWake("""{"type":"envelope","seq":7}"""))
        assertTrue(isEventStreamWake("""{"type":"resync"}"""))
        assertTrue(isEventStreamWake("""{"type":"ready"}"""))
        assertFalse(isEventStreamWake("""{"type":"unauthenticated"}"""))
        assertFalse(isEventStreamWake("""{"type":"group"} trailing"""))
        assertFalse(isEventStreamWake("not json"))
    }

    @Test
    fun retryAfterIsParsedAndBounded() {
        assertEquals(1_000L, parseRetryAfterMs("1"))
        assertEquals(120_000L, parseRetryAfterMs(" 120 "))
        assertEquals(0L, parseRetryAfterMs("0"))
        assertEquals(3_600_000L, parseRetryAfterMs("99999"))
        assertEquals(null, parseRetryAfterMs(null))
        assertEquals(null, parseRetryAfterMs("soon"))
    }

    @Test
    fun transferConsentRejectionExplainsTheNextStep() {
        val failure = ApiException(
            status = 409,
            code = "transfer_consent_required",
            serverMessage = "the target member must accept group ownership before the transfer",
        )
        assertEquals(
            "Ask the target to open Group Info → Accept ownership transfer, then retry.",
            failure.displayMessage,
        )
    }

    @Test
    fun prekeyUpdateDtoCarriesTheSignedTranscriptFields() {
        val json = Json {
            encodeDefaults = true
            explicitNulls = false
        }
        val encoded = json.encodeToString(
            BundleUpdateDto.serializer(),
            BundleUpdateDto(
                bundle = "AAEC",
                nonce = "ab".repeat(32),
                signature = "cd".repeat(64),
                updateKind = "profile",
                clearOneTimePrekey = true,
            ),
        )
        val decoded = json.decodeFromString(BundleUpdateDto.serializer(), encoded)
        assertEquals("AAEC", decoded.bundle)
        assertEquals("ab".repeat(32), decoded.nonce)
        assertEquals("cd".repeat(64), decoded.signature)
        assertEquals("profile", decoded.updateKind)
        assertTrue(decoded.clearOneTimePrekey)
        assertTrue(encoded.contains("\"update_kind\":\"profile\""))
        assertTrue(encoded.contains("\"clear_one_time_prekey\":true"))
    }
}
