package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure PQ-07 rekey policy.
 *
 * The Rust session is the authority and has its own tests; these pin the client
 * mirror so a change to one side cannot silently drift from the other.
 */
class SessionRekeyTest {
    @Test
    fun policyConstantsMatchTheCoreDefaults() {
        assertEquals(30L * 24 * 60 * 60 * 1_000, MAX_SESSION_AGE_MS)
        assertEquals(10_000L, MAX_SESSION_MESSAGES)
        assertEquals(8L * 1024 * 1024 * 1024, MAX_SESSION_BYTES)
    }

    @Test
    fun lifetimePolicyIsBoundaryInclusive() {
        val fresh = SessionLifetime(establishedAtMs = 1_000, messages = 0, bytes = 0)
        assertFalse(sessionRekeyRequired(fresh, 1_000 + MAX_SESSION_AGE_MS - 1))
        assertTrue(sessionRekeyRequired(fresh, 1_000 + MAX_SESSION_AGE_MS))

        assertTrue(
            sessionRekeyRequired(
                SessionLifetime(establishedAtMs = 1_000, messages = MAX_SESSION_MESSAGES, bytes = 0),
                1_000,
            ),
        )
        assertTrue(
            sessionRekeyRequired(
                SessionLifetime(establishedAtMs = 1_000, messages = 0, bytes = MAX_SESSION_BYTES),
                1_000,
            ),
        )
    }

    @Test
    fun legacyUntrackedStateIsNotInfinitelyOld() {
        assertFalse(
            sessionRekeyRequired(
                SessionLifetime(establishedAtMs = 0, messages = 0, bytes = 0),
                Long.MAX_VALUE,
            ),
        )
        // A clock that moved backwards must not report a rekey.
        assertFalse(
            sessionRekeyRequired(
                SessionLifetime(establishedAtMs = 2_000, messages = 0, bytes = 0),
                1_000,
            ),
        )
    }

    @Test
    fun sendActionRekeysOnlyWhenTheBoundIsReached() {
        assertEquals(RekeySendAction.ENCRYPT, rekeySendAction(false, false))
        assertEquals(RekeySendAction.ENCRYPT, rekeySendAction(false, true))
        assertEquals(RekeySendAction.REKEY, rekeySendAction(true, true))
        assertEquals(RekeySendAction.READ_ONLY, rekeySendAction(true, false))
    }

    @Test
    fun acceptDecisionFollowsTheCoreOrder() {
        assertEquals(
            RekeyAcceptDecision.NOT_A_REKEY,
            rekeyAcceptDecision(
                isRekey = false,
                peerSupportsRekey = true,
                existingSuite = SESSION_SUITE_CLASSIC,
                initSuite = SESSION_SUITE_CLASSIC,
                existingSessionIdHex = "aa",
                incomingSessionIdHex = "bb",
            ),
        )
        assertEquals(
            RekeyAcceptDecision.REJECT_NOT_NEGOTIATED,
            rekeyAcceptDecision(
                isRekey = true,
                peerSupportsRekey = false,
                existingSuite = SESSION_SUITE_CLASSIC,
                initSuite = SESSION_SUITE_CLASSIC,
                existingSessionIdHex = "aa",
                incomingSessionIdHex = "bb",
            ),
        )
        assertEquals(
            RekeyAcceptDecision.REJECT_DOWNGRADE,
            rekeyAcceptDecision(
                isRekey = true,
                peerSupportsRekey = true,
                existingSuite = SESSION_SUITE_HYBRID,
                initSuite = SESSION_SUITE_CLASSIC,
                existingSessionIdHex = "aa",
                incomingSessionIdHex = "bb",
            ),
        )
        assertEquals(
            RekeyAcceptDecision.ACCEPT,
            rekeyAcceptDecision(
                isRekey = true,
                peerSupportsRekey = true,
                existingSuite = SESSION_SUITE_CLASSIC,
                initSuite = SESSION_SUITE_CLASSIC,
                existingSessionIdHex = "aa",
                incomingSessionIdHex = "bb",
            ),
        )
    }

    @Test
    fun duplicateRekeyInitIsIdempotent() {
        assertEquals(
            RekeyAcceptDecision.IGNORE_DUPLICATE,
            rekeyAcceptDecision(
                isRekey = true,
                peerSupportsRekey = true,
                existingSuite = SESSION_SUITE_CLASSIC,
                initSuite = SESSION_SUITE_CLASSIC,
                existingSessionIdHex = "AABB",
                incomingSessionIdHex = "aabb",
            ),
        )
    }

    @Test
    fun capabilityTokenIsExact() {
        assertTrue(peerSupportsSessionRekey("session-rekey"))
        assertTrue(peerSupportsSessionRekey("pq-signatures, session-rekey"))
        assertTrue(peerSupportsSessionRekey("SESSION-REKEY"))
        assertFalse(peerSupportsSessionRekey("session-rekey-v2"))
        assertFalse(peerSupportsSessionRekey("session"))
        assertFalse(peerSupportsSessionRekey(null))
        assertFalse(peerSupportsSessionRekey(""))
    }

    @Test
    fun readOnlyWarningMakesNoForwardSecrecyClaim() {
        assertFalse(SESSION_READ_ONLY_WARNING.contains("forward secrecy", ignoreCase = true))
        assertFalse(SESSION_REKEY_NOTICE.contains("forward secrecy", ignoreCase = true))
        assertTrue(RekeyUnavailableException().message == SESSION_READ_ONLY_WARNING)
    }
}
