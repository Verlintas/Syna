package com.syna.app.security

import android.content.Context

/**
 * Settings → Security diagnostics (CLI-01, CLI-04, CLI-11).
 *
 * Read-only facts: the protection level of the at-rest keys, the advisory
 * device-posture findings, and the Android patch level. The row never gates
 * onboarding, identity creation or sending; a software-backed key is a warning,
 * not a lockout.
 */
data class SecurityDiagnosticsUi(
    val keyProtection: String = "",
    val keySecurityLevel: KeySecurityLevel = KeySecurityLevel.UNKNOWN,
    val postureSummary: String = "Not checked",
    val postureWarnings: List<String> = emptyList(),
    val securityPatch: String = "",
    val patchBelowFloor: Boolean = false,
    /** Human-readable minimum patch floor for the detail text. */
    val patchFloor: String = MIN_SECURITY_PATCH,
    /**
     * Syna is unaudited; the diagnostic row says so rather than implying an
     * external review that has not happened.
     */
    val unaudited: Boolean = true,
    /**
     * True only when the local message table has been migrated to the v4
     * blind-index layout. The settings row must not claim it for a legacy
     * database or an incomplete migration.
     */
    val localIndexBlindIndexed: Boolean = false,
    /**
     * True when this relay's identity/hello is dual-signed (PQ-05). False means
     * the relay is classical-only. It says nothing about the E2EE payload or the
     * session suite; the summary must not imply post-quantum message protection.
     * Null means "no relay configured", so the row stays silent.
     */
    val relayPqSigned: Boolean? = null,
    /**
     * Envelope suites of the live 1:1 sessions (1 classic, 2 PQXDH). A suite-2
     * session means the handshake used ML-KEM-768; it says nothing about
     * post-quantum forward secrecy after establishment.
     */
    val sessionSuites: List<Int> = emptyList(),
) {
    val hardwareBacked: Boolean get() = keySecurityLevel.hardwareBacked

    /** Protection summary; falls back to the level when no explicit string was set. */
    private val protectionText: String
        get() = keyProtection.ifBlank { keySecurityLevel.encryptionSummary }

    /** One-line subtitle for the settings row. */
    fun summary(): String = buildString {
        append("Encryption: ")
        append(protectionText)
        val warnings = postureWarnings.size
        if (warnings > 0) {
            append(" · ")
            append(if (warnings == 1) "1 posture warning" else "$warnings posture warnings")
        }
        if (patchBelowFloor) append(" · old security patch")
        if (localIndexBlindIndexed) append(" · local index: blind-indexed")
        relayPqSigned?.let { signed ->
            append(if (signed) " · relay identity: PQ-signed" else " · relay identity: classical only")
        }
        if (sessionSuites.isNotEmpty()) {
            append(" · session: ")
            append(if (sessionSuites.any { it == 2 }) "PQXDH (suite 2)" else "classic")
        }
    }
}

object SecurityDiagnostics {
    /**
     * Builds the diagnostic row. [attachmentLevel] is optional because the
     * attachment store is created lazily; a missing value only narrows the
     * summary to the state keys.
     */
    fun read(
        context: Context,
        stateKeyLevels: Collection<KeySecurityLevel>,
        attachmentLevel: KeySecurityLevel? = null,
        localIndexBlindIndexed: Boolean = false,
        relayPqSigned: Boolean? = null,
        sessionSuites: List<Int> = emptyList(),
    ): SecurityDiagnosticsUi {
        val levels = stateKeyLevels.toMutableList()
        attachmentLevel?.let(levels::add)
        val worst = levels.minByOrNull { rank(it) } ?: KeySecurityLevel.UNKNOWN
        val posture = runCatching { DevicePostureReader.read(context) }
            .getOrDefault(DevicePostureReport(emptyList(), null, false))
        return SecurityDiagnosticsUi(
            keyProtection = summarizeKeyLevels(levels),
            keySecurityLevel = worst,
            postureSummary = posture.summary(),
            postureWarnings = posture.findings
                .filter { it.severity == PostureFinding.Severity.WARNING }
                .map { it.title },
            securityPatch = android.os.Build.VERSION.SECURITY_PATCH.orEmpty(),
            patchBelowFloor = posture.patchBelowFloor,
            localIndexBlindIndexed = localIndexBlindIndexed,
            relayPqSigned = relayPqSigned,
            sessionSuites = sessionSuites,
        )
    }

    private fun rank(level: KeySecurityLevel): Int = when (level) {
        KeySecurityLevel.STRONGBOX -> 3
        KeySecurityLevel.TEE -> 2
        KeySecurityLevel.SOFTWARE -> 1
        KeySecurityLevel.UNKNOWN -> 0
    }
}
