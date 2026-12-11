package com.syna.app.data

/**
 * Pure PQ-08 key-exchange policy: the TLS group offer order and the
 * classical fallback. Deliberately free of Android and Conscrypt types so it
 * can be exercised on the JVM.
 *
 * Order matters: the hybrid group first so a hybrid-capable relay always
 * negotiates it, then X25519, then P-256. This mirrors the relay's
 * `KX_GROUP_ORDER` (`x25519mlkem768 > x25519 > secp256r1`).
 */
object PqTlsGroups {
    /** IANA group `X25519MLKEM768` (TLS 1.3 hybrid, 0x11ec). */
    const val HYBRID: String = "X25519MLKEM768"

    /** Classical fallback group, 0x001d. */
    const val CLASSICAL: String = "X25519"

    /** Classical fallback group, 0x0017. */
    const val P256: String = "P-256"

    /** Offer order, most preferred first. */
    val ORDER: List<String> = listOf(HYBRID, CLASSICAL, P256)

    /**
     * Groups to request from a provider. A provider that does not implement
     * the hybrid group would reject its name, so the caller asks for the
     * classical pair only in that case; the fallback is reported, never
     * silently presented as post-quantum.
     */
    fun namedGroups(hybridSupported: Boolean): Array<String> =
        if (hybridSupported) ORDER.toTypedArray() else classicalOnly()

    /** Classical groups in the same relative order as [ORDER]. */
    fun classicalOnly(): Array<String> = arrayOf(CLASSICAL, P256)

    /** True only for the hybrid group, case-insensitively. */
    fun isHybrid(name: String?): Boolean = name?.equals(HYBRID, ignoreCase = true) == true
}
