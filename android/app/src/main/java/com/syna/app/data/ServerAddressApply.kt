package com.syna.app.data

import kotlinx.coroutines.CancellationException

/** Outcome of applying a reviewed server address. */
internal sealed interface ServerAddressApplyResult {
    /** The address, identity, and certificate already match; nothing was written. */
    data object NoOp : ServerAddressApplyResult

    /** The staged state was persisted and the new client was installed. */
    data object Applied : ServerAddressApplyResult
}

/**
 * The address was committed but the first authenticated reconnect failed.
 *
 * The new address and certificate remain saved. Callers surface this message
 * and restart polling so the normal retry loop can authenticate later.
 */
internal class ServerAddressReconnectFailure(
    message: String,
    cause: Throwable,
) : IllegalStateException(message, cause)

/**
 * Runs the address-change transaction in a fixed order.
 *
 * 1. A repeated apply for the exact current address/id/pin is a no-op.
 * 2. The fresh preview must match the reviewed URL, server ID, and TLS pin.
 * 3. The next state is persisted before the API client or active state is
 *    replaced and before polling is stopped. A persist failure therefore
 *    leaves the old address, client, and poll loop intact.
 * 4. After commit, any authentication failure or cancellation restarts
 *    polling. The new address stays saved; authentication retries normally.
 *
 * The callbacks keep the ordering testable without an Android Context or a
 * live relay.
 */
internal suspend fun applyServerAddressChange(
    state: PersistedState,
    preview: ServerAddressPreview,
    expectedServerUrl: String,
    expectedServerIdHex: String,
    expectedTlsFingerprintHex: String,
    acceptTlsChange: Boolean,
    persist: suspend (PersistedState) -> Unit,
    install: (PersistedState) -> Unit,
    onCommitted: () -> Unit = {},
    restartPolling: () -> Unit,
    reconnect: suspend () -> Unit,
    describeError: (Throwable) -> String,
): ServerAddressApplyResult {
    if (serverAddressChangeIsNoOp(
            currentServerUrl = state.serverUrl,
            currentServerIdHex = state.serverIdHex,
            currentTlsFingerprintHex = state.tlsFingerprintHex,
            expectedServerUrl = expectedServerUrl,
            expectedServerIdHex = expectedServerIdHex,
            expectedTlsFingerprintHex = expectedTlsFingerprintHex,
        )
    ) {
        return ServerAddressApplyResult.NoOp
    }
    if (!serverAddressReviewMatches(
            preview = preview,
            expectedServerUrl = expectedServerUrl,
            expectedServerIdHex = expectedServerIdHex,
            expectedTlsFingerprintHex = expectedTlsFingerprintHex,
        )
    ) {
        throw IllegalStateException(
            "The server identity or certificate changed after you checked it. " +
                "Check the new address again before saving.",
        )
    }
    if (preview.tlsChanged && !acceptTlsChange) {
        throw IllegalArgumentException(
            "Confirm that you verified the new certificate before using this address.",
        )
    }
    val newTlsFingerprint = if (preview.plainHttp) "" else preview.tlsFingerprintHex
    val newServerName = state.serverName.takeIf { it.isNotBlank() }
        ?: serverDisplayName(preview.serverUrl)
    val next = state.withServerAddressChange(
        newServerUrl = preview.serverUrl,
        newServerName = newServerName,
        newTlsFingerprintHex = newTlsFingerprint,
    )

    // Persist first. If this throws, the caller has not swapped current/api and
    // has not stopped the poll loop, so the old connection remains usable.
    persist(next)
    try {
        install(next)
    } catch (failure: Exception) {
        runCatching { restartPolling() }
        throw failure
    }
    runCatching { onCommitted() }

    try {
        reconnect()
    } catch (cancelled: CancellationException) {
        // Cancellation is not a rollback: the new address is already durable.
        runCatching { restartPolling() }
        throw cancelled
    } catch (failure: Exception) {
        runCatching { restartPolling() }
        throw ServerAddressReconnectFailure(
            "The new address was saved, but reconnecting failed: " +
                "${describeError(failure)} Reconnecting will retry.",
            failure,
        )
    }
    return ServerAddressApplyResult.Applied
}
