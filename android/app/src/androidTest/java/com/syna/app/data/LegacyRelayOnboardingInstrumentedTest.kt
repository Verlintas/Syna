package com.syna.app.data

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.syna.app.SynaApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TST-03 device probe: onboard the shipped client against a real old relay.
 *
 * The ordinary Rust harness runs the tagged core against the current relay and
 * the current core against the tagged relay. This probe covers the remaining
 * client half: the app's own [SynaRepository] pinning, admission, auth, and
 * identity-binding path talking to a v0.1.x relay binary on the emulator.
 *
 * Opt-in because it needs a running relay. Run it with:
 *
 * ```
 * adb -s emulator-5556 shell am instrument -w \
 *   -e class com.syna.app.data.LegacyRelayOnboardingInstrumentedTest \
 *   -e legacyServerUrl https://10.0.2.2:9460 \
 *   -e legacySetupCode <code> \
 *   -e legacyServerId <hex> \
 *   -e legacyPin <sha256-of-served-cert-der> \
 *   com.syna.app.glass.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 *
 * The probe reuses the process-wide repository the UI uses and, when the app
 * already has an identity, adds the legacy server to it rather than creating a
 * second identity. Each run must use a fresh relay database because the setup
 * code is single-use.
 */
@RunWith(AndroidJUnit4::class)
@DeviceProbe
class LegacyRelayOnboardingInstrumentedTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val serverUrl = arguments.getString("legacyServerUrl")
    private val setupCode = arguments.getString("legacySetupCode")
    private val expectedServerId = arguments.getString("legacyServerId")?.lowercase()
    private val expectedPin = arguments.getString("legacyPin")?.lowercase()

    @Test
    fun currentClientOnboardsAgainstTheLegacyRelay() {
        assumeTrue(
            "legacyServerUrl/legacySetupCode/legacyServerId are not set; device probe skipped",
            !serverUrl.isNullOrBlank() && !setupCode.isNullOrBlank() &&
                !expectedServerId.isNullOrBlank(),
        )
        Log.i(
            TAG,
            "PLATFORM sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE} " +
                "model=${Build.MODEL}",
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = (context.applicationContext as SynaApplication).repository
        repository.start()
        awaitReady(repository)
        runBlocking {
            if (!repository.snapshot.value.identityReady) {
                repository.createIdentity("LegacyProbe")
            }
            repository.connectServer(
                rawUrl = serverUrl!!,
                code = setupCode!!,
                setupMode = true,
                expectedTlsFingerprint = expectedPin,
                acceptUnknownTls = expectedPin == null,
                expectedServerId = expectedServerId,
            )
        }
        val snapshot = repository.snapshot.value
        val state = snapshot.state
        assertTrue("the legacy relay must be ready: ${snapshot.error}", snapshot.serverReady)
        assertEquals("server id", expectedServerId, state.serverIdHex.lowercase())
        assertTrue("an identity-bound token must exist", state.token.isNotBlank())
        if (expectedPin != null) {
            assertEquals("the scanned pin must be the stored pin", expectedPin, state.tlsFingerprintHex)
        }
        Log.i(
            TAG,
            "LEGACY_ONBOARD server_url=${state.serverUrl} server_id=${state.serverIdHex} " +
                "tls_pin=${state.tlsFingerprintHex} identity=${snapshot.identityHex} " +
                "token_present=${state.token.isNotBlank()}",
        )
    }

    private fun awaitReady(repository: SynaRepository) {
        val deadline = SystemClock.elapsedRealtime() + READY_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (repository.snapshot.value.phase != Phase.LOADING) return
            Thread.sleep(POLL_MS)
        }
        fail("repository did not finish loading within ${READY_TIMEOUT_MS}ms")
    }

    private companion object {
        const val TAG = "LegacyRelayProbe"
        const val READY_TIMEOUT_MS = 30_000L
        const val POLL_MS = 100L
    }
}
