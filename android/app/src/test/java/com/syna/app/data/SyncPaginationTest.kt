package com.syna.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPaginationTest {
    @Test
    fun shortEnvelopePageWithMoreDataContinues() {
        // The relay's 4 MiB page budget can return 2 of a requested 50 rows.
        assertTrue(envelopeFetchHasMore(fetched = 2, cursorAdvanced = true))
        assertTrue(envelopeFetchHasMore(fetched = 50, cursorAdvanced = true))
    }

    @Test
    fun emptyOrStalledEnvelopePageStops() {
        assertFalse(envelopeFetchHasMore(fetched = 0, cursorAdvanced = true))
        assertFalse(envelopeFetchHasMore(fetched = 10, cursorAdvanced = false))
    }

    @Test
    fun shortGroupEventPageWithAHighWaterMarkContinues() {
        assertTrue(
            groupEventPageHasMore(
                fetched = 3,
                cursorAdvanced = true,
                latestEventSeq = 90,
                afterSeq = 30,
            ),
        )
    }

    @Test
    fun groupEventPageStopsAtTheHighWaterMarkOrWhenStalled() {
        assertFalse(
            groupEventPageHasMore(
                fetched = 3,
                cursorAdvanced = true,
                latestEventSeq = 30,
                afterSeq = 30,
            ),
        )
        assertFalse(
            groupEventPageHasMore(
                fetched = 10,
                cursorAdvanced = false,
                latestEventSeq = 90,
                afterSeq = 30,
            ),
        )
        assertFalse(
            groupEventPageHasMore(
                fetched = 0,
                cursorAdvanced = true,
                latestEventSeq = 90,
                afterSeq = 30,
            ),
        )
    }
}
