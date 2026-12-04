package com.syna.app.data

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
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
    fun serverInfoChallengeIsOptionalAndValidated() {
        val challenge = "ab".repeat(32)
        assertEquals("/v1/server", serverInfoPath(null))
        assertEquals("/v1/server?challenge=$challenge", serverInfoPath(challenge))
        assertEquals(
            "/v1/server?challenge=${challenge.uppercase()}",
            serverInfoPath(challenge.uppercase()),
        )
        listOf("", "ab".repeat(31), "ab".repeat(33), "zz".repeat(32), " $challenge").forEach {
            assertThrows(IllegalArgumentException::class.java) {
                serverInfoPath(it)
            }
        }
    }

    @Test
    fun challengeEchoIsOptionalButMustMatch() {
        val challenge = "ab".repeat(32)
        assertTrue(serverHelloChallengeEchoMatches(challenge, null))
        assertTrue(serverHelloChallengeEchoMatches(challenge, challenge.uppercase()))
        assertFalse(serverHelloChallengeEchoMatches(challenge, "cd".repeat(32)))
        assertFalse(serverHelloChallengeEchoMatches(challenge, ""))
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

    @Test
    fun relayRedirectsAreRejectedInsteadOfFollowed() {
        listOf(301, 302, 307).forEach { status ->
            val server = RawHttpServer(
                status = status,
                location = "https://elsewhere.example.test/v1/server",
            )
            try {
                val failure = assertThrows(ApiException::class.java) {
                    runBlocking {
                        SynaApi("http://127.0.0.1:${server.port}").serverInfo()
                    }
                }
                assertEquals(status, failure.status)
                assertEquals("redirect_refused", failure.code)
            } finally {
                server.close()
            }
        }
    }

    @Test
    fun serverInfoSendsChallengeOnlyWhenProvided() {
        val requestLines = CopyOnWriteArrayList<String>()
        val server = RawHttpServer(
            status = 200,
            body = """
                {"server_pub":"00","server_id":"11","fingerprint":"f","nonce":"22","claimed":false}
            """.trimIndent(),
            onRequestLine = { requestLines += it },
        )
        try {
            val api = SynaApi("http://127.0.0.1:${server.port}")
            val challenge = "ab".repeat(32)
            runBlocking {
                api.serverInfo()
                api.serverInfo(challenge)
            }
            assertEquals(2, requestLines.size)
            assertEquals("GET /v1/server HTTP/1.1", requestLines[0])
            assertEquals("GET /v1/server?challenge=$challenge HTTP/1.1", requestLines[1])
        } finally {
            server.close()
        }
    }

    @Test
    fun crossHostRedirectCannotContactTheSecondServer() {
        val secondServerHits = AtomicInteger(0)
        val secondServer = RawHttpServer(status = 200, onRequest = {
            secondServerHits.incrementAndGet()
        })
        val redirectingServer = RawHttpServer(
            status = 302,
            location = "http://127.0.0.1:${secondServer.port}/v1/server",
        )
        try {
            val failure = assertThrows(ApiException::class.java) {
                runBlocking {
                    SynaApi("http://127.0.0.1:${redirectingServer.port}").serverInfo()
                }
            }
            assertEquals(302, failure.status)
            assertEquals("redirect_refused", failure.code)
            assertEquals(0, secondServerHits.get())
        } finally {
            redirectingServer.close()
            secondServer.close()
        }
    }

    /**
     * Minimal HTTP/1.1 server for redirect tests.
     *
     * Android's unit-test bootclasspath does not expose `com.sun.net.httpserver`
     * and this module does not depend on MockWebServer, so the test speaks just
     * enough HTTP to exercise OkHttp's redirect policy.
     */
    private class RawHttpServer(
        private val status: Int,
        private val location: String? = null,
        private val onRequest: () -> Unit = {},
        private val body: String = "{}",
        private val onRequestLine: (String) -> Unit = {},
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val worker = Thread {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                client.use {
                    val reader = it.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val requestLine = reader.readLine().orEmpty()
                    onRequestLine(requestLine)
                    onRequest()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val reason = when (status) {
                        200 -> "OK"
                        301 -> "Moved Permanently"
                        302 -> "Found"
                        307 -> "Temporary Redirect"
                        else -> "Response"
                    }
                    val response = buildString {
                        append("HTTP/1.1 $status $reason\r\n")
                        if (location != null) append("Location: $location\r\n")
                        append("Content-Type: application/json\r\n")
                        append("Content-Length: ${body.toByteArray(Charsets.US_ASCII).size}\r\n")
                        append("Connection: close\r\n")
                        append("\r\n")
                        append(body)
                    }
                    it.getOutputStream().apply {
                        write(response.toByteArray(Charsets.US_ASCII))
                        flush()
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        val port: Int get() = socket.localPort

        override fun close() {
            runCatching { socket.close() }
            worker.join(1_000)
        }
    }
}
