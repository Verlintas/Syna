package com.syna.app.data

import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PQ-05 device probe: does the app's own verification path accept the relay's
 * dual-signed v2 server hello, and refuse the downgrades it must?
 *
 * The probe is opt-in because it needs a running relay and a reachable host
 * address. Run it against the relay directly:
 *
 * ```
 * adb -s emulator-5556 shell am instrument -w \
 *   -e class com.syna.app.data.Pq05ServerHelloProbeInstrumentedTest \
 *   -e pq05ServerUrl https://10.0.2.2:9450 \
 *   -e pq05Pin <sha256-of-served-cert-der> \
 *   com.syna.app.glass.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 *
 * and with `-e pq05Expect v1` against `scripts/pq05-hello-tap.py --mode strip`,
 * which terminates TLS with the relay's own certificate (so the pin still
 * matches) and removes `pq_server_pub`/`pq_hello_sig` from `GET /v1/server`.
 *
 * Everything here goes through [verifyRelayHelloCore], the same function
 * `SynaRepository.verifyRelayHello` calls; the test never verifies a signature
 * itself. Without the arguments the test is skipped, so the ordinary
 * instrumented suite is unaffected.
 */
@RunWith(AndroidJUnit4::class)
@DeviceProbe
class Pq05ServerHelloProbeInstrumentedTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val serverUrl = arguments.getString("pq05ServerUrl")
    private val expectedPin = arguments.getString("pq05Pin")?.lowercase()
    private val expectation = arguments.getString("pq05Expect")?.trim()?.lowercase() ?: "v2"

    @Test
    fun serverHelloVerifiesOrIsRefusedThroughTheAppPath() {
        // The assumption must run on the JUnit thread: an assumption thrown
        // inside `runBlocking` is reported as a failure by AGP.
        assumeTrue(
            "pq05ServerUrl/pq05Pin are not set; device probe skipped",
            !serverUrl.isNullOrBlank() && !expectedPin.isNullOrBlank(),
        )
        runBlocking { probe(serverUrl!!, expectedPin!!) }
    }

    private suspend fun probe(url: String, pin: String) {
        Log.i(TAG, "PLATFORM sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE} " +
            "model=${Build.MODEL} expectation=$expectation")
        val api = SynaApi(url, pinnedTlsFingerprint = pin)
        val info = api.serverInfo()
        val observedCertificate = api.certificateFingerprint?.lowercase()
        assertEquals("the observed certificate must match the pin", pin, observedCertificate)
        assertEquals("the signed hello must name the pinned certificate", pin, info.tlsFingerprint?.lowercase())
        assertTrue(
            "the relay must advertise pq-signatures",
            relayAdvertisesPqSignatures(info.capabilities),
        )
        Log.i(
            TAG,
            "SERVER_INFO server_id=${info.serverId} fingerprint=${info.fingerprint} " +
                "capabilities=${info.capabilities} tls_fingerprint=${info.tlsFingerprint} " +
                "pq_server_pub_hex=${info.pqServerPub?.length ?: 0} " +
                "pq_hello_sig_hex=${info.pqHelloSig?.length ?: 0} " +
                "hello_sig_hex=${info.helloSig?.length ?: 0}",
        )

        // This client offers `pq-signatures` on every request, so the relay's
        // own advertisement promotes it to required: a v1 answer is a downgrade.
        val decision = choosePqVerification(info.capabilities, previouslyUpgraded = false)
        assertTrue("an offering client must require PQ signatures", decision.requirePqSignatures)

        when (expectation) {
            "v2" -> verifyDualSignedHello(info, pin, decision)
            "v1" -> refuseDowngradedHello(info, pin)
            else -> fail("unknown pq05Expect=$expectation (expected v2 or v1)")
        }
    }

    private suspend fun verifyDualSignedHello(
        info: ServerInfoDto,
        pin: String,
        decision: PqVerificationDecision,
    ) {
        val pqPublic = info.pqServerPub
        val pqSignature = info.pqHelloSig
        assertNotNull("a v2 hello must carry pq_server_pub", pqPublic)
        assertNotNull("a v2 hello must carry pq_hello_sig", pqSignature)
        assertEquals("ML-DSA-65 public key is 1952 bytes", 1952 * 2, pqPublic!!.length)
        assertEquals("ML-DSA-65 signature is 3309 bytes", 3309 * 2, pqSignature!!.length)
        val signature = info.helloSig?.hexToBytes()
        assertNotNull("a v2 hello must still carry the Ed25519 hello_sig", signature)

        val upgraded = verifyRelayHelloCore(
            info = info,
            actualFingerprint = pin,
            signature = signature!!,
            clientChallengeHex = null,
            requirePqSignatures = decision.requirePqSignatures,
        )
        assertTrue("the relay must be promoted to v2 after both signatures verify", upgraded)
        Log.i(TAG, "VERIFY_OK upgraded=$upgraded ed25519=ok ml_dsa_65=ok")

        // The pin/identity binding the repository applies after the signature:
        // server_id and the fingerprint are re-derived from server_pub.
        requireServerIdentityBinding(
            serverPublicKey = info.serverPub.hexToBytes(),
            declaredServerId = info.serverId,
            declaredFingerprint = info.fingerprint,
            storedServerId = info.serverId,
            storedFingerprint = info.fingerprint,
        )
        Log.i(TAG, "IDENTITY_BINDING_OK server_pub derives server_id and fingerprint")

        // Negative 1: a v1 hello after promotion is a downgrade.
        val downgraded = info.copy(pqServerPub = null, pqHelloSig = null)
        Log.i(
            TAG,
            "DOWNGRADE_REJECTED " +
                expectFailure("v1 hello after promotion") {
                    verifyRelayHelloCore(downgraded, pin, signature, null, requirePqSignatures = true)
                },
        )

        // Negative 2: a tampered ML-DSA-65 signature fails while Ed25519 passes.
        val tamperedSignature = info.copy(pqHelloSig = flipFirstNibble(pqSignature))
        Log.i(
            TAG,
            "TAMPERED_PQ_SIGNATURE_REJECTED " +
                expectFailure("tampered pq_hello_sig") {
                    verifyRelayHelloCore(tamperedSignature, pin, signature, null, true)
                },
        )

        // Negative 3: a changed PQ key changes the signed transcript.
        val changedKey = info.copy(pqServerPub = flipFirstNibble(pqPublic))
        Log.i(
            TAG,
            "CHANGED_PQ_KEY_REJECTED " +
                expectFailure("changed pq_server_pub") {
                    verifyRelayHelloCore(changedKey, pin, signature, null, true)
                },
        )

        // Negative 4: a different TLS fingerprint under the same signatures.
        Log.i(
            TAG,
            "CHANGED_TLS_FINGERPRINT_REJECTED " +
                expectFailure("changed TLS fingerprint") {
                    verifyRelayHelloCore(info, "00".repeat(32), signature, null, true)
                },
        )

        // Negative 5: a changed server key under an unchanged pin.
        val changedServerKey = info.copy(serverPub = flipFirstNibble(info.serverPub))
        Log.i(
            TAG,
            "CHANGED_SERVER_KEY_REJECTED " +
                expectFailure("changed server_pub") {
                    requireServerIdentityBinding(
                        serverPublicKey = changedServerKey.serverPub.hexToBytes(),
                        declaredServerId = changedServerKey.serverId,
                        declaredFingerprint = changedServerKey.fingerprint,
                        storedServerId = changedServerKey.serverId,
                        storedFingerprint = changedServerKey.fingerprint,
                    )
                },
        )

        verifySetupLinkPath(info, pin)
    }

    /**
     * PQ-04 QR budget: the setup link carries only the server URL, code, mode,
     * and the certificate fingerprint. The ML-DSA-65 material is fetched after
     * the scan (here: the same `GET /v1/server` the client makes after parsing
     * the link), never embedded in the link or QR.
     */
    private suspend fun verifySetupLinkPath(info: ServerInfoDto, pin: String) {
        val baseUrl = requireNotNull(serverUrl) { "pq05ServerUrl is required" }
        val code = "PQ05DEVICE"
        val link = buildSetupLink(
            serverUrl = baseUrl,
            code = code,
            setupMode = true,
            tlsFingerprint = pin,
        )
        Log.i(TAG, "SETUP_LINK length=${link.length} link=$link")
        val parameters = link.substringAfter('?').split('&').map { it.substringBefore('=') }.toSet()
        assertEquals(setOf("url", "code", "mode", "fp"), parameters)
        assertFalse("the link must not carry server_pub", link.contains(info.serverPub))
        assertFalse("the link must not carry pq_server_pub", link.contains(info.pqServerPub!!))
        assertFalse("the link must not carry pq_hello_sig", link.contains(info.pqHelloSig!!))
        assertFalse("the link must not mention PQ material", link.lowercase().contains("pq_"))
        assertTrue("the link must stay far below a version-40 QR", link.length < 512)

        val parsed = parseSetupLink(link)
        assertNotNull("the link must parse back", parsed)
        assertEquals(serverUrl!!.trimEnd('/'), parsed!!.serverUrl)
        assertEquals(pin, parsed.tlsFingerprint)

        // Fetch-after-scan: the dual-signed hello comes from the relay, not
        // from the link.
        val fetched = SynaApi(parsed.serverUrl, pinnedTlsFingerprint = parsed.tlsFingerprint)
            .serverInfo()
        val fetchedDecision = choosePqVerification(fetched.capabilities, previouslyUpgraded = false)
        val fetchedSignature = fetched.helloSig?.hexToBytes()
        assertNotNull(fetchedSignature)
        assertTrue(
            verifyRelayHelloCore(
                info = fetched,
                actualFingerprint = pin,
                signature = fetchedSignature!!,
                clientChallengeHex = null,
                requirePqSignatures = fetchedDecision.requirePqSignatures,
            ),
        )
        Log.i(
            TAG,
            "SETUP_LINK_FETCH_OK link_bytes=${link.length} " +
                "fetched_pq_server_pub_hex=${fetched.pqServerPub?.length ?: 0} " +
                "fetched_pq_hello_sig_hex=${fetched.pqHelloSig?.length ?: 0}",
        )
    }

    private fun refuseDowngradedHello(info: ServerInfoDto, pin: String) {
        assertTrue("the strip tap must have removed pq_server_pub", info.pqServerPub == null)
        assertTrue("the strip tap must have removed pq_hello_sig", info.pqHelloSig == null)
        val signature = info.helloSig?.hexToBytes()
        assertNotNull("the downgraded response still carries the v1 hello_sig", signature)
        Log.i(
            TAG,
            "V1_TO_V2_CLIENT_REJECTED " +
                expectFailure("v1 hello to an offering client") {
                    verifyRelayHelloCore(info, pin, signature!!, null, requirePqSignatures = true)
                },
        )
    }

    /** Runs [block], requires it to throw, and returns the logged reason. */
    private fun expectFailure(label: String, block: () -> Unit): String {
        try {
            block()
        } catch (failure: Throwable) {
            return "$label -> ${failure.javaClass.simpleName}: ${failure.message}"
        }
        fail("$label was accepted; the verification path did not fail closed")
        error("unreachable")
    }

    /** Flips the high nibble of the first byte, keeping the value the same size. */
    private fun flipFirstNibble(hex: String): String {
        val first = Character.digit(hex[0], 16)
        val replacement = if (first == 0) '1' else '0'
        return replacement + hex.substring(1)
    }

    private companion object {
        const val TAG = "PQ05"
    }
}
