package com.syna.app.data

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** A parsed `syna://group` invite link. */
data class GroupInviteLink(
    val serverUrl: String,
    val groupIdHex: String,
    val code: String,
    val tlsFingerprint: String? = null,
    /** Owner committed by the inviter's signed group state, when available. */
    val ownerIdHex: String? = null,
)

/** One group invite entry: either a full link or a bare 10-character code. */
sealed interface GroupInviteEntry {
    data class Link(val link: GroupInviteLink) : GroupInviteEntry
    data class Code(val code: String) : GroupInviteEntry
}

/** Crockford base32 alphabet used by Syna invite codes. */
private const val GROUP_INVITE_ALPHABET = "0123456789abcdefghjkmnpqrstvwxyz"

/** Server-authoritative bounds for a group invite link. */
object GroupInviteOptions {
    const val MIN_USES = 1
    const val MAX_USES = 100
    const val DEFAULT_USES = 1
    const val MIN_TTL_DAYS = 1
    const val MAX_TTL_DAYS = 30
    const val DEFAULT_TTL_DAYS = 7

    val TTL_DAYS = listOf(1, 7, 30)
    val USE_COUNTS = listOf(1, 5, 10, 25)

    /** Clamps a requested use count into the server's 1..100 range. */
    fun normalizeUses(value: Int): Int = value.coerceIn(MIN_USES, MAX_USES)

    /** Converts a selected lifetime in days to milliseconds, bounded to 30 days. */
    fun ttlMs(days: Int): Long =
        days.coerceIn(MIN_TTL_DAYS, MAX_TTL_DAYS).toLong() * 24L * 60L * 60L * 1_000L
}

/**
 * Parses `syna://group?v=1&h=<urlencoded-base-url>&fp=<sha256>&o=<32hex>&gid=<32hex>&c=<code>`.
 *
 * The parser is deliberately strict: the version, group ID, code, optional
 * TLS fingerprint, and optional owner ID must have their exact documented
 * shapes. The link's server
 * URL is only ever compared with the already connected server in
 * [validateGroupInviteForServer]; it is never used to switch servers or to
 * bypass the stored TLS pin.
 */
fun parseGroupInviteLink(raw: String): GroupInviteLink? {
    val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
    if (!uri.scheme.equals("syna", ignoreCase = true) ||
        !uri.host.equals("group", ignoreCase = true)
    ) {
        return null
    }
    val params = parseGroupQuery(uri.rawQuery ?: return null) ?: return null
    if (params["v"] != "1") return null
    val serverUrl = params["h"]?.trim().orEmpty()
    val serverScheme = serverUrl.substringBefore("://", "").lowercase()
    if (serverUrl.isEmpty() || (serverScheme != "https" && serverScheme != "http")) {
        return null
    }
    val groupId = params["gid"]?.trim()?.lowercase().orEmpty()
    if (!isLowerHex(groupId, 32)) return null
    val code = parseGroupInviteCode(params["c"].orEmpty()) ?: return null
    val rawFingerprint = params["fp"]?.trim().orEmpty()
    val fingerprint = if (rawFingerprint.isEmpty()) {
        null
    } else {
        val normalized = rawFingerprint.lowercase()
        if (!isLowerHex(normalized, 64)) return null
        normalized
    }
    val rawOwner = params["o"]?.trim().orEmpty()
    val ownerId = if (rawOwner.isEmpty()) {
        null
    } else {
        val normalized = rawOwner.lowercase()
        if (!isLowerHex(normalized, 32)) return null
        normalized
    }
    return GroupInviteLink(
        serverUrl = serverUrl,
        groupIdHex = groupId,
        code = code,
        tlsFingerprint = fingerprint,
        ownerIdHex = ownerId,
    )
}

/**
 * Parses a pasted invite entry.
 *
 * A `syna://` value must be a valid group link. Any http(s) URL or other URI is
 * rejected rather than being mistaken for a code. A bare code is normalized to
 * lowercase and must be exactly 10 Crockford characters, optionally grouped as
 * `XXXXX-XXXXX`.
 */
