package com.syna.app.data

/**
 * Verified facts shown before the transport address of a saved server changes.
 *
 * A preview is read-only. It is produced by probing only the new address and is
 * never persisted: [SynaRepository.changeServerAddress] probes again before it
 * commits anything, so a certificate or address change between review and
 * apply is rejected. Each probe is bound to a fresh client challenge that is
 * deliberately not retained here; apply generates a new challenge instead of
 * reusing the reviewed one. The address change flow accepts HTTPS targets only;
 * [plainHttp] remains as a defensive field for state written by debug builds.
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
    /** True for an explicit `http://` address. Address changes reject these. */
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
    val duplicateActiveIdKey: String?,
    val plainHttp: Boolean,
    val currentPlainHttp: Boolean,
    val httpsDowngrade: Boolean,
)

/**
 * Normalizes [rawUrl] and compares it with the address of the active server and
 * the other servers saved on this device.
 *
 * Path, query, fragment, and non-HTTP scheme rejection stays in
 * [normalizeServerUrl]. The duplicate check compares canonical URLs. A saved
 * snapshot under a case variant of the active key (or a blank key whose stored
 * id is the active server) is ignored because it belongs to the same identity
 * and [PersistedState.withServerAddressChange] repairs its key. A differently
 * named key that claims the active server id is rejected as an ambiguous
 * duplicate instead of being merged away.
 */
internal fun serverAddressCandidate(
    rawUrl: String,
    currentUrl: String,
    currentServerId: String,
    savedServers: Map<String, PersistedServerState>,
): ServerAddressCandidate {
    val normalized = normalizeServerUrl(rawUrl)
    val currentNormalized = runCatching { normalizeServerUrl(currentUrl) }.getOrNull()
    val activeServerId = currentServerId.trim()
    val duplicate = savedServers.entries.firstOrNull { (key, saved) ->
        val savedKey = key.trim()
        val savedId = saved.serverIdHex.trim().ifBlank { savedKey }
        val belongsToActiveServer = activeServerId.isNotBlank() &&
            (savedId.equals(activeServerId, ignoreCase = true) ||
                savedKey.equals(activeServerId, ignoreCase = true))
        if (belongsToActiveServer) {
            return@firstOrNull false
        }
        runCatching { normalizeServerUrl(saved.serverUrl) }.getOrNull() == normalized
    }?.key
    // A non-blank key that is not the active key but claims the active server
    // id is an ambiguous duplicate. Case variants of the active key and blank
    // keys are repaired by withServerAddressChange; a second named server is
    // rejected so its data cannot be merged away silently.
    val duplicateActiveId = savedServers.entries.firstOrNull { (key, saved) ->
        val savedKey = key.trim()
        val savedId = saved.serverIdHex.trim().ifBlank { savedKey }
        activeServerId.isNotBlank() &&
            savedKey.isNotBlank() &&
            !savedKey.equals(activeServerId, ignoreCase = true) &&
            savedId.equals(activeServerId, ignoreCase = true)
    }?.key
    return ServerAddressCandidate(
        normalizedUrl = normalized,
        sameAsCurrent = currentNormalized != null && currentNormalized == normalized,
        duplicateOfServerId = duplicate,
        duplicateActiveIdKey = duplicateActiveId,
        plainHttp = normalized.startsWith("http://"),
        currentPlainHttp = currentNormalized?.startsWith("http://") == true,
        httpsDowngrade = currentNormalized?.startsWith("https://") == true &&
            normalized.startsWith("http://"),
    )
}

/**
 * Rejects local address changes that must never reach the network probe.
 *
 * The release app disables cleartext traffic, so HTTP addresses are debug-only
 * and cannot be reviewed or applied here. A server already saved over plain
 * HTTP must be removed and added again instead of changed in place. A URL used
 * by another saved server is never silently re-bound. Re-entering the current
 * address is reported as a no-op by [serverAddressChangeIsNoOp] before this
 * check; the preview path still refuses to probe the current address again.
 */
