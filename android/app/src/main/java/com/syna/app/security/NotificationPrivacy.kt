package com.syna.app.security

/**
 * Pure notification content policy (CLI-05).
 *
 * Syna notifications never carry message text. They can still show a sender or
 * conversation name unless the user hides details, and the app lock must hide
 * everything while Syna is locked. This object decides the visible content and
 * the redacted public version (what a lock screen/connected device may see)
 * without touching the NotificationCompat builder.
 *
 * Message notifications are always `VISIBILITY_PRIVATE` with a redacted public
 * version rather than `VISIBILITY_SECRET`: a private notification still appears
 * on the lock screen, but the system replaces it with [NotificationPlan.publicTitle]
 * / [NotificationPlan.publicText]. The content itself is never message text.
 *
 * @param appLockArmed the app-lock preference is on, so the service treats the
 *   app as locked and suppresses sender names, avatars and actions.
 */
object NotificationPrivacy {
    const val REDACTED_APP_NAME = "Syna"
    const val GENERIC_SINGLE = "New message"
    private const val GENERIC_MULTIPLE = "%d new messages"

    data class NotificationPlan(
        val title: String,
        val text: String,
        /** Public version shown on a locked screen; always redacted. */
        val publicTitle: String,
        val publicText: String,
        /** True when sender/conversation/server details are suppressed. */
        val redacted: Boolean,
        /** Actions (reply/mark read/archive) may be offered. */
        val actionsAllowed: Boolean,
    )

    fun plan(
        displayName: String,
        newMessageCount: Int,
        serverName: String,
        hideDetails: Boolean,
        appLockArmed: Boolean,
    ): NotificationPlan {
        val redact = hideDetails || appLockArmed
        val title = if (redact) REDACTED_APP_NAME else displayName
        val text = when {
            redact && newMessageCount > 1 -> GENERIC_MULTIPLE.format(newMessageCount)
            redact -> GENERIC_SINGLE
            newMessageCount > 1 -> "$newMessageCount new messages on $serverName"
            else -> "New message on $serverName"
        }
        return NotificationPlan(
            title = title,
            text = text,
            publicTitle = REDACTED_APP_NAME,
            publicText = if (newMessageCount > 1) {
                GENERIC_MULTIPLE.format(newMessageCount)
            } else {
                GENERIC_SINGLE
            },
            redacted = redact,
            actionsAllowed = !redact,
        )
    }

    /**
     * Group summary content is already aggregated metadata; a locked app must
     * not show conversation names in the summary either.
     */
    fun shouldHideSummaryDetails(hideDetails: Boolean, appLockArmed: Boolean): Boolean =
        hideDetails || appLockArmed
}
