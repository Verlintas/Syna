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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PQ-04 device probe: fetch and verify a v2 identity/bundle from the QR value
 * and initiate a real PQXDH suite-2 session from the shipped client.
 *
 * A host peer (`scripts/pq04/pqxdh_peer.rs`) owns the relay, publishes a v2
 * bundle, and creates an invite. This probe joins with that invite, starts from
 * the owner's 29-character Syna ID (exactly what the identity QR encodes),
 * fetches the v2 bundle, verifies the dual-signed document and PQ prekeys, and
 * sends a suite-2 message. The host peer accepts and decrypts it.
 *
 * Opt-in: needs a running relay. Run with:
 *
 * ```
 * adb -s emulator-5556 shell am instrument -w \
 *   -e class com.syna.app.data.Pq04PqxdhDeviceProbeInstrumentedTest \
 *   -e pq04ServerUrl http://10.0.2.2:9462 \
 *   -e pq04InviteCode <code> -e pq04InviteId <id> \
 *   -e pq04OwnerId <syna-id> -e pq04ServerId <hex> \
 *   com.syna.app.glass.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 */
@RunWith(AndroidJUnit4::class)
@DeviceProbe
class Pq04PqxdhDeviceProbeInstrumentedTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val serverUrl = arguments.getString("pq04ServerUrl")
    private val inviteCode = arguments.getString("pq04InviteCode")
    private val inviteId = arguments.getString("pq04InviteId")
    private val ownerId = arguments.getString("pq04OwnerId")?.lowercase()
    private val serverId = arguments.getString("pq04ServerId")?.lowercase()

    @Test
    fun fetchesTheQrIdentityAndSendsASuiteTwoMessage() {
        assumeTrue(
            "pq04ServerUrl/invite/owner are not set; device probe skipped",
            !serverUrl.isNullOrBlank() && !inviteCode.isNullOrBlank() &&
                !inviteId.isNullOrBlank() && !ownerId.isNullOrBlank() &&
                !serverId.isNullOrBlank(),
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
                repository.createIdentity("PQ04 Device")
            }
            repository.connectServer(
                rawUrl = serverUrl!!,
                code = inviteCode!!,
                setupMode = false,
                expectedTlsFingerprint = null,
                acceptUnknownTls = true,
                inviteId = inviteId,
                expectedServerId = serverId,
            )
            // This is the scan path after the QR parser: the QR payload is the
            // 29-character Syna ID. addContact fetches and verifies the v2
            // bundle (dual-signed document, PQSPK, PQ-OPK).
            val added = repository.addContact(ownerId!!)
            assertEquals("added peer", ownerId, added)
            repository.sendMessage(
                peerIdHex = ownerId!!,
                text = "android pqxdh hello",
                expectedServerId = serverId,
            )
        }
        val snapshot = repository.snapshot.value
        assertTrue("send failed: ${snapshot.error}", snapshot.error == null)
        assertTrue("the relay must be ready", snapshot.serverReady)
        assertEquals("server id", serverId, snapshot.state.serverIdHex.lowercase())
        Log.i(
            TAG,
            "PQXDH_ANDROID_SEND_OK server_id=${snapshot.state.serverIdHex} " +
                "identity=${snapshot.identityHex} peer=$ownerId",
        )
    }

    private fun awaitReady(repository: SynaRepository) {
        val deadline = SystemClock.elapsedRealtime() + READY_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (repository.snapshot.value.phase != Phase.LOADING) return
            Thread.sleep(POLL_MS)
        }
        throw AssertionError("repository did not finish loading within ${READY_TIMEOUT_MS}ms")
    }

    private companion object {
        const val TAG = "Pq04PqxdhProbe"
        const val READY_TIMEOUT_MS = 30_000L
        const val POLL_MS = 100L
    }
}
