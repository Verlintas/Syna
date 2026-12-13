package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PQ-02/PQ-03 client policy: capability, ids, refill, and rotation. */
class PqxdhPrekeysTest {
    @Test
    fun relayAdvertisesPqxdhOnlyForTheExactToken() {
        assertTrue(relayAdvertisesPqxdh("pqxdh"))
        assertTrue(relayAdvertisesPqxdh("pq-signatures, PQXDH ,header-confidentiality"))
        assertFalse(relayAdvertisesPqxdh("pqxdh-v2"))
        assertFalse(relayAdvertisesPqxdh("pq-signatures,header-confidentiality"))
        assertFalse(relayAdvertisesPqxdh(""))
        assertFalse(relayAdvertisesPqxdh(null))
    }

    @Test
    fun pqOneTimePrekeyIdsUseTheHighBitNamespace() {
        val id = pqOpkId(7)
        assertEquals(0x8000_0007L, id)
        assertTrue(isPqOneTimePrekeyId(id))
        assertEquals(7L, pqOpkCounter(id))
        assertFalse(isPqOneTimePrekeyId(pqOpkId(0) - 1))
        // The signed PQSPK id keeps bit 31 clear and is never confused with a
        // one-time id.
        assertFalse(isPqOneTimePrekeyId(7))
    }

    @Test
    fun freshMaterialWithAFullPqPoolNeedsNothing() {
        val plan = planPrekeyRefresh(
            nowMs = 1_000,
            createdAtMs = 1_000,
            expiresAtMs = Long.MAX_VALUE,
            hasOneTimePrekey = true,
            pqSupported = true,
            unusedPqOneTimePrekeys = PQ_OPK_REPLENISH_THRESHOLD,
        )
        assertEquals(PrekeyRefreshKind.NONE, plan.kind)
        assertFalse(plan.rotateSignedPrekey)
        assertEquals(0, plan.pqOneTimePrekeyBatch)
    }

    @Test
    fun aConsumedClassicalOneTimePrekeyForcesAFullRotatingRefresh() {
        val plan = planPrekeyRefresh(
            nowMs = 1_000,
            createdAtMs = 1_000,
            expiresAtMs = 1_000_000,
            hasOneTimePrekey = false,
            pqSupported = true,
            unusedPqOneTimePrekeys = 99,
        )
        assertEquals(PrekeyRefreshKind.FULL, plan.kind)
        assertTrue(plan.rotateSignedPrekey)
        assertEquals(PQ_OPK_BATCH_SIZE, plan.pqOneTimePrekeyBatch)
    }

    @Test
    fun theSignedPrekeysRotateOnTheSevenDaySchedule() {
        val plan = planPrekeyRefresh(
            nowMs = SPK_ROTATION_INTERVAL_MS + 1,
            createdAtMs = 1,
            expiresAtMs = Long.MAX_VALUE,
            hasOneTimePrekey = true,
            pqSupported = true,
            unusedPqOneTimePrekeys = 99,
        )
        assertEquals(PrekeyRefreshKind.FULL, plan.kind)
        assertTrue(plan.rotateSignedPrekey)
    }

    @Test
    fun anExpiringSignedPrekeyRefreshesInsideTheWindow() {
        val plan = planPrekeyRefresh(
            nowMs = 1_000,
            createdAtMs = 1_000,
            expiresAtMs = 1_000 + PREKEY_REFRESH_WINDOW_MS - 1,
            hasOneTimePrekey = true,
            pqSupported = false,
            unusedPqOneTimePrekeys = 0,
        )
        assertEquals(PrekeyRefreshKind.FULL, plan.kind)
        assertTrue(plan.rotateSignedPrekey)
        // A v1-only relay never grows a PQ batch.
        assertEquals(0, plan.pqOneTimePrekeyBatch)
    }

    @Test
    fun aLowPqPoolRefillsWithoutRotatingTheSignedPrekeys() {
        val plan = planPrekeyRefresh(
            nowMs = 1_000,
            createdAtMs = 1_000,
            expiresAtMs = Long.MAX_VALUE,
            hasOneTimePrekey = true,
            pqSupported = true,
            unusedPqOneTimePrekeys = 5,
        )
        assertEquals(PrekeyRefreshKind.PQ_REFILL, plan.kind)
        assertFalse(plan.rotateSignedPrekey)
        assertEquals(PQ_OPK_BATCH_SIZE - 5, plan.pqOneTimePrekeyBatch)
    }

    @Test
    fun aV1RelayNeverRefillsThePqPool() {
        val plan = planPrekeyRefresh(
            nowMs = 1_000,
            createdAtMs = 1_000,
            expiresAtMs = Long.MAX_VALUE,
            hasOneTimePrekey = true,
            pqSupported = false,
            unusedPqOneTimePrekeys = 0,
        )
        assertEquals(PrekeyRefreshKind.NONE, plan.kind)
        assertEquals(0, plan.pqOneTimePrekeyBatch)
    }

    @Test
    fun sessionCapabilitiesNameOnlyTheNegotiatedPeers() {
        assertEquals(
            "session-rekey,header-confidentiality,pqxdh",
            peerCapabilitiesForSession(
                bundleIsV2 = true,
                headerConfidential = true,
                rekey = true,
            ),
        )
        assertEquals(
            "header-confidentiality",
            peerCapabilitiesForSession(
                bundleIsV2 = false,
                headerConfidential = true,
                rekey = false,
            ),
        )
        assertEquals(
            "session-rekey,pqxdh",
            peerCapabilitiesForSession(
                bundleIsV2 = true,
                headerConfidential = false,
                rekey = true,
            ),
        )
        assertEquals(
            "",
            peerCapabilitiesForSession(
                bundleIsV2 = false,
                headerConfidential = false,
                rekey = false,
            ),
        )
    }
}
