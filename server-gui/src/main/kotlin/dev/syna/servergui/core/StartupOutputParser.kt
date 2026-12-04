package dev.syna.servergui.core

/** Facts the Rust server prints to stdout during startup. */
data class StartupInfo(
    val databasePath: String? = null,
    val serverId: String? = null,
    val claimed: Boolean? = null,
    val setupCode: String? = null,
    val inviteCode: String? = null,
    val tlsCertificate: String? = null,
    val tlsFingerprint: String? = null,
    val inviteAlreadyUsed: Boolean = false,
    val listening: Boolean = false,
    val listenBind: String? = null,
) {
    fun withoutSecrets(): StartupInfo = copy(setupCode = null, inviteCode = null)
}

/**
 * Incremental parser for the stable startup lines printed by `syna-server`.
 * Tracing output is accepted after ANSI colors are stripped.
 */
class StartupOutputParser {
    var info: StartupInfo = StartupInfo()
        private set

    fun feed(rawLine: String): StartupInfo {
        val line = Ansi.strip(rawLine).trim()

        databaseLine.find(line)?.let {
            val value = it.groupValues[1].trim()
            if (value.isNotEmpty()) info = info.copy(databasePath = value)
        }
        serverIdLine.find(line)?.let {
            info = info.copy(serverId = it.groupValues[1])
        }
        tlsCertificateLine.find(line)?.let {
            info = info.copy(tlsCertificate = it.groupValues[1].trim())
        }
        tlsFingerprintLine.find(line)?.let {
            info = info.copy(tlsFingerprint = it.groupValues[1])
        }
        if (line == CLAIMED_LINE) {
            info = info.copy(claimed = true)
        }
        setupCodeLine.find(line)?.let {
            info = info.copy(claimed = false, setupCode = it.groupValues[1])
        }
        inviteUsedLine.find(line)?.let {
            info = info.copy(inviteAlreadyUsed = true, inviteCode = null)
        }
        inviteCodeLine.find(line)?.let {
            info = info.copy(inviteAlreadyUsed = false, inviteCode = it.groupValues[1])
        }
        // Anchor the message after an optional tracing prefix. A line that
        // merely quotes the phrase ("failed before Syna server listening") is
        // not a readiness signal.
        listeningLine.find(stripTracingPrefix(line))?.let {
            info = info.copy(listening = true, listenBind = it.groupValues[1].ifEmpty { null })
        }

        return info
    }

    fun snapshot(): StartupInfo = info

    private fun stripTracingPrefix(line: String): String {
        // 2026-11-29T19:46:56.939904Z  INFO syna_server: <message>
        val tracing = Regex("""^\S+\s+(?:TRACE|DEBUG|INFO|WARN|ERROR)\s+\S+:\s+""")
        return tracing.replaceFirst(line, "")
    }

    private companion object {
        const val CLAIMED_LINE = "Server is claimed by its owner."

        val databaseLine = Regex("""^Syna server database:\s+(.+)$""")
        val serverIdLine = Regex("""^Server ID:\s+([0-9a-fA-F]{32})$""")
        val tlsCertificateLine = Regex("""^TLS certificate:\s+(.+)$""")
        val tlsFingerprintLine = Regex("""^TLS fingerprint:\s+([0-9a-fA-F]{64})$""")
        val setupCodeLine = Regex("""^Setup code:\s+([0-9A-Za-z]{10})$""")
        val inviteUsedLine = Regex("""^Invite code:\s+already used$""")
        val inviteCodeLine = Regex("""^Invite code:\s+([0-9A-Za-z]{10})$""")
        val listeningLine = Regex("""^Syna server listening\b(?:.*?\s+bind=(\S+))?.*$""")
    }
}
