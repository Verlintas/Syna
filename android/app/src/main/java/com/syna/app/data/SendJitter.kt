package com.syna.app.data

import kotlin.random.Random
import kotlinx.coroutines.delay

/**
 * Random delay applied before a message is handed to the relay.
 *
 * Both 1:1 envelopes and MLS group messages pass through [SynaApi.sendEnvelope]
 * and [SynaApi.sendGroupMlsMessage], so the same jitter covers both paths,
 * including retries and group fan-out. The goal is to stop a relay or passive
 * observer from correlating an outgoing message with an immediately preceding
 * event (a typing indicator, a read receipt, a notification, or another
 * message) at sub-second precision. It does not hide message count, recipient
 * count, or coarse timing.
 *
 * The bound is deliberately small (`0..500` ms) and fixed: it is a metadata
 * trade-off, not a user-facing preference worth a settings row. Delaying a
 * typing indicator or receipt by up to half a second stays below the
 * noticeable-latency threshold for those signals. Receipts and typing share
 * the same path, so they are jittered too rather than left as a timing
 * fingerprint.
 *
 * [delay] is cancellable through structured concurrency: cancelling the
 * calling coroutine interrupts the sleep instead of leaving a pending send.
 */
class SendJitter(
    private val maxDelayMs: Long = DEFAULT_MAX_DELAY_MS,
    private val random: Random = Random.Default,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** Sleeps a random duration in `0..maxDelayMs`, then returns. */
    suspend fun beforeSend() {
        if (maxDelayMs <= 0L) return
        // nextLong(bound) is exclusive, so +1 includes the boundary.
        sleep(random.nextLong(maxDelayMs + 1))
    }

    companion object {
        /** Upper bound of the pre-send jitter, in milliseconds. */
        const val DEFAULT_MAX_DELAY_MS = 500L

        /** Production jitter: 0-500 ms, using the coroutine delay clock. */
        val REAL = SendJitter()

        /**
         * No delay. Tests that drive a real [SynaApi] against a local relay use
         * this so a send does not add up to half a second of wall-clock time.
         */
        val DISABLED = SendJitter(maxDelayMs = 0L)
    }
}
