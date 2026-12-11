package com.syna.app.data

import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SendJitterTest {
    @Test
    fun jitterStaysWithinTheDocumentedWindow() = runBlocking {
        val slept = mutableListOf<Long>()
        val jitter = SendJitter(
            maxDelayMs = SendJitter.DEFAULT_MAX_DELAY_MS,
            random = Random(7),
            sleep = { slept += it },
        )
        repeat(1_000) { jitter.beforeSend() }

        assertEquals(1_000, slept.size)
        assertTrue(slept.all { it in 0L..SendJitter.DEFAULT_MAX_DELAY_MS })
        assertTrue("jitter must not be constant", slept.distinct().size > 1)
        assertTrue(slept.any { it > SendJitter.DEFAULT_MAX_DELAY_MS / 2 })
    }

    @Test
    fun disabledJitterNeverSleeps() = runBlocking {
        var calls = 0
        val jitter = SendJitter(
            maxDelayMs = 0L,
            random = Random(7),
            sleep = { calls += 1 },
        )
        repeat(100) { jitter.beforeSend() }
        assertEquals(0, calls)
    }
}
