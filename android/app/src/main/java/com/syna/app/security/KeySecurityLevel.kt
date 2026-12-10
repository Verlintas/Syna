package com.syna.app.security

/**
 * Hardware protection level of an Android Keystore key.
 *
 * The integer values mirror `android.security.keystore.KeyProperties`
 * `SECURITY_LEVEL_*` (API 31+) without importing the platform class, so the
 * classification stays unit-testable on a plain JVM.
 */
enum class KeySecurityLevel(
    val label: String,
    val hardwareBacked: Boolean,
) {
    STRONGBOX("StrongBox", true),
    TEE("TEE", true),
    SOFTWARE("software-backed", false),
    UNKNOWN("unknown", false),
    ;

    /** Short value for a Settings diagnostic row. */
    val encryptionSummary: String
        get() = when (this) {
            STRONGBOX -> "Hardware-backed (StrongBox)"
            TEE -> "Hardware-backed (TEE)"
            SOFTWARE -> "Software-backed"
            UNKNOWN -> "Not available"
        }

    companion object {
        const val LEVEL_SOFTWARE = 0
        const val LEVEL_TRUSTED_ENVIRONMENT = 1
        const val LEVEL_STRONGBOX = 2
        const val LEVEL_NONE = -1

        /** Maps `KeyInfo.getSecurityLevel()` (API 31+) to a level. */
        fun fromSecurityLevel(level: Int): KeySecurityLevel = when (level) {
            LEVEL_STRONGBOX -> STRONGBOX
            LEVEL_TRUSTED_ENVIRONMENT -> TEE
            LEVEL_SOFTWARE -> SOFTWARE
            else -> UNKNOWN
        }

        /**
         * Maps the legacy `KeyInfo.isInsideSecureHardware()` flag used below
         * API 31. It cannot distinguish TEE from StrongBox, so true means TEE.
         */
        fun fromSecureHardwareFlag(isInsideSecureHardware: Boolean): KeySecurityLevel =
            if (isInsideSecureHardware) TEE else SOFTWARE
    }
}

/**
 * One-line Settings summary for a set of key protection levels.
 *
 * A mixed set reports the weakest level, because that is the protection the
 * state actually has: one software-backed key is enough to weaken the row.
 */
fun summarizeKeyLevels(levels: Collection<KeySecurityLevel>): String {
    if (levels.isEmpty()) return KeySecurityLevel.UNKNOWN.encryptionSummary
    val weakest = levels.minByOrNull { strength(it) } ?: KeySecurityLevel.UNKNOWN
    return weakest.encryptionSummary
}

private fun strength(level: KeySecurityLevel): Int = when (level) {
    KeySecurityLevel.STRONGBOX -> 3
    KeySecurityLevel.TEE -> 2
    KeySecurityLevel.SOFTWARE -> 1
    KeySecurityLevel.UNKNOWN -> 0
}