fun parseGroupInviteEntry(raw: String): GroupInviteEntry? {
    val value = raw.trim()
    if (value.isEmpty()) return null
    if (value.startsWith("syna:", ignoreCase = true)) {
        return parseGroupInviteLink(value)?.let(GroupInviteEntry::Link)
    }
    if (value.contains("://")) return null
    return parseGroupInviteCode(value)?.let(GroupInviteEntry::Code)
}

/** Parses a bare 10-character Crockford group invite code. */
fun parseGroupInviteCode(raw: String): String? {
    val normalized = raw.trim()
        .lowercase()
        .filter { it != '-' }
    if (normalized.length != 10) return null
    if (!normalized.all { it in GROUP_INVITE_ALPHABET }) return null
    return normalized
}

/**
 * Verifies a link against the currently connected relay before redemption.
 *
 * Returns a user-facing error, or null when the link may be redeemed. The
 * server URL must equal the connected server and any link fingerprint must
 * equal the stored TLS pin. A link is never allowed to select a different
 * server or replace the pin.
 */
fun validateGroupInviteForServer(
    link: GroupInviteLink,
    serverUrl: String,
    tlsFingerprintHex: String,
): String? {
    val linkServer = runCatching { normalizeServerUrl(link.serverUrl) }.getOrNull()
        ?: return "That group invite has an invalid server address."
    val currentServer = runCatching { normalizeServerUrl(serverUrl) }.getOrNull()
        ?: return "Connect to a server before joining a group."
    if (linkServer != currentServer) {
        return "This invite is for a different server. Switch to that server first."
    }
    val linkFingerprint = link.tlsFingerprint ?: return null
    val currentFingerprint = normalizeTlsFingerprint(tlsFingerprintHex)
        ?: return "This invite pins a TLS fingerprint, but the current server has no pin."
    if (!linkFingerprint.equals(currentFingerprint, ignoreCase = true)) {
        return "This invite's TLS fingerprint does not match the connected server."
    }
    return null
}

/** Builds a `syna://group` link for sharing. */
fun buildGroupInviteLink(
    serverUrl: String,
    groupIdHex: String,
    code: String,
    tlsFingerprint: String? = null,
    ownerIdHex: String? = null,
): String {
    val normalizedGroupId = groupIdHex.trim().lowercase()
    require(isLowerHex(normalizedGroupId, 32)) { "Group ID must be 32 hexadecimal characters." }
    val normalizedCode = parseGroupInviteCode(code)
        ?: throw IllegalArgumentException("Group invite code must be 10 characters.")
    val query = buildList {
        add("v=1")
        add("h=${encodeGroupValue(serverUrl.trim().trimEnd('/'))}")
        tlsFingerprint?.trim()?.takeIf { it.isNotEmpty() }?.let {
            add("fp=${encodeGroupValue(it.lowercase())}")
        }
        ownerIdHex?.trim()?.lowercase()?.takeIf {
            isLowerHex(it, 32)
        }?.let { add("o=$it") }
        add("gid=$normalizedGroupId")
        add("c=$normalizedCode")
    }
    return "syna://group?${query.joinToString("&")}"
}

/**
 * Maps a server join-request status to a short owner-facing label.
 */
fun groupJoinRequestStatusLabel(status: String): String = when (status.lowercase()) {
    "pending" -> "Waiting for approval"
    "approved" -> "Approved"
    "rejected" -> "Rejected"
    "expired" -> "Expired"
    else -> "Unknown"
}

/** True when the owner may still approve or reject this request. */
fun groupJoinRequestCanDecide(status: String): Boolean = status.equals("pending", ignoreCase = true)

private fun parseGroupQuery(rawQuery: String): Map<String, String>? {
    if (rawQuery.isBlank()) return null
    val params = linkedMapOf<String, String>()
    for (pair in rawQuery.split('&')) {
        if (pair.isEmpty()) continue
        val index = pair.indexOf('=')
        if (index <= 0) return null
        val key = decodeGroupValue(pair.substring(0, index)) ?: return null
        val value = decodeGroupValue(pair.substring(index + 1)) ?: return null
        if (params.containsKey(key)) return null
        params[key] = value
    }
    return params
}

private fun isLowerHex(value: String, length: Int): Boolean =
    value.length == length && value.all { it in '0'..'9' || it in 'a'..'f' }

private fun encodeGroupValue(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8.name())

private fun decodeGroupValue(value: String): String? =
    runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrNull()
