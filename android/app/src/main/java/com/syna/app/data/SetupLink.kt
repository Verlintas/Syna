package com.syna.app.data

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** A scanned `syna://setup` link. */
data class SetupLink(
    val serverUrl: String,
    val code: String,
    val setupMode: Boolean,
    val tlsFingerprint: String?,
    val inviteId: String? = null,
)

/**
 * Parses `syna://setup?url=<url>&code=<code>&mode=setup|invite&fp=<sha256>`.
 *
 * Query values are URL-encoded. The fingerprint is optional; when present it is
 * pinned before the first HTTPS request.
 */
fun parseSetupLink(raw: String): SetupLink? {
    val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
    if (!uri.scheme.equals("syna", ignoreCase = true) ||
        !uri.host.equals("setup", ignoreCase = true)
    ) {
        return null
    }
    val params = (uri.rawQuery ?: return null)
        .split('&')
        .filter { it.contains('=') }
        .associate { pair ->
            val key = decode(pair.substringBefore('='))
            val value = decode(pair.substringAfter('='))
            key to value
        }
    val serverUrl = params["url"]?.trim().orEmpty()
    if (!serverUrl.startsWith("http://") && !serverUrl.startsWith("https://")) return null
    val code = params["code"]?.trim().orEmpty()
    if (code.length !in 6..64) return null
    val mode = params["mode"]?.lowercase() ?: "setup"
    if (mode != "setup" && mode != "invite") return null
    val rawFingerprint = params["fp"]?.trim()
    val fingerprint = if (rawFingerprint.isNullOrEmpty()) {
        null
    } else {
        if (rawFingerprint.length != 64 ||
            !rawFingerprint.all { char -> char.isDigit() || char.lowercaseChar() in 'a'..'f' }
        ) {
            return null
        }
        rawFingerprint.lowercase()
    }
    val inviteId = params["i"]?.trim()?.takeIf { value ->
        value.length == 32 && value.all { char -> char.isDigit() || char.lowercaseChar() in 'a'..'f' }
    }?.lowercase()
    return SetupLink(
        serverUrl = serverUrl,
        code = code,
        setupMode = mode == "setup",
        tlsFingerprint = fingerprint,
        inviteId = inviteId,
    )
}

/** Builds a `syna://setup` link for a setup or member invite. */
fun buildSetupLink(
    serverUrl: String,
    code: String,
    setupMode: Boolean,
    tlsFingerprint: String? = null,
    inviteId: String? = null,
): String {
    val query = buildList {
        add("url=${encode(serverUrl.trim().trimEnd('/'))}")
        add("code=${encode(code.trim())}")
        add("mode=${if (setupMode) "setup" else "invite"}")
        tlsFingerprint?.trim()?.takeIf { it.isNotEmpty() }?.let {
            add("fp=${encode(it.lowercase())}")
        }
        inviteId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            add("i=${encode(it.lowercase())}")
        }
    }
    return "syna://setup?${query.joinToString("&")}"
}

private fun encode(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8.name())

private fun decode(value: String): String =
    runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
