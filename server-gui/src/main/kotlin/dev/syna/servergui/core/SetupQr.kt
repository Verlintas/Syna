package dev.syna.servergui.core

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Builds the `syna://setup` payload shown as a QR code. */
fun buildSetupQrPayload(
    baseUrl: String,
    code: String,
    setupMode: Boolean,
    tlsFingerprint: String?,
): String? {
    val base = baseUrl.trim().trimEnd('/')
    val uri = runCatching { URI(base) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null
    if (uri.rawUserInfo != null || uri.host.isNullOrBlank()) return null
    if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return null
    if (uri.rawQuery != null || uri.rawFragment != null) return null
    if (code.isBlank()) return null
    val encodedUrl = encode(base)
    val mode = if (setupMode) "setup" else "invite"
    val fingerprint = tlsFingerprint
        ?.trim()
        ?.lowercase()
        ?.takeIf {
            scheme == "https" &&
                it.length == 64 &&
                it.all { char -> char.isDigit() || char in 'a'..'f' }
        }
    return buildString {
        append("syna://setup?url=").append(encodedUrl)
        append("&code=").append(encode(code.trim()))
        append("&mode=").append(mode)
        if (fingerprint != null) append("&fp=").append(fingerprint)
    }
}

private fun encode(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
