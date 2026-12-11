package com.syna.app.data

import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Security
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.ConnectionSpec
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.TlsVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PQ-08 device probe: what does this Android platform actually negotiate with
 * the hardened relay?
 *
 * This test is opt-in because it needs a running relay and a reachable host
 * address. Run it with:
 *
 * ```
 * adb -s emulator-5556 shell am instrument -w \
 *   -e class com.syna.app.data.Pq08TlsProbeInstrumentedTest \
 *   -e pq08ServerUrl https://10.0.2.2:9451 \
 *   -e pq08Pin <sha256-of-served-cert-der> \
 *   com.syna.app.debug.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 *
 * Without the arguments it is skipped, so the normal instrumented suite is
 * unaffected. It never fabricates a result: the negotiated group is reported
 * only when the platform exposes it, and the end-to-end observation of the
 * group comes from the relay-side tap described in docs/transport.md.
 */
@RunWith(AndroidJUnit4::class)
class Pq08TlsProbeInstrumentedTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val serverUrl = arguments.getString("pq08ServerUrl")
    private val expectedPin = arguments.getString("pq08Pin")?.lowercase()

    @Test
    fun pinningTlsVersionAndGroupVisibility(): Unit = runBlocking {
        assumeTrue(
            "pq08ServerUrl/pq08Pin are not set; device probe skipped",
            !serverUrl.isNullOrBlank() && !expectedPin.isNullOrBlank(),
        )
        val url = serverUrl!!
        val pin = expectedPin!!

        reportPlatform()

        // 1. Raw platform handshake, so the SSLSession is reachable and any
        // group-reporting API can be probed directly instead of guessed.
        val rawSession = rawHandshake(url.removePrefix("https://"), pin)
        assertEquals("TLSv1.3", rawSession.protocol)
        reportNegotiatedGroup(rawSession)

        // 2. The same OkHttp stack the app uses, with MODERN_TLS and a pin.
        val observed = AtomicReference<Handshake?>()
        val trust = PinOnlyTrustManager(pin)
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<X509TrustManager>(trust), SecureRandom())
        val client = OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .sslSocketFactory(context.socketFactory, trust)
            .hostnameVerifier { _, _ -> true }
            .callTimeout(20, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun secureConnectEnd(call: Call, handshake: Handshake?) {
                    observed.set(handshake)
                }
            })
            .build()
        client.newCall(Request.Builder().url("$url/v1/server").build()).execute().use { response ->
            assertEquals(200, response.code)
            assertEquals(pin, trust.observedFingerprint)
            val handshake = observed.get()
            assertNotNull("OkHttp did not report a completed TLS handshake", handshake)
            assertEquals(TlsVersion.TLS_1_3, handshake!!.tlsVersion)
            val peerCertificates = handshake.peerCertificates.map { sha256Hex(it.encoded) }
            Log.i(
                TAG,
                "OKHTTP_HANDSHAKE tls=${handshake.tlsVersion} cipher=${handshake.cipherSuite} " +
                    "peer_certificates=$peerCertificates",
            )
            // API 30 Conscrypt does not always surface the chain through
            // SSLSession here even though the trust manager received it; the
            // pin is asserted from the trust manager above.
            if (peerCertificates.isNotEmpty()) {
                assertEquals(pin, peerCertificates.first())
            }
        }

        // 3. The app's first-use probe: an unpinned client still reports the
        // certificate it saw, which the caller compares with the signed hello.
        val probe = SynaApi(url, pinnedTlsFingerprint = null, allowUnknownCertificate = true)
            .probeServerHello()
        assertEquals(pin, probe.certificateFingerprint?.lowercase())
        Log.i(TAG, "PROBE_CERT_SHA256=${probe.certificateFingerprint?.lowercase()}")

        // 4. Pinned app client: the request succeeds only if the exact pin matches.
        val pinned = SynaApi(url, pinnedTlsFingerprint = pin)
        val info = pinned.serverInfo()
        assertEquals(pin, info.tlsFingerprint?.lowercase())
        Log.i(
            TAG,
            "PINNED_SERVER_INFO id=${info.serverId} tls_fingerprint=${info.tlsFingerprint}",
        )

        // 5. Wrong pin: the handshake must be rejected before any request is sent.
        val wrongPin = "00".repeat(32)
        try {
            SynaApi(url, pinnedTlsFingerprint = wrongPin).serverInfo()
            fail("A wrong pinned fingerprint was accepted")
        } catch (mismatch: TlsPinMismatchException) {
            assertEquals(wrongPin, mismatch.expectedFingerprint.lowercase())
            assertEquals(pin, mismatch.observedFingerprint.lowercase())
            Log.i(
                TAG,
                "WRONG_PIN_REJECTED expected=${mismatch.expectedFingerprint} " +
                    "observed=${mismatch.observedFingerprint}",
            )
        }
    }

    private fun reportPlatform() {
        Log.i(
            TAG,
            "PLATFORM sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE} " +
                "model=${Build.MODEL}",
        )
        Security.getProviders()
            .filter { it.name.contains("Conscrypt", ignoreCase = true) || it.name == "AndroidOpenSSL" }
            .forEach { provider ->
                Log.i(
                    TAG,
                    "PROVIDER name=${provider.name} version=${provider.version} " +
                        "class=${provider.javaClass.name} info=${provider.info}",
                )
            }
        val context = SSLContext.getInstance("TLS")
        context.init(null, null, null)
        val supported = context.supportedSSLParameters
        Log.i(TAG, "SUPPORTED_PROTOCOLS=${supported.protocols.joinToString()}")
        Log.i(
            TAG,
            "SUPPORTED_GROUPS_API=" +
                supported.javaClass.methods.filter { it.name.contains("group", true) }
                    .joinToString { it.name },
        )
        // The platform Conscrypt is repackaged as com.android.org.conscrypt on
        // Android 11; org.conscrypt only exists if conscrypt-android is bundled.
        listOf("org.conscrypt.Conscrypt", "com.android.org.conscrypt.Conscrypt").forEach { name ->
            try {
                val type = Class.forName(name)
                val groupMethods = type.methods.filter { it.name.contains("group", true) }
                    .joinToString { it.name }
                val versionMethods = type.methods
                    .filter { it.name.contains("version", true) }
                    .joinToString { it.name }
                Log.i(
                    TAG,
                    "CONSCRYPT_CLASS $name present; group_methods=[$groupMethods] " +
                        "version_methods=[$versionMethods]",
                )
                listOf("version", "getVersion").forEach { method ->
                    runCatching { type.getMethod(method).invoke(null) }.onSuccess {
                        Log.i(TAG, "CONSCRYPT_VERSION $name.$method=$it")
                    }
                }
            } catch (failure: Throwable) {
                Log.i(TAG, "CONSCRYPT_CLASS $name unavailable: ${failure.javaClass.simpleName}")
            }
        }
        listOf(
            "org.conscrypt.NativeCrypto",
            "com.android.org.conscrypt.NativeCrypto",
        ).forEach { name ->
            try {
                val type = Class.forName(name)
                val groupMethods = type.declaredMethods
                    .filter { it.name.contains("group", true) }
                    .joinToString { it.name }
                Log.i(TAG, "CONSCRYPT_NATIVE $name present; group_methods=[$groupMethods]")
            } catch (failure: Throwable) {
                Log.i(TAG, "CONSCRYPT_NATIVE $name unavailable: ${failure.javaClass.simpleName}")
            }
        }
    }

    private fun rawHandshake(hostPort: String, pin: String): SSLSession {
        val host = hostPort.substringBeforeLast(':')
        val port = hostPort.substringAfterLast(':').toInt()
        val trust = PinOnlyTrustManager(pin)
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<X509TrustManager>(trust), SecureRandom())
        val socket = context.socketFactory.createSocket(host, port) as SSLSocket
        socket.use {
            it.sslParameters = it.sslParameters.apply {
                protocols = arrayOf("TLSv1.3")
                endpointIdentificationAlgorithm = null
            }
            it.soTimeout = 20_000
            it.startHandshake()
            assertEquals(pin, trust.observedFingerprint)
            val session = it.session
            val peerPins = try {
                session.peerCertificates.map { certificate -> sha256Hex(certificate.encoded) }
            } catch (failure: Throwable) {
                listOf("unavailable:${failure.javaClass.simpleName}")
            }
            Log.i(
                TAG,
                "RAW_HANDSHAKE protocol=${session.protocol} cipher=${session.cipherSuite} " +
                    "session_class=${session.javaClass.name} peer_certificates=$peerPins",
            )
            return session
        }
    }

    private fun reportNegotiatedGroup(session: SSLSession) {
        var type: Class<*>? = session.javaClass
        var found = false
        while (type != null && type != Any::class.java) {
            val methods = type.declaredMethods
                .filter { it.name.contains("group", ignoreCase = true) }
                .joinToString { it.name }
            if (methods.isNotEmpty()) {
                found = true
                Log.i(TAG, "SESSION_GROUP_METHODS ${type.name}: $methods")
            }
            type = type.superclass
        }
        listOf("getGroupName", "getNegotiatedGroup", "getKeyExchangeGroup", "getGroup")
            .forEach { name ->
                try {
                    val value = session.javaClass.getMethod(name).invoke(session)
                    Log.i(TAG, "SESSION_GROUP $name=$value")
                    found = true
                } catch (failure: Throwable) {
                    Log.i(
                        TAG,
                        "SESSION_GROUP $name unavailable: " +
                            (failure.cause?.javaClass?.simpleName ?: failure.javaClass.simpleName),
                    )
                }
            }
        if (!found) {
            Log.i(
                TAG,
                "SESSION_GROUP_NOT_EXPOSED platform offers no public per-session " +
                    "key-exchange-group API",
            )
        }
    }

    /** Trusts exactly one certificate SHA-256 and records what it saw. */
    private class PinOnlyTrustManager(private val pin: String) : X509TrustManager {
        @Volatile
        var observedFingerprint: String? = null
            private set

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (chain.isEmpty()) throw CertificateException("Empty certificate chain")
            val observed = sha256Hex(chain[0].encoded)
            observedFingerprint = observed
            if (observed != pin) {
                throw CertificateException("Certificate pin mismatch")
            }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            throw CertificateException("Client certificates are not used")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val TAG = "PQ08"

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
    }
}
