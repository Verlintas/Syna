package dev.syna.servergui.core

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** Result of probing the advertised URL from the server GUI. */
data class ReachabilityProbeResult(
    val reachable: Boolean,
    val message: String,
    val serverId: String? = null,
    val tlsFingerprint: String? = null,
)

/**
 * Fetches `GET /v1/server` through the advertised URL and checks the public
 * endpoint against the expected Syna identity and TLS certificate.
 *
 * The probe intentionally accepts a self-signed certificate so it can test a
 * LAN/VPN/tunnel deployment. It never sends a bearer token or setup code and is
 * a diagnostic, not a replacement for Android's pinned connection.
 */
object ReachabilityProbe {
    suspend fun probe(
        advertisedUrl: String,
        expectedServerId: String? = null,
        expectedTlsFingerprint: String? = null,
        timeout: Duration = Duration.ofSeconds(8),
    ): ReachabilityProbeResult = withContext(Dispatchers.IO) {
        val base = advertisedUrl.trim().trimEnd('/')
        val uri = runCatching { URI("$base/v1/server") }.getOrNull()
            ?: return@withContext ReachabilityProbeResult(false, "The advertised URL is not valid.")
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return@withContext ReachabilityProbeResult(
                false,
                "The advertised URL must start with http:// or https://.",
            )
        }
        if (uri.rawUserInfo != null) {
            return@withContext ReachabilityProbeResult(
                false,
                "The advertised URL must not contain a username or password.",
            )
        }
        if (!uri.rawPath.orEmpty().endsWith("/v1/server") ||
            uri.rawQuery != null ||
            uri.rawFragment != null
        ) {
            return@withContext ReachabilityProbeResult(
                false,
                "Use a root origin with no path, query, or fragment.",
            )
        }

        val capturedFingerprint = AtomicReference<String?>(null)
        val client = buildClient(scheme == "https", timeout, capturedFingerprint)
        val request = HttpRequest.newBuilder(uri)
            .timeout(timeout)
            .header("Accept", "application/json")
            .header("User-Agent", "Syna-Server-GUI-Probe")
            .GET()
            .build()
        try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) {
                return@withContext ReachabilityProbeResult(
                    false,
                    "The URL returned HTTP ${response.statusCode()}. A tunnel provider page or proxy error is not a Syna server.",
                )
            }
            evaluateServerInfo(
                body = response.body(),
                actualTlsFingerprint = capturedFingerprint.get(),
                expectedServerId = expectedServerId,
                expectedTlsFingerprint = expectedTlsFingerprint,
                requiresTls = scheme == "https",
            )
        } catch (error: Exception) {
            ReachabilityProbeResult(
                false,
                "Could not reach the advertised URL: ${error.message ?: error::class.simpleName}",
            )
        }
    }

    private fun buildClient(
        https: Boolean,
        timeout: Duration,
        capturedFingerprint: AtomicReference<String?>,
    ): HttpClient {
        val builder = HttpClient.newBuilder()
            .connectTimeout(timeout)
            .followRedirects(HttpClient.Redirect.NEVER)
        if (https) {
            val trust = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    chain?.firstOrNull()?.let { certificate ->
                        capturedFingerprint.set(sha256Hex(certificate.encoded))
                    }
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf(trust), null)
            builder.sslContext(context)
            builder.sslParameters(SSLParameters().apply { endpointIdentificationAlgorithm = null })
        }
        return builder.build()
    }
}

internal fun evaluateServerInfo(
    body: String,
    actualTlsFingerprint: String?,
    expectedServerId: String?,
    expectedTlsFingerprint: String?,
    requiresTls: Boolean,
): ReachabilityProbeResult {
    val json = runCatching {
        Json { ignoreUnknownKeys = true }.parseToJsonElement(body).jsonObject
    }.getOrNull() ?: return ReachabilityProbeResult(
        false,
        "The URL did not return a Syna /v1/server JSON response.",
    )
    fun field(name: String): String? =
        (json[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    val serverId = field("server_id")
        ?: return ReachabilityProbeResult(false, "The response has no Syna server ID.")
    val serverPub = field("server_pub")
        ?: return ReachabilityProbeResult(false, "The response has no Syna server public key.")
    val advertisedTls = field("tls_fingerprint")
    val helloSig = field("hello_sig")
    val claimed = (json["claimed"] as? JsonPrimitive)?.contentOrNull

    if (expectedServerId != null && !expectedServerId.equals(serverId, ignoreCase = true)) {
        return ReachabilityProbeResult(
            false,
            "Reached a different Syna server: expected $expectedServerId, got $serverId.",
            serverId,
            advertisedTls,
        )
    }
    if (requiresTls) {
        if (actualTlsFingerprint == null) {
            return ReachabilityProbeResult(
                false,
                "HTTPS was requested but the probe did not receive a TLS certificate.",
                serverId,
                advertisedTls,
            )
        }
        if (advertisedTls == null) {
            return ReachabilityProbeResult(
                false,
                "The HTTPS endpoint did not advertise a TLS fingerprint. It is probably an HTTP proxy or a non-Syna endpoint.",
                serverId,
                actualTlsFingerprint,
            )
        }
        if (!actualTlsFingerprint.equals(advertisedTls, ignoreCase = true)) {
            return ReachabilityProbeResult(
                false,
                "TLS certificate mismatch: the public endpoint certificate differs from the Syna server's signed fingerprint.",
                serverId,
                actualTlsFingerprint,
            )
        }
        if (expectedTlsFingerprint != null &&
            !actualTlsFingerprint.equals(expectedTlsFingerprint, ignoreCase = true)
        ) {
            return ReachabilityProbeResult(
                false,
                "TLS certificate mismatch: the public endpoint is not the running Syna server.",
                serverId,
                actualTlsFingerprint,
            )
        }
        if (helloSig == null) {
            return ReachabilityProbeResult(
                false,
                "The HTTPS response has no signed server hello. The endpoint is not a Syna TLS server.",
                serverId,
                actualTlsFingerprint,
            )
        }
    }

    val fingerprint = if (requiresTls) actualTlsFingerprint else null
    val status = when (claimed) {
        "true" -> "claimed"
        "false" -> "unclaimed"
        else -> "unknown claim state"
    }
    val transport = if (requiresTls) {
        "TLS certificate matches the server response"
    } else {
        "plain HTTP (no TLS pin)"
    }
    return ReachabilityProbeResult(
        true,
        "Reachable Syna server · $status · $transport",
        serverId,
        fingerprint,
    )
}

private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
