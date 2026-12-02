package com.syna.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PushRegistrationMemoTest {
    private val serverA = pushRegistrationServerSessionKey(
        "https://a.example",
        "11".repeat(16),
    )
    private val serverB = pushRegistrationServerSessionKey(
        "https://b.example",
        "22".repeat(16),
    )
    private val endpoint = "https://push.example/up/device"
    private val keyA = pushRegistrationKey("https://a.example", "11".repeat(16), endpoint)

    @Test
    fun successfulRegistrationSuppressesTheSameKeyOnly() {
        val memo = PushRegistrationMemo()
        assertTrue(memo.shouldAttempt(keyA))

        memo.markRegistered(keyA)
        assertTrue(memo.isRegistered(keyA))
        assertFalse(memo.shouldAttempt(keyA))

        val otherEndpoint = pushRegistrationKey(
            "https://a.example",
            "11".repeat(16),
            "https://push.example/up/other",
        )
        assertTrue(memo.shouldAttempt(otherEndpoint))
    }

    @Test
    fun failureThrottlesAutomaticRetriesButNotForcedOnes() {
        val memo = PushRegistrationMemo()
        memo.markFailed(keyA)

        assertFalse(memo.shouldAttempt(keyA))
        assertFalse(memo.isRegistered(keyA))
        assertTrue(memo.shouldAttempt(keyA, force = true))
    }

    @Test
    fun invalidationAllowsTheSameEndpointToRecover() {
        val memo = PushRegistrationMemo()
        memo.markRegistered(keyA)
        assertFalse(memo.shouldAttempt(keyA))

        memo.invalidate()

        assertFalse(memo.isRegistered(keyA))
        assertTrue(memo.shouldAttempt(keyA))
    }

    @Test
    fun invalidationClearsAFailedAttemptToo() {
        val memo = PushRegistrationMemo()
        memo.markFailed(keyA)
        assertFalse(memo.shouldAttempt(keyA))

        memo.invalidate()

        assertTrue(memo.shouldAttempt(keyA))
    }

    @Test
    fun serverScopedInvalidationLeavesOtherServersAlone() {
        val memo = PushRegistrationMemo()
        val endpointB = "https://push.example/up/b"
        val keyB = pushRegistrationKey("https://b.example", "22".repeat(16), endpointB)
        memo.markRegistered(keyA)

        memo.invalidateServer(serverB)
        assertTrue(memo.isRegistered(keyA))

        memo.invalidateServer(serverA)
        assertFalse(memo.isRegistered(keyA))
        assertTrue(memo.shouldAttempt(keyA))

        // A failed key for another server is also left untouched by a
        // different server's DELETE.
        memo.markFailed(keyB)
        memo.invalidateServer(serverA)
        assertFalse(memo.shouldAttempt(keyB))
        memo.invalidateServer(serverB)
        assertTrue(memo.shouldAttempt(keyB))
    }

    @Test
    fun periodicRefreshRunsAtMostOncePerServerSession() {
        val memo = PushRegistrationMemo()

        assertTrue(memo.claimPeriodicRefresh(serverA))
        assertFalse(memo.claimPeriodicRefresh(serverA))
        assertTrue(memo.claimPeriodicRefresh(serverB))
        assertFalse(memo.claimPeriodicRefresh(serverB))
    }
}
