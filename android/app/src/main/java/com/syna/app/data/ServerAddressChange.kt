package com.syna.app.data

/**
 * Verified facts shown before the transport address of a saved server changes.
 *
 * A preview is read-only. It is produced by probing only the new address and is
 * never persisted: [SynaRepository.changeServerAddress] probes again before it
 * commits anything, so a certificate or address change between review and
 * apply is rejected.
 */
data class ServerAddressPreview(
    /** Canonical URL of the probed address. */
    val serverUrl: String,
    /** `server_id` from the signed hello at the new address. */
    val serverIdHex: String,
    /** The server id already saved on this device. */
    val storedServerIdHex: String,
    /** Ed25519 identity fingerprint from the signed hello. */
    val serverFingerprintHex: String,
    /** The server identity fingerprint already saved on this device. */
    val storedServerFingerprintHex: String,
    /** Certificate pin currently stored for the active server, if any. */
    val storedTlsFingerprintHex: String,
    /** Certificate actually presented by the probed address, if HTTPS. */
    val tlsFingerprintHex: String,
    /** True only when a previously stored certificate is replaced by a different one. */
    val tlsChanged: Boolean,
    /** True for an explicit `http://` address; only HTTP-to-HTTP is allowed. */
    val plainHttp: Boolean,
    /** Existing custom server name to keep, or a host-derived fallback. */
    val serverName: String,
) {
    /** True only when the probed identity is the server already saved here. */
    val identityMatches: Boolean
        get() = serverIdHex.equals(storedServerIdHex, ignoreCase = true) &&
            serverFingerprintHex.equals(storedServerFingerprintHex, ignoreCase = true)
}

/** Local URL checks run before a new server address is probed. */
internal data class ServerAddressCandidate(
    val normalizedUrl: String,
    val sameAsCurrent: Boolean,
    val duplicateOfServerId: String?,
    val plainHttp: Boolean,
    val httpsDowngrade: Boolean,
)

/**
 * Normalizes [rawUrl] and compares it with the address of the active server and
 * the other servers saved on this device.
 *
 * Path, query, fragment, and non-HTTP scheme rejection stays in
 * [normalizeServerUrl]. The duplicate check compares canonical URLs and ignores
 * the active server id, because a saved snapshot of the active server may carry
 * the old address.
 */
internal fun serverAddressCandidate(
    rawUrl: String,
    currentUrl: String,
    currentServerId: String,
    savedServerUrls: Map<String, String>,
): ServerAddressCandidate {
    val normalized = normalizeServerUrl(rawUrl)
    val currentNormalized = runCatching { normalizeServerUrl(currentUrl) }.getOrNull()
    val duplicate = savedServerUrls.entries.firstOrNull { (serverId, savedUrl) ->
        if (serverId.isBlank() || serverId.equals(currentServerId, ignoreCase = true)) {
            return@firstOrNull false
        }
        runCatching { normalizeServerUrl(savedUrl) }.getOrNull() == normalized
    }?.key
    return ServerAddressCandidate(
        normalizedUrl = normalized,
        sameAsCurrent = currentNormalized != null && currentNormalized == normalized,
        duplicateOfServerId = duplicate,
        plainHttp = normalized.startsWith("http://"),
        httpsDowngrade = currentNormalized?.startsWith("https://") == true &&
            normalized.startsWith("http://"),
    )
}

/**
 * Rejects local address changes that must never reach the network probe.
 *
 * A change from HTTPS to plain HTTP is always refused. HTTP is allowed only
 * when the current address is already HTTP, and a URL used by another saved
 * server is never silently re-bound. Re-entering the current address is a
 * no-op, reported as an error instead of writing the same state again.
 */
internal fun requireServerAddressChangeAllowed(candidate: ServerAddressCandidate) {
    if (candidate.httpsDowngrade) {
        throw IllegalArgumentException(
            "An HTTPS server cannot be changed to plain HTTP. Use an HTTPS address.",
        )
    }
    if (candidate.duplicateOfServerId != null) {
        throw IllegalArgumentException(
            "That address is already used by another saved server. Choose a different address.",
        )
    }
    if (candidate.sameAsCurrent) {
        throw IllegalArgumentException("This server already uses that address.")
    }
}

/**
 * A certificate is "changed" only for an already-HTTPS server. A saved but
 * unreadable pin is treated as changed so it cannot silently trust a new
 * certificate. Introducing HTTPS where the saved server was plain HTTP
 * records a first pin instead of replacing one.
 */
internal fun serverAddressTlsFingerprintChanged(
    storedTlsFingerprintHex: String,
    newTlsFingerprintHex: String,
    currentUrlWasHttps: Boolean,
): Boolean {
    if (!currentUrlWasHttps) return false
    val observed = normalizeTlsFingerprint(newTlsFingerprintHex) ?: return false
    val stored = normalizeTlsFingerprint(storedTlsFingerprintHex)
    return stored != observed
}

/**
 * Applies a reviewed transport address to the active flat state and any saved
 * snapshot with the same server ID.
 *
 * This is deliberately a narrow state transform: identity, token, contacts,
 * groups, messages, sessions, prekeys, drafts, pins, pending sends, and unread
 * state are copied unchanged. The old address is not needed.
 */
internal fun PersistedState.withServerAddressChange(
    newServerUrl: String,
    newServerName: String,
    newTlsFingerprintHex: String,
): PersistedState {
    val activeServerId = serverIdHex
    val snapshots = serverStates.mapValues { (serverId, snapshot) ->
        if (serverId.equals(activeServerId, ignoreCase = true)) {
            snapshot.copy(
                serverUrl = newServerUrl,
                serverName = newServerName,
                tlsFingerprintHex = newTlsFingerprintHex,
            )
        } else {
            snapshot
        }
    }
    return copy(
        serverUrl = newServerUrl,
        serverName = newServerName,
        tlsFingerprintHex = newTlsFingerprintHex,
        serverStates = snapshots,
    )
}

/**
 * True only when a fresh preview still matches the exact identity and
 * certificate the person reviewed. Plain HTTP has no certificate, so its
 * reviewed fingerprint must be empty.
 */
internal fun serverAddressReviewMatches(
    preview: ServerAddressPreview,
    expectedServerIdHex: String,
    expectedTlsFingerprintHex: String,
): Boolean {
    if (!preview.serverIdHex.equals(expectedServerIdHex.trim(), ignoreCase = true)) return false
    return if (preview.plainHttp) {
        expectedTlsFingerprintHex.isBlank()
    } else {
        tlsFingerprintsMatch(preview.tlsFingerprintHex, expectedTlsFingerprintHex)
    }
}