internal fun requireServerAddressChangeAllowed(candidate: ServerAddressCandidate) {
    if (candidate.currentPlainHttp) {
        throw IllegalArgumentException(
            "This server uses an unencrypted HTTP address. Its address cannot be changed " +
                "in place. Remove it and add the server again from a debug build.",
        )
    }
    if (candidate.plainHttp) {
        throw IllegalArgumentException(
            "Changing to a plain HTTP server address is unsupported. Use an HTTPS address.",
        )
    }
    if (candidate.httpsDowngrade) {
        throw IllegalArgumentException(
            "An HTTPS server cannot be changed to plain HTTP. Use an HTTPS address.",
        )
    }
    if (candidate.duplicateActiveIdKey != null) {
        throw IllegalArgumentException(
            "Another saved server already uses this server's ID under a different key. " +
                "Remove or repair that saved server before changing the address.",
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

/** True for an HTTPS URL regardless of the scheme's letter case or whitespace. */
internal fun isHttpsServerUrl(url: String): Boolean =
    url.trim().startsWith("https://", ignoreCase = true)

/**
 * Decides whether an address review must show and confirm a certificate change.
 *
 * The comparison fails closed:
 * - a blank or malformed fingerprint for an HTTPS target is treated as changed;
 * - any stored pin is compared even when the current URL is legacy HTTP or the
 *   scheme was written with uppercase letters;
 * - moving a pinned server to HTTP is always a change.
 *
 * Introducing HTTPS on a server that never had a pin records a first pin and
 * does not require the certificate-change checkbox.
 */
internal fun serverAddressTlsFingerprintChanged(
    storedTlsFingerprintHex: String,
    newTlsFingerprintHex: String,
    currentServerUrl: String,
    newServerUrl: String,
): Boolean {
    val stored = normalizeTlsFingerprint(storedTlsFingerprintHex)
    val observed = normalizeTlsFingerprint(newTlsFingerprintHex)
    val newIsHttps = isHttpsServerUrl(newServerUrl)
    if (!newIsHttps) return stored != null
    if (observed == null) return true
    if (stored == null) {
        // A legacy HTTPS state without a recorded pin still needs an explicit
        // review when a certificate appears. An HTTP -> HTTPS move records a
        // first pin without the certificate-change checkbox.
        return isHttpsServerUrl(currentServerUrl)
    }
    // A stored pin can survive an older state whose URL is HTTP. Review it
    // rather than silently treating the address move as a first-use pin.
    if (!isHttpsServerUrl(currentServerUrl)) return true
    return stored != observed
}

/**
 * Applies a reviewed transport address to the active flat state and every
 * saved snapshot that belongs to the same active server identity.
 *
 * Snapshot keys are normalized to the canonical lowercase active id. Active
 * snapshots stored under a blank key or a differently-cased active key are
 * merged into that one entry so a later server switch cannot restore the old
 * address. Other saved servers are copied unchanged.
 *
 * This transform also repairs a stale non-blank legacy key if called directly;
 * the repository's candidate check rejects that ambiguous case before apply.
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
    val activeIds = listOf(serverIdHex, activeServerId)
        .map { it.trim() }
        .filter { it.isNotBlank() }
    fun belongsToActiveServer(key: String, snapshot: PersistedServerState): Boolean {
        val savedKey = key.trim()
        val savedId = snapshot.serverIdHex.trim()
        return activeIds.any { activeId ->
            savedKey.equals(activeId, ignoreCase = true) ||
                savedId.equals(activeId, ignoreCase = true)
        }
    }

    val canonicalActiveId = activeServerId.trim().ifBlank { serverIdHex.trim() }.lowercase()
    val activeEntries = serverStates.entries.filter { (key, snapshot) ->
        belongsToActiveServer(key, snapshot)
    }
    val preferredActive = activeEntries.firstOrNull { (key, _) ->
        key.trim().equals(canonicalActiveId, ignoreCase = true)
    } ?: activeEntries.firstOrNull()
    val baseSnapshot = preferredActive?.value ?: PersistedServerState(
        serverIdHex = serverIdHex,
        serverUrl = serverUrl,
        serverFingerprintHex = serverFingerprintHex,
    )
    val updatedActiveSnapshot = baseSnapshot.copy(
        serverUrl = newServerUrl,
        serverName = newServerName,
        serverIdHex = baseSnapshot.serverIdHex.ifBlank { canonicalActiveId },
        tlsFingerprintHex = newTlsFingerprintHex,
        // Keeping the same certificate keeps its original provenance. A new
        // certificate, or the first pin on an HTTP -> HTTPS move, is recorded
        // as accepted through the address-change review.
        tlsPinSource = tlsPinSourceAfterRecording(
            previousFingerprint = baseSnapshot.tlsFingerprintHex,
            newFingerprint = newTlsFingerprintHex,
            previousSource = baseSnapshot.tlsPinSource,
            recordedSource = TlsPinSource.ADDRESS_CHANGE,
        ),
        inviteLinksMayBeStale = true,
    )
    val mergedSnapshots = buildMap {
        serverStates.forEach { (key, snapshot) ->
            if (!belongsToActiveServer(key, snapshot)) {
                put(key, snapshot)
            }
        }
        val activeKey = canonicalActiveId.ifBlank { preferredActive?.key.orEmpty() }
        if (activeKey.isNotBlank()) {
            put(activeKey, updatedActiveSnapshot)
        }
    }
    return copy(
        serverUrl = newServerUrl,
        serverName = newServerName,
        tlsFingerprintHex = newTlsFingerprintHex,
        tlsPinSource = tlsPinSourceAfterRecording(
            previousFingerprint = tlsFingerprintHex,
            newFingerprint = newTlsFingerprintHex,
            previousSource = tlsPinSource,
            recordedSource = TlsPinSource.ADDRESS_CHANGE,
        ),
        serverStates = mergedSnapshots,
        inviteLinksMayBeStale = true,
    )
}

/**
 * True only when a fresh preview still matches the exact address, server
 * identity, and certificate the person reviewed. Plain HTTP has no
 * authenticated identity or certificate, so it cannot satisfy a review.
 */
internal fun serverAddressReviewMatches(
    preview: ServerAddressPreview,
    expectedServerUrl: String,
    expectedServerIdHex: String,
    expectedTlsFingerprintHex: String,
): Boolean {
    if (preview.plainHttp) return false
    val reviewedUrl = runCatching { normalizeServerUrl(expectedServerUrl) }.getOrNull()
        ?: return false
    val previewUrl = runCatching { normalizeServerUrl(preview.serverUrl) }.getOrNull()
        ?: return false
    if (reviewedUrl != previewUrl) return false
    if (!preview.serverIdHex.equals(expectedServerIdHex.trim(), ignoreCase = true)) return false
    return tlsFingerprintsMatch(preview.tlsFingerprintHex, expectedTlsFingerprintHex)
}

/**
 * True when applying the reviewed values would write exactly the address,
 * server identity, and certificate already saved. Used to make a repeated
 * apply to the current address succeed as a no-op instead of the preview's
 * same-address rejection. HTTP is excluded because the address-change flow
 * does not support it.
 */
internal fun serverAddressChangeIsNoOp(
    currentServerUrl: String,
    currentServerIdHex: String,
    currentTlsFingerprintHex: String,
    expectedServerUrl: String,
    expectedServerIdHex: String,
    expectedTlsFingerprintHex: String,
): Boolean {
    if (!isHttpsServerUrl(currentServerUrl) || !isHttpsServerUrl(expectedServerUrl)) return false
    val currentId = currentServerIdHex.trim()
    if (currentId.isBlank() || !currentId.equals(expectedServerIdHex.trim(), ignoreCase = true)) {
        return false
    }
    val currentUrl = runCatching { normalizeServerUrl(currentServerUrl) }.getOrNull() ?: return false
    val expectedUrl = runCatching { normalizeServerUrl(expectedServerUrl) }.getOrNull()
        ?: return false
    if (currentUrl != expectedUrl) return false
    return tlsFingerprintsMatch(currentTlsFingerprintHex, expectedTlsFingerprintHex)
}

/** Old relay credentials used for a best-effort push unregister after a move. */
internal data class PushRegistrationCleanupTarget(
    val serverUrl: String,
    val tlsFingerprintHex: String,
    val token: String,
)

/**
 * Selects the old relay endpoint to unregister after an address change.
 *
 * Cleanup is opportunistic: a blank token or address never becomes a network
 * request, and the caller ignores failures so an offline old relay cannot block
 * or undo the address change.
 */
internal fun pushRegistrationCleanupTarget(
    serverUrl: String?,
    tlsFingerprintHex: String?,
    token: String?,
): PushRegistrationCleanupTarget? {
    val url = serverUrl?.trim().orEmpty()
    val accessToken = token?.trim().orEmpty()
    if (url.isBlank() || accessToken.isBlank()) return null
    return PushRegistrationCleanupTarget(
        serverUrl = url,
        tlsFingerprintHex = tlsFingerprintHex?.trim().orEmpty(),
        token = accessToken,
    )
}
