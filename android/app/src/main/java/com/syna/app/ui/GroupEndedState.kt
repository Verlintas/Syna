package com.syna.app.ui

import com.syna.app.data.StoredGroup

/** List-row preview for the terminal zero-member group state. */
internal const val GROUP_ENDED_LIST_PREVIEW = "Group ended — history only"

/** Group Info summary for the terminal zero-member group state. */
internal const val GROUP_ENDED_INFO_SUMMARY = "Group ended · no owner or members remain"

/**
 * Read-only banner shown below group history.
 *
 * The ended state is distinct from leaving an active group: no owner or
 * member remains, so no one can rename, add members, or send. History stays
 * visible and back navigation is unaffected.
 */
internal fun groupReadOnlyBanner(group: StoredGroup): String? = when {
    group.isEnded ->
        "Group ended. The last member left, so this group is read-only history. " +
            "No new messages or member changes are possible."
    group.left ->
        "You left this group. History stays on this device, but new messages are no " +
            "longer sent or received."
    else -> null
}
