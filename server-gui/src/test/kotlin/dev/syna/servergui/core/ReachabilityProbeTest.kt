package dev.syna.servergui.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ReachabilityProbeTest {
    private val fingerprint = "ab".repeat(32)
    private val body = """
        {
          "server_id": "11111111111111111111111111111111",
          "server_pub": "2222222222222222222222222222222222222222222222222222222222222222",
          "fingerprint": "abcde",
          "claimed": true,
          "tls_fingerprint": "$fingerprint",
          "hello_sig": "33"
        }
    """.trimIndent()

    @Test
    fun acceptsMatchingHttpsIdentity() {
        val result = evaluateServerInfo(
            body = body,
            actualTlsFingerprint = fingerprint,
            expectedServerId = "11111111111111111111111111111111",
            expectedTlsFingerprint = fingerprint,
            requiresTls = true,
        )
        assertTrue(result.reachable, result.message)
        assertTrue(result.message.contains("claimed"))
    }

    @Test
    fun rejectsWrongServerIdentity() {
        val result = evaluateServerInfo(
            body = body,
            actualTlsFingerprint = fingerprint,
            expectedServerId = "44444444444444444444444444444444",
            expectedTlsFingerprint = fingerprint,
            requiresTls = true,
        )
        assertFalse(result.reachable)
        assertTrue(result.message.contains("different Syna server"))
    }

    @Test
    fun rejectsTlsTerminatingProxy() {
        val result = evaluateServerInfo(
            body = body.replace("\"tls_fingerprint\": \"$fingerprint\",", ""),
            actualTlsFingerprint = "cd".repeat(32),
            expectedServerId = null,
            expectedTlsFingerprint = null,
            requiresTls = true,
        )
        assertFalse(result.reachable)
        assertTrue(result.message.contains("advertise a TLS fingerprint") ||
            result.message.contains("certificate mismatch"))
    }

    @Test
    fun probesLiveHttpsServerWhenConfigured() = runBlocking {
        val url = System.getenv("SYNA_PROBE_URL") ?: return@runBlocking
        val result = ReachabilityProbe.probe(url)
        assertTrue(result.reachable, result.message)
        assertTrue(result.message.contains("TLS certificate matches"))
    }

    @Test
    fun probesARealHttpServer() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/server") { exchange ->
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val result = ReachabilityProbe.probe(
                advertisedUrl = "http://127.0.0.1:${server.address.port}",
            )
            assertTrue(result.reachable, result.message)
            assertTrue(result.message.contains("plain HTTP"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun acceptsPlainHttpAsDiagnosticOnly() {
        val result = evaluateServerInfo(
            body = body,
            actualTlsFingerprint = null,
            expectedServerId = null,
            expectedTlsFingerprint = null,
            requiresTls = false,
        )
        assertTrue(result.reachable)
        assertTrue(result.message.contains("plain HTTP"))
    }
}
