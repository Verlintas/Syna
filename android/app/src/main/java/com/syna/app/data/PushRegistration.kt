package com.syna.app.data

import java.net.InetAddress
import java.net.Inet4Address
import java.net.Inet6Address
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Maximum length of a UnifiedPush endpoint capability URL. */
const val MAX_UNIFIED_PUSH_ENDPOINT_LENGTH = 2048

/** Notification transport currently available to the app. */
enum class PushRegistrationPhase {
    STARTING,
    UNAVAILABLE,
    REGISTERING,
    ACTIVE,
    FAILED,
}

/**
 * User-visible UnifiedPush registration state.
 *
 * The endpoint URL itself is capability material and deliberately never enters
 * this state object, logs, or the UI.
 */
data class PushRegistrationState(
    val phase: PushRegistrationPhase = PushRegistrationPhase.STARTING,
    val distributor: String? = null,
    val detail: String? = null,
) {
    /** Settings-sheet status line. WebSocket/REST remains active in every case. */
    val settingsMessage: String
        get() = when (phase) {
            PushRegistrationPhase.ACTIVE -> {
                val name = distributor
                    ?.substringAfterLast('.')
                    ?.takeIf { it.isNotBlank() }
                    ?.replaceFirstChar { it.uppercase() }
                if (name == null) {
                    "Push notifications active via UnifiedPush"
                } else {
                    "Push notifications active via $name"
                }
            }
            PushRegistrationPhase.STARTING,
            PushRegistrationPhase.REGISTERING,
            -> "Registering push notifications…"
            PushRegistrationPhase.UNAVAILABLE,
            PushRegistrationPhase.FAILED,
            -> "Push unavailable — foreground service in use"
        }

    /** True while the app must keep polling/WebSocket delivery running. */
    val usesForegroundFallback: Boolean
        get() = phase != PushRegistrationPhase.ACTIVE
}

/**
 * Process-wide status store read by Settings and updated by the registration
 * coordinator, repository, and push service callbacks.
 */
object PushRegistrationStatus {
    private val mutable = MutableStateFlow(PushRegistrationState())
    val state: StateFlow<PushRegistrationState> = mutable.asStateFlow()

    fun markRegistering(distributor: String?) {
        mutable.value = PushRegistrationState(
            phase = PushRegistrationPhase.REGISTERING,
            distributor = distributor ?: mutable.value.distributor,
        )
    }

    fun markActive() {
        mutable.value = mutable.value.copy(
            phase = PushRegistrationPhase.ACTIVE,
            detail = null,
        )
    }

    fun markUnavailable(detail: String? = null) {
        mutable.value = PushRegistrationState(
            phase = PushRegistrationPhase.UNAVAILABLE,
            distributor = mutable.value.distributor,
            detail = detail,
        )
    }

    fun markFailed(detail: String? = null) {
        mutable.value = PushRegistrationState(
            phase = PushRegistrationPhase.FAILED,
            distributor = mutable.value.distributor,
            detail = detail,
        )
    }

    fun reset() {
        mutable.value = PushRegistrationState()
    }
}

/**
 * Validates a UnifiedPush endpoint before it is sent to the relay.
 *
 * Returns the canonical HTTPS URL, or null for anything unsafe. This mirrors
 * the server's SSRF rules as a defensive client check; the relay remains the
 * authority. DNS rebinding cannot be detected without resolution-time checks.
 */
fun validateUnifiedPushEndpoint(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty() || value.length > MAX_UNIFIED_PUSH_ENDPOINT_LENGTH) return null
    val url = value.toHttpUrlOrNull() ?: return null
    if (url.scheme != "https") return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.fragment != null) return null
    if (url.host.isBlank()) return null
    if (isBlockedPushHost(url.host)) return null
    val canonical = url.toString()
    if (canonical.length > MAX_UNIFIED_PUSH_ENDPOINT_LENGTH) return null
    return canonical
}

