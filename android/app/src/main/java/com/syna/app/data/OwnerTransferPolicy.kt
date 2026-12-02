package com.syna.app.data

/**
 * Pure rules shared by the server-owner transfer dialog and repository.
 *
 * Server-owner transfer is the relay role only. It never changes group
 * ownership or group membership.
 */
object OwnerTransferPolicy {
    const val CONFIRMATION = "TRANSFER"

    private val HEX_SYNA_ID = Regex("^[0-9a-f]{32}$")

    /** Returns a user-facing error, or null when the normalized target is valid. */
    fun validateTarget(targetHex: String, selfHex: String): String? {
        if (!HEX_SYNA_ID.matches(targetHex)) {
            return "Enter a valid Syna ID."
        }
        if (targetHex.equals(selfHex, ignoreCase = true)) {
            return "You cannot transfer ownership to yourself."
        }
        return null
    }

    /** Typed confirmation is exact; callers may uppercase input while typing. */
    fun isConfirmed(value: String): Boolean = value.trim() == CONFIRMATION

    /** The caller is demoted immediately after a successful transfer. */
    fun roleAfterTransfer(): String = "member"

    /** Roles returned by `GET /v1/me` that this client understands. */
    fun isKnownRole(role: String): Boolean = role == "owner" || role == "member"
}
