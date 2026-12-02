package com.syna.app.data

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val output = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xff
        output.append(digits[value ushr 4])
        output.append(digits[value and 0x0f])
    }
    return output.toString()
}

fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "Hex values must have an even length." }
    val output = ByteArray(length / 2)
    for (index in output.indices) {
        val high = Character.digit(this[index * 2], 16)
        val low = Character.digit(this[index * 2 + 1], 16)
        require(high >= 0 && low >= 0) { "Invalid hexadecimal value." }
        output[index] = ((high shl 4) or low).toByte()
    }
    return output
}

fun ByteArray.toBase64Url(): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(this)

fun String.base64UrlBytes(): ByteArray {
    val padded = this + "=".repeat((4 - length % 4) % 4)
    return Base64.getUrlDecoder().decode(padded)
}

fun secureRandomBytes(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }

fun ByteArray.sha256Bytes(): ByteArray = MessageDigest.getInstance("SHA-256").digest(this)

fun ByteArray.wipe() {
    fill(0)
}

fun String.shortHex(chars: Int = 8): String =
    if (length <= chars) this else take(chars)

fun initialsFor(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words.first().take(2).uppercase()
        else -> (words.first().first().toString() + words.last().first().toString()).uppercase()
    }
}