private fun isBlockedPushHost(rawHost: String): Boolean {
    val host = rawHost.lowercase().trimEnd('.')
    if (host.isEmpty()) return true
    if (host == "localhost" ||
        host == "metadata" ||
        host == "metadata.google.internal" ||
        host == "metadata.goog" ||
        host == "instance-data"
    ) {
        return true
    }
    if (host.endsWith(".localhost") ||
        host.endsWith(".local") ||
        host.endsWith(".localdomain") ||
        host.endsWith(".lan") ||
        host.endsWith(".internal") ||
        host.endsWith(".home.arpa")
    ) {
        return true
    }
    parseIpv4(host)?.let { return !isPublicIpv4(it) }
    if (!host.contains(':')) return false
    return try {
        val address = InetAddress.getByName(host)
        !isPublicAddress(address)
    } catch (_: Exception) {
        true
    }
}

private fun parseIpv4(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val octets = IntArray(4)
    for ((index, part) in parts.withIndex()) {
        if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return null
        val value = part.toIntOrNull() ?: return null
        if (value !in 0..255) return null
        octets[index] = value
    }
    return octets
}

private fun isPublicIpv4(octets: IntArray): Boolean {
    val a = octets[0]
    val b = octets[1]
    val c = octets[2]
    if (a == 0 || a == 10 || a == 127 || a >= 224) return false
    if (a == 100 && b in 64..127) return false
    if (a == 169 && b == 254) return false
    if (a == 172 && b in 16..31) return false
    if (a == 192 && b == 0 && c in setOf(0, 2, 88)) return false
    if (a == 192 && b == 168) return false
    if (a == 198 && (b == 18 || b == 19)) return false
    if (a == 198 && b == 51 && c == 100) return false
    if (a == 203 && b == 0 && c == 113) return false
    return true
}

private fun isPublicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress ||
        address.isLoopbackAddress ||
        address.isLinkLocalAddress ||
        address.isSiteLocalAddress ||
        address.isMulticastAddress
    ) {
        return false
    }
    if (address is Inet4Address) {
        val bytes = address.address
        return isPublicIpv4(
            intArrayOf(
                bytes[0].toInt() and 0xff,
                bytes[1].toInt() and 0xff,
                bytes[2].toInt() and 0xff,
                bytes[3].toInt() and 0xff,
            ),
        )
    }
    if (address !is Inet6Address) return false
    val bytes = address.address
    if (bytes.size != 16) return false
    if (bytes.take(10).all { it == 0.toByte() } &&
        bytes[10] == 0xff.toByte() &&
        bytes[11] == 0xff.toByte()
    ) {
        return isPublicIpv4(
            intArrayOf(
                bytes[12].toInt() and 0xff,
                bytes[13].toInt() and 0xff,
                bytes[14].toInt() and 0xff,
                bytes[15].toInt() and 0xff,
            ),
        )
    }
    if (bytes.take(6).all { it == 0.toByte() }) return false
    val first = (bytes[0].toInt() and 0xff) shl 8 or (bytes[1].toInt() and 0xff)
    if (first and 0xfe00 == 0xfc00) return false
    if (first and 0xffc0 == 0xfe80) return false
    if (first and 0xffc0 == 0xfec0) return false
    if (first == 0x2001 &&
        bytes[2] == 0x0d.toByte() &&
        bytes[3] == 0xb8.toByte()
    ) {
        return false
    }
    if (first == 0x2001 && bytes[2] == 0.toByte() && bytes[3] == 0.toByte()) return false
    if (first == 0x2002) return false
    if (first == 0x0064 &&
        bytes[2] == 0xff.toByte() &&
        bytes[3] == 0x9b.toByte()
    ) {
        return isPublicIpv4(
            intArrayOf(
                bytes[12].toInt() and 0xff,
                bytes[13].toInt() and 0xff,
                bytes[14].toInt() and 0xff,
                bytes[15].toInt() and 0xff,
            ),
        )
    }
    return true
}
