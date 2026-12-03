package dev.syna.servergui.core

/** ANSI escape handling for the Rust server's tracing output. */
object Ansi {
    private val csiEscape = Regex("""\u001B\[[0-?]*[ -/]*[@-~]""")

    fun strip(text: String): String = csiEscape.replace(text, "")
}

/**
 * Pairing codes are one-time secrets read from stdout. They are shown in the
 * Pairing card but redacted from the in-memory log panel and copied logs.
 */
object SecretRedaction {
    private val setupCode = Regex("""^(\s*)Setup code:.*$""")
    private val setupLink = Regex("""^(\s*)Setup link:.*$""")
    private val inviteCode = Regex("""^(\s*)Invite code:(?!\s*already used\b).*$""")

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
