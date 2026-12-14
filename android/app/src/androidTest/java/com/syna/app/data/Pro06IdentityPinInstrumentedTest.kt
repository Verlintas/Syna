package com.syna.app.data

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.syna.app.SynaApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PRO-06 device probe: pin a contact's identity document, accept a legitimate
 * profile update, then block a DH-key rotation until the user verifies the new
 * safety number.
 *
 * A host peer (`scripts/pq04/pqxdh_peer_profile.rs`) owns the relay and updates
 * its document on command. The three methods run in order in one app data
 * directory; the script drives the host updates between them.
 *
 * ```
 * adb -s emulator-5556 shell am instrument -w \
 *   -e class com.syna.app.data.Pro06IdentityPinInstrumentedTest#addContactAndPin \
 *   -e pro06ServerUrl http://10.0.2.2:9463 \
 *   -e pro06InviteCode <code> -e pro06InviteId <id> \
 *   -e pro06OwnerId <syna-id> -e pro06ServerId <hex> \
 *   com.syna.app.glass.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 */
@RunWith(AndroidJUnit4::class)
@DeviceProbe
class Pro06IdentityPinInstrumentedTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val serverUrl = arguments.getString("pro06ServerUrl")
    private val inviteCode = arguments.getString("pro06InviteCode")
    private val inviteId = arguments.getString("pro06InviteId")
    private val ownerId = arguments.getString("pro06OwnerId")?.lowercase()
    private val serverId = arguments.getString("pro06ServerId")?.lowercase()

    @Test
    fun addContactAndPin() {
        requireArguments()
        val repository = readyRepository()
        runBlocking {
            ensureConnected(repository)
            val added = repository.addContact(ownerId!!)
            assertEquals("added peer", ownerId, added)
        }
        val contact = contact(repository)
        assertEquals("PQXDH Owner", contact.displayName)
        assertTrue("the first fetch must pin the document", contact.pinnedIdentityDocument.isNotBlank())
        assertTrue("no warning on first sight", contact.pinWarning.isBlank())
        assertFalse(contact.verified)
        Log.i(TAG, "PIN_ADD_OK owner=$ownerId pinned=${contact.pinnedIdentityDocument.length}")
    }

    @Test
    fun refreshProfileUpdate() {
        requireArguments()
        val repository = readyRepository()
        val before = contact(repository)
        assertTrue("contact from the first phase", before.pinnedIdentityDocument.isNotBlank())
        runBlocking { repository.refreshContact(ownerId!!) }
        val after = contact(repository)
        assertEquals("PQXDH Owner Two", after.displayName)
        assertTrue("a same-key profile update is accepted", after.pinWarning.isBlank())
        assertNotEquals(
            "the pinned document advances with the profile",
            before.pinnedIdentityDocument,
            after.pinnedIdentityDocument,
        )
        assertEquals("no key-change timestamp", 0L, after.keyChangedAt)
        Log.i(TAG, "PIN_PROFILE_OK version=${after.profileVersion}")
    }

    @Test
    fun refreshIdentityChangeBlocksAndVerify() {
        requireArguments()
        val repository = readyRepository()
        runBlocking { repository.refreshContact(ownerId!!) }
        val changed = contact(repository)
        assertEquals("identity_changed", changed.pinWarning)
        assertFalse("an identity change clears verification", changed.verified)
        assertTrue("the untrusted document waits for review", changed.pinPendingDocument.isNotBlank())

        var blocked = false
        runBlocking {
            try {
                repository.sendMessage(ownerId!!, "must not send", expectedServerId = serverId)
            } catch (failure: IllegalStateException) {
                blocked = failure.message.orEmpty().contains("identity changed")
            }
        }
        assertTrue("send must be blocked until the safety number is verified", blocked)

        runBlocking { repository.setContactVerified(ownerId!!, true) }
        val verified = contact(repository)
        assertTrue(verified.verified)
        assertTrue(verified.pinWarning.isBlank())
        assertEquals("the reviewed document is now pinned", "", verified.pinPendingDocument)
        assertTrue(verified.pinnedIdentityDocument.isNotBlank())

        runBlocking {
            repository.sendMessage(ownerId!!, "verified send", expectedServerId = serverId)
        }
        Log.i(TAG, "PIN_BLOCK_OK owner=$ownerId")
    }

    private fun requireArguments() {
        assumeTrue(
            "pro06ServerUrl/invite/owner are not set; device probe skipped",
            !serverUrl.isNullOrBlank() && !inviteCode.isNullOrBlank() &&
                !inviteId.isNullOrBlank() && !ownerId.isNullOrBlank() &&
                !serverId.isNullOrBlank(),
        )
    }

    private fun readyRepository(): SynaRepository {
        Log.i(
            TAG,
            "PLATFORM sdk=${Build.VERSION.SDK_INT} release=${Build.VERSION.RELEASE} " +
                "model=${Build.MODEL}",
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = (context.applicationContext as SynaApplication).repository
        repository.start()
        val deadline = SystemClock.elapsedRealtime() + READY_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (repository.snapshot.value.phase != Phase.LOADING) return repository
            Thread.sleep(POLL_MS)
        }
        throw AssertionError("repository did not finish loading")
    }

    private suspend fun ensureConnected(repository: SynaRepository) {
        val state = repository.snapshot.value.state
        if (state.serverIdHex.equals(serverId, ignoreCase = true) && state.token.isNotBlank()) {
            return
        }
        if (!repository.snapshot.value.identityReady) {
            repository.createIdentity("PRO-06 Device")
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
    }

    private fun contact(repository: SynaRepository): Contact =
        repository.snapshot.value.state.contacts.firstOrNull { it.synaIdHex == ownerId }
            ?: throw AssertionError("contact $ownerId is missing")

    private companion object {
        const val TAG = "Pro06IdentityPin"
        const val READY_TIMEOUT_MS = 30_000L
        const val POLL_MS = 100L
    }
}
