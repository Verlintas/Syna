package com.syna.app

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.syna.app.data.NavigationIntentTrust
import com.syna.app.data.Phase
import com.syna.app.data.UiSnapshot

/**
 * Mirrors the active server's recent conversations into Android's dynamic
 * shortcuts. Android owns the stored shortcuts; this app persists nothing
 * extra and always replaces the whole dynamic set so stale chats disappear.
 */
object LauncherShortcutPublisher {
    fun update(context: Context, snapshot: UiSnapshot) {
        // LOADING keeps the previous set visible while encrypted state opens.
        when (snapshot.phase) {
            Phase.LOADING -> return
            Phase.READY -> updateReady(context, snapshot)
            Phase.ONBOARDING, Phase.FATAL -> removeDynamic(context)
        }
    }

    private fun updateReady(context: Context, snapshot: UiSnapshot) {
        val conversations = recentShortcutConversations(snapshot)
        if (conversations.isEmpty()) {
            removeDynamic(context)
            return
        }
        val maximum = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
        val limit = minOf(MAX_DYNAMIC_SHORTCUTS, maximum)
        if (limit <= 0) {
            removeDynamic(context)
            return
        }
        val appContext = context.applicationContext ?: context
        val shortcuts = conversations.take(limit).map { conversation ->
            ShortcutInfoCompat.Builder(appContext, conversation.shortcutId)
                .setShortLabel(conversation.label)
                .setLongLabel(conversation.label)
                .setIcon(IconCompat.createWithResource(appContext, R.mipmap.ic_launcher))
                .setIntent(openChatIntent(appContext, conversation))
                .build()
        }
        // Shortcut support is optional and can be rejected by a restricted
        // profile or launcher; a failure must never break the chat UI.
        runCatching {
            ShortcutManagerCompat.setDynamicShortcuts(appContext, shortcuts)
        }
    }

    fun removeDynamic(context: Context) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ShortcutManagerCompat.removeAllDynamicShortcuts(appContext)
        }
    }

    /** Lets the launcher rank shortcuts that the user actually opens. */
    fun reportUsed(context: Context, target: ShortcutOpenTarget) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ShortcutManagerCompat.reportShortcutUsed(
                appContext,
                shortcutIdFor(target.serverIdHex, target.peerIdHex),
            )
        }
    }

    private fun openChatIntent(context: Context, conversation: ShortcutConversation): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = ShortcutContract.ACTION_OPEN_CHAT
            putExtra(ShortcutContract.EXTRA_SERVER_ID, conversation.serverIdHex)
            putExtra(ShortcutContract.EXTRA_PEER_ID, conversation.peerIdHex)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            NavigationIntentTrust.append(context, this)
        }
}
