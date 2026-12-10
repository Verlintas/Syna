package dev.syna.servergui.core

/** ANSI escape handling for the Rust server's tracing output. */
object Ansi {
    private val csiEscape = Regex("""\u001B\[[0-?]*[ -/]*[@-~]""")

    fun strip(text: String): String = csiEscape.replace(text, "")
}

/**
 * Redaction for everything the GUI keeps in memory or shows on screen.
 *
 * Two classes of secret reach the GUI:
 *
 * - **Pairing codes.** The setup code and invite codes are one-time secrets
 *   printed by the relay. They are shown in the Pairing card but must not sit
 *   in the log panel or a copied log.
 * - **Operator secrets.** A backup passphrase, a bearer token, or a key file
 *   path can appear in a child process error or in a diagnostic line. The GUI
 *   never stores the secret itself (see [AppConfig] and `docs/server-gui.md`),
 *   but it still redacts anything that looks like one.
 *
 * Redaction is best-effort: it is a defence in depth, not the only control.
 * Secrets are never written to the config file, are not passed through the
 * log buffer in the clear, and a passphrase is only ever read from a file.
 */
object SecretRedaction {
    private val setupCode = Regex("""^(\s*)Setup code:.*$""")
    private val setupLink = Regex("""^(\s*)Setup link:.*$""")
    private val inviteCode = Regex("""^(\s*)Invite code:(?!\s*already used\b).*$""")
    private val passphraseValue = Regex(
        """(?i)(passphrase|password|secret)(\s*[=:]\s*)(\S.*)$""",
    )
    private val passphraseFile = Regex("""(?i)(SYNA_BACKUP_PASSPHRASE_FILE\s*=\s*)\S+""")
    private val bearer = Regex("""(?i)(bearer\s+)[A-Za-z0-9._\-+/=]{8,}""")
    private val tokenValue = Regex("""(?i)\b(token|authorization)\b(\s*[=:]\s*)\S+""")
    private val privateKeyBlock = Regex(
        """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----""",
    )

    /** Redacts pairing codes and every secret-shaped value in one line. */
    fun redact(line: String): String {
        val clean = Ansi.strip(line)
        return clean
            .replace(setupCode) { "${it.groupValues[1]}Setup code: <hidden; see Pairing>" }
            .replace(setupLink) { "${it.groupValues[1]}Setup link: <hidden; see Pairing>" }
            .replace(inviteCode) { "${it.groupValues[1]}Invite code: <hidden; see Pairing>" }
            .replace(privateKeyBlock) { "<hidden private key>" }
            .replace(passphraseFile) { "${it.groupValues[1]}<hidden>" }
            .replace(bearer) { "${it.groupValues[1]}<hidden>" }
            .replace(tokenValue) { "${it.groupValues[1]}${it.groupValues[2]}<hidden>" }
            .replace(passphraseValue) {
                "${it.groupValues[1]}${it.groupValues[2]}<hidden>"
            }
    }

    /**
     * Redacts pairing codes only. Kept for callers that already handle other
     * secrets and for the existing tests.
     */
    fun redactPairingCodes(line: String): String {
        val clean = Ansi.strip(line)
        return clean
            .replace(setupCode) { "${it.groupValues[1]}Setup code: <hidden; see Pairing>" }
            .replace(setupLink) { "${it.groupValues[1]}Setup link: <hidden; see Pairing>" }
            .replace(inviteCode) { "${it.groupValues[1]}Invite code: <hidden; see Pairing>" }
    }
}

object CodeFormatting {
    /** Display-only grouping. The raw code is what Copy places on the clipboard. */
    fun forDisplay(code: String): String =
        code.chunked(5).filter { it.isNotEmpty() }.joinToString(" ")

    fun masked(code: String): String = forDisplay("•".repeat(code.length))
}