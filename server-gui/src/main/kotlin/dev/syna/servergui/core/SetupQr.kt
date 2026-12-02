package dev.syna.servergui.core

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
    if (!base.startsWith("http://") && !base.startsWith("https://")) return null
    if (code.isBlank()) return null
    val encodedUrl = encode(base)
    val mode = if (setupMode) "setup" else "invite"
    val fingerprint = tlsFingerprint
        ?.trim()
        ?.lowercase()
        ?.takeIf {
            base.startsWith("https://") &&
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
