package com.syna.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.syna.app.data.ActiveNotificationConversation
import com.syna.app.data.BoundedKeySet
import com.syna.app.data.DeliveryNotifications
import com.syna.app.data.MESSAGE_NOTIFICATION_ID_BASE
import com.syna.app.data.NOTIFICATION_STARTUP_GRACE_MS
import com.syna.app.data.NavigationIntentTrust
import com.syna.app.data.NotificationIdentityEpoch
import com.syna.app.data.NotificationSelection
import com.syna.app.data.NotificationServerState
import com.syna.app.data.NotificationSummaryContent
import com.syna.app.data.PersistedState
import com.syna.app.data.Phase
import com.syna.app.data.SynaRepository
import com.syna.app.security.NotificationPrivacy
import com.syna.app.ui.AppLockSession
import com.syna.app.data.activeConversationIdsFor
import com.syna.app.data.contactFor
import com.syna.app.data.displayNameFor
import com.syna.app.data.groupFor
import com.syna.app.data.isGroupConversation
import com.syna.app.data.notificationGroupKeyFor
import com.syna.app.data.notificationIdFor
import com.syna.app.data.notificationSummaryIdFor
import com.syna.app.data.planNotificationSummaries
import com.syna.app.data.selectNewIncoming
import com.syna.app.data.withServerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps the relay mailbox polled while the app is not visible.
 *
 * The notification deliberately contains no message text. Message notifications
 * show the sender name and cached server-visible avatar only; reading the
 * conversation requires opening the app.
 *
 * Each server owns one notification group: one alerting child per conversation
 * plus one silent InboxStyle summary. Summaries and children are reconciled
 * whenever a conversation is read, muted, removed or dismissed.
 */
class SynaDeliveryService : Service() {
    private lateinit var repository: SynaRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var notificationJob: Job? = null
    private var serviceStartedAtMs = 0L
    private var seenMessageKeys = BoundedKeySet()

    /** Per-server newest timestamp already considered, persisted across restarts. */
    private val seenHighWaterMsByServer = HashMap<String, Long>()

    /** Epoch of the dedupe cache currently loaded in this service process. */
    private var dedupeEpoch = NotificationIdentityEpoch.current()

    /** Children currently in the shade, keyed by their stable notification id. */
    private val activeMessageNotifications = LinkedHashMap<Int, ActiveMessageNotification>()

    /** Servers whose summary notification was posted and may need cancelling. */
    private val summaryServerIds = linkedSetOf<String>()

    /** Last posted summary content, so dismissed summaries are not resurrected. */
    private val postedSummaryContents = HashMap<Int, NotificationSummaryContent>()

    /** Serializes snapshot updates with notification-dismiss broadcasts. */
    private val notificationLock = Any()

    /** Replies waiting for the repository to finish restoring. */
    private val pendingReplyCount = AtomicInteger(0)

    /** Latest server snapshots, used to rebuild a summary after a dismissal. */
    private var lastNotificationServers: List<NotificationServerState> = emptyList()

    private var dismissReceiverRegistered = false
    private val dismissReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val serverId = intent?.getStringExtra(EXTRA_SERVER_ID)
                ?.takeIf { it.isNotBlank() }
                ?: return
            val conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID)
                ?.takeIf { it.isNotBlank() }
            scope.launch {
                synchronized(notificationLock) {
                    onNotificationDismissed(serverId, conversationId)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        serviceStartedAtMs = System.currentTimeMillis()
        loadDedupeState()
        repository = (application as SynaApplication).repository
        repository.start()
        repository.setServiceActive(true)
        createChannels()
        // Reconciliation maps are process-local. Drop any children/summaries
        // left by a previous service process so a read, muted, removed, or
        // privacy-changed conversation cannot leave a stale notification in
        // the shade.
        clearStaleMessageNotifications()
        ContextCompat.registerReceiver(
            this,
            dismissReceiver,
            IntentFilter(ACTION_DISMISS),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        dismissReceiverRegistered = true
        if (!startForegroundCompat(connectionNotification("Starting…"))) {
            // Android 15+ can exhaust the dataSync foreground-service budget.
            // Never crash the process (and the open UI) because a background
            // delivery window is unavailable; stop this service instead.
            stopSelf()
            return
        }
        notificationJob = scope.launch {
            repository.snapshot.collectLatest { snapshot ->
                if (snapshot.phase != Phase.READY || !snapshot.state.onboardingComplete) {
                    // LOADING means the repository is still restoring; a cold-
                    // start reply (or the normal foreground start) must wait for
                    // its first real phase. ONBOARDING/FATAL can stop as before,
                    // unless a reply is still finishing its failure notice.
                    if (snapshot.phase != Phase.LOADING && pendingReplyCount.get() == 0) {
                        stopSelf()
                    }
                    return@collectLatest
                }
                if (dedupeEpoch != NotificationIdentityEpoch.current()) {
                    resetDedupeAfterEpochChange()
                }
                val visuals = snapshot
                val hideDetails = visuals.state.settings.hideNotificationDetails
                val text = when {
                    !visuals.connected -> "Waiting for the relay"
                    hideDetails -> "Connected"
                    else -> "Connected · ${visuals.state.serverName.ifBlank { "Syna" }}"
                }
                notifyCompat(CONNECTION_ID, connectionNotification(text, hideDetails))

                val servers = notificationServersFor(visuals.state)
                val activeServerId = NotificationReplyPolicy.activeServerIdFor(visuals.state)
                val repositoryReady = visuals.phase == Phase.READY &&
                    visuals.state.onboardingComplete
                val selection = selectNewIncoming(
                    previousKeys = seenMessageKeys.toSet(),
                    servers = servers,
                    sinceMs = serviceStartedAtMs - NOTIFICATION_STARTUP_GRACE_MS,
                    isAppVisible = repository.isAppVisible(),
                    nowMs = System.currentTimeMillis(),
                    highWaterMsByServer = seenHighWaterMsByServer.toMap(),
                )
                synchronized(notificationLock) {
                    lastNotificationServers = servers
                    postMessageNotifications(selection, activeServerId, repositoryReady)
                    reconcileMessageNotifications(servers, activeServerId, repositoryReady)
                }
                if (selection.observedKeys.isNotEmpty() ||
                    selection.highWaterMsByServer != seenHighWaterMsByServer
                ) {
                    seenMessageKeys.addAll(selection.observedKeys)
                    seenHighWaterMsByServer.clear()
                    seenHighWaterMsByServer.putAll(selection.highWaterMsByServer)
                    saveDedupeState()
                }
            }
        }
    }

    private fun clearStaleMessageNotifications() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        for (notification in manager.activeNotifications) {
            if (notification.packageName == packageName &&
                notification.id >= MESSAGE_NOTIFICATION_ID_BASE
            ) {
                manager.cancel(notification.id)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!startForegroundCompat(connectionNotification("Connected"))) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent != null) {
            when (intent.action) {
                NotificationReplyContract.ACTION_SEND_REPLY -> handleReplyIntent(intent)
                NotificationActionContract.ACTION_MARK_READ,
                NotificationActionContract.ACTION_ARCHIVE -> handleActionIntent(intent)
            }
        }
        return START_STICKY
    }

    private fun handleReplyIntent(intent: Intent) {
        if (!NotificationIdentityEpoch.matches(
                intent.getStringExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH),
            )
        ) {
            return
        }
        if (repository.snapshot.value.state.settings.appLockEnabled &&
            !AppLockSession.unlocked
        ) {
            return
        }
        val validation = NotificationReplyPolicy.validate(
            serverId = intent.getStringExtra(NotificationReplyContract.EXTRA_SERVER_ID),
            conversationId = intent.getStringExtra(NotificationReplyContract.EXTRA_CONVERSATION_ID),
            text = intent.getStringExtra(NotificationReplyContract.EXTRA_TEXT),
        )
        val reply = (validation as? ReplyValidation.Valid)?.reply ?: return
        pendingReplyCount.incrementAndGet()
        scope.launch {
            try {
                deliverReply(reply)
            } finally {
                finishReplyDelivery()
            }
        }
    }

    private fun finishReplyDelivery() {
        if (pendingReplyCount.decrementAndGet() == 0) {
            val snapshot = repository.snapshot.value
            if (snapshot.phase != Phase.READY || !snapshot.state.onboardingComplete) {
                stopSelf()
            }
        }
    }

    /**
     * Waits for the repository to restore, re-checks that the notification's
     * server is still active, then sends on this service's existing scope.
     * A server switch drops the reply silently; send failures leave the
     * message notification alone and post a text-free failure notice.
     */
    private suspend fun deliverReply(reply: NotificationReply) {
        val snapshot = withTimeoutOrNull(REPLY_READY_TIMEOUT_MS) {
            repository.snapshot.first { it.phase != Phase.LOADING }
        }
        if (snapshot == null ||
            snapshot.phase != Phase.READY ||
            !snapshot.state.onboardingComplete
        ) {
            postReplyFailureNotification(
                context = this,
                serverId = reply.serverId,
                conversationId = reply.conversationId,
                hideDetails = true,
            )
            return
        }
        val state = snapshot.state
        val activeServerId = NotificationReplyPolicy.activeServerIdFor(state)
        if (activeServerId.isBlank() ||
            !activeServerId.equals(reply.serverId, ignoreCase = true)
        ) {
            // The active server changed after the notification was posted.
            // Never send to the new server, never log the text.
            return
        }
        val destination = NotificationReplyPolicy.destinationFor(
            conversationId = reply.conversationId,
            isGroup = state.isGroupConversation(reply.conversationId),
        )
        val conversationExists = when (destination.target) {
            ReplyTarget.GROUP -> state.groupFor(destination.conversationId) != null
            ReplyTarget.PEER -> state.contactFor(destination.conversationId) != null
        }
        if (!conversationExists) {
            postReplyFailureNotification(
                context = this,
                serverId = reply.serverId,
                conversationId = reply.conversationId,
                hideDetails = state.settings.hideNotificationDetails,
            )
            return
        }
        val result = runCatching {
            when (destination.target) {
                ReplyTarget.GROUP ->
                    repository.sendGroupMessage(
                        destination.conversationId,
                        reply.text,
                        expectedServerId = reply.serverId,
                    )
                ReplyTarget.PEER ->
                    repository.sendMessage(
                        destination.conversationId,
                        reply.text,
                        expectedServerId = reply.serverId,
                    )
            }
        }
        if (result.isSuccess) {
            onReplyDelivered(reply.serverId, reply.conversationId)
        } else {
            postReplyFailureNotification(
                context = this,
                serverId = reply.serverId,
                conversationId = reply.conversationId,
                hideDetails = state.settings.hideNotificationDetails,
            )
        }
    }

    private fun onReplyDelivered(serverId: String, conversationId: String) {
        synchronized(notificationLock) {
            cancelMessageNotification(notificationIdFor(serverId, conversationId))
            onNotificationDismissed(serverId, conversationId)
        }
        cancelReplyFailureNotification(this, serverId, conversationId)
    }

    private fun handleActionIntent(intent: Intent) {
        if (!NotificationIdentityEpoch.matches(
                intent.getStringExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH),
            )
        ) {
            return
        }
        if (repository.snapshot.value.state.settings.appLockEnabled &&
            !AppLockSession.unlocked
        ) {
            return
        }
        val validation = NotificationActionPolicy.validate(
            action = intent.action,
            serverId = intent.getStringExtra(NotificationActionContract.EXTRA_SERVER_ID),
            conversationId = intent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_ID),
        )
        val action = (validation as? NotificationActionValidation.Valid) ?: return
        scope.launch { performNotificationAction(action) }
    }

    /**
     * Waits for the repository to restore, then re-checks the active server
     * and that the conversation still exists in that snapshot. A switch or
     * removal drops the action silently; archive failures leave the child
     * notification in place and nothing is posted or logged with message text.
     */
    private suspend fun performNotificationAction(action: NotificationActionValidation.Valid) {
        val snapshot = withTimeoutOrNull(REPLY_READY_TIMEOUT_MS) {
            repository.snapshot.first { it.phase != Phase.LOADING }
        }
        if (snapshot == null ||
            snapshot.phase != Phase.READY ||
            !snapshot.state.onboardingComplete
        ) {
            return
        }
        val kind = NotificationActionPolicy.conversationKindFor(
            snapshot.state,
            action.conversationId,
        )
        if (!NotificationActionPolicy.isEligible(
                serverId = action.serverId,
                activeServerId = NotificationReplyPolicy.activeServerIdFor(snapshot.state),
                repositoryReady = true,
                conversationKind = kind,
            )
        ) {
            return
        }
        when (action.action) {
            NotificationAction.MARK_READ -> {
                // Reuses the repository's existing markRead path unchanged:
                // burn messages still start no receipt, and no burn timer is
                // touched from the shade.
                repository.markRead(
                    action.conversationId,
                    expectedServerId = action.serverId,
                )
                dismissActionedNotification(action.serverId, action.conversationId)
            }
            NotificationAction.ARCHIVE -> {
                val archived = runCatching {
                    repository.setArchived(
                        action.conversationId,
                        true,
                        expectedServerId = action.serverId,
                    )
                }.isSuccess
                if (!archived) return
                dismissActionedNotification(action.serverId, action.conversationId)
            }
        }
    }

    private fun dismissActionedNotification(serverId: String, conversationId: String) {
        synchronized(notificationLock) {
            cancelMessageNotification(notificationIdFor(serverId, conversationId))
            onNotificationDismissed(serverId, conversationId)
        }
    }

    override fun onDestroy() {
        repository.setServiceActive(false)
        if (dismissReceiverRegistered) {
            runCatching { unregisterReceiver(dismissReceiver) }
            dismissReceiverRegistered = false
        }
        notificationJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE,
            "Background connection",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps Syna connected to your relay."
            setShowBadge(false)
        }
        val messageChannel = NotificationChannel(
            CHANNEL_MESSAGES,
            "Messages",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "New message alerts without message content."
        }
        manager.createNotificationChannel(serviceChannel)
        manager.createNotificationChannel(messageChannel)
    }

    private fun connectionNotification(
        text: String,
        hideDetails: Boolean = false,
    ): Notification =
        NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Syna")
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(
                if (hideDetails) NotificationCompat.VISIBILITY_SECRET
                else NotificationCompat.VISIBILITY_PRIVATE,
            )
            .setLocalOnly(true)
            .build()

    private fun notificationServersFor(state: PersistedState): List<NotificationServerState> {
        val activeId = NotificationReplyPolicy.activeServerIdFor(state)
        val servers = buildList {
            add(NotificationServerState(serverId = activeId, state = state))
            state.serverStates.forEach { (id, server) ->
                add(
                    NotificationServerState(
                        serverId = server.serverIdHex.ifBlank { id },
                        state = state.withServerState(server),
                    ),
                )
            }
        }
        return servers.distinctBy { it.serverId }
    }

    private fun postMessageNotifications(
        selection: NotificationSelection,
        activeServerId: String,
        repositoryReady: Boolean,
    ) {
        val conversations = selection.notifications
            .groupBy { it.serverId to it.conversationId }
            .values
            .sortedBy { group -> group.maxOf { it.message.timestamp } }
        for (group in conversations) {
            val latest = group.maxByOrNull { it.message.timestamp } ?: continue
            val notificationId = notificationIdFor(latest.serverId, latest.conversationId)
            val existing = activeMessageNotifications[notificationId]
            val newMessageCount = (existing?.newMessageCount ?: 0) + group.size
            val newestTimestamp = maxOf(
                existing?.newestTimestamp ?: 0L,
                group.maxOf { it.message.timestamp },
            )
            val replyEligible = replyEligibleFor(
                state = latest.state,
                serverId = latest.serverId,
                conversationId = latest.conversationId,
                activeServerId = activeServerId,
                repositoryReady = repositoryReady,
            )
            val actionsEligible = actionsEligibleFor(
                state = latest.state,
                serverId = latest.serverId,
                conversationId = latest.conversationId,
                activeServerId = activeServerId,
                repositoryReady = repositoryReady,
            )
            activeMessageNotifications[notificationId] = ActiveMessageNotification(
                notificationId = notificationId,
                serverId = latest.serverId,
                conversationId = latest.conversationId,
                newMessageCount = newMessageCount,
                newestTimestamp = newestTimestamp,
                hideDetails = latest.state.settings.hideNotificationDetails,
                replyEligible = replyEligible,
                actionsEligible = actionsEligible,
            )
            if (BuildConfig.DEBUG) {
                android.util.Log.d(
                    "SynaDelivery",
                    "Notifying ${latest.conversationId} on ${latest.serverId} " +
                        "($newMessageCount total)",
                )
            }
            notifyMessage(
                state = latest.state,
                peerIdHex = latest.conversationId,
                serverIdHex = latest.serverId,
                newMessageCount = newMessageCount,
                alert = true,
                replyEligible = replyEligible,
                actionsEligible = actionsEligible,
            )
        }
    }

    /**
     * Drops children whose conversation was read, muted or removed, updates
     * visible children after a privacy or active-server change, and rebuilds/
     * removes one summary per server. Runs on every snapshot, even when no new
     * message arrived.
     */
    private fun reconcileMessageNotifications(
        servers: List<NotificationServerState>,
        activeServerId: String,
        repositoryReady: Boolean,
    ) {
        val serversById = servers.associateBy { it.serverId }
        for (entry in activeMessageNotifications.values.toList()) {
            val server = serversById[entry.serverId]
            if (server == null) {
                cancelServerNotifications(entry.serverId)
                continue
            }
            val stillActive = entry.conversationId in activeConversationIdsFor(
                server.state,
                nowMs = System.currentTimeMillis(),
            )
            if (!stillActive) {
                cancelMessageNotification(entry.notificationId)
                activeMessageNotifications.remove(entry.notificationId)
                continue
            }
            val hideDetails = server.state.settings.hideNotificationDetails
            val replyEligible = replyEligibleFor(
                state = server.state,
                serverId = entry.serverId,
                conversationId = entry.conversationId,
                activeServerId = activeServerId,
                repositoryReady = repositoryReady,
            )
            val actionsEligible = actionsEligibleFor(
                state = server.state,
                serverId = entry.serverId,
                conversationId = entry.conversationId,
                activeServerId = activeServerId,
                repositoryReady = repositoryReady,
            )
            if (entry.hideDetails != hideDetails ||
                entry.replyEligible != replyEligible ||
                entry.actionsEligible != actionsEligible
            ) {
                activeMessageNotifications[entry.notificationId] =
                    entry.copy(
                        hideDetails = hideDetails,
                        replyEligible = replyEligible,
                        actionsEligible = actionsEligible,
                    )
                notifyMessage(
                    state = server.state,
                    peerIdHex = entry.conversationId,
                    serverIdHex = entry.serverId,
                    newMessageCount = entry.newMessageCount,
                    alert = false,
                    replyEligible = replyEligible,
                    actionsEligible = actionsEligible,
                )
            }
        }
        rebuildSummaries(servers)
    }

    private fun replyEligibleFor(
        state: PersistedState,
        serverId: String,
        conversationId: String,
        activeServerId: String,
        repositoryReady: Boolean,
    ): Boolean = NotificationReplyPolicy.isEligible(
        serverId = serverId,
        activeServerId = activeServerId,
        repositoryReady = repositoryReady,
        conversationExists = state.contactFor(conversationId) != null ||
            state.groupFor(conversationId) != null,
    )

    private fun actionsEligibleFor(
        state: PersistedState,
        serverId: String,
        conversationId: String,
        activeServerId: String,
        repositoryReady: Boolean,
    ): Boolean = NotificationActionPolicy.isEligible(
        serverId = serverId,
        activeServerId = activeServerId,
        repositoryReady = repositoryReady,
        conversationKind = NotificationActionPolicy.conversationKindFor(
            state,
            conversationId,
        ),
    )

    private fun rebuildSummaries(servers: List<NotificationServerState>) {
        val plan = planNotificationSummaries(
            servers = servers,
            activeConversations = activeMessageNotifications.values.map {
                ActiveNotificationConversation(
                    serverId = it.serverId,
                    conversationId = it.conversationId,
                    newMessageCount = it.newMessageCount,
                    newestTimestamp = it.newestTimestamp,
                )
            },
            previousSummaryServerIds = summaryServerIds.toSet(),
            nowMs = System.currentTimeMillis(),
        )
        for (summaryId in plan.summaryIdsToCancel) {
            cancelMessageNotification(summaryId)
        }
        val plannedIds = plan.summaries.mapTo(HashSet()) { it.notificationId }
        postedSummaryContents.keys.retainAll(plannedIds)
        summaryServerIds.clear()
        summaryServerIds.addAll(plan.summaries.map { it.serverId })
        for (summary in plan.summaries) {
            if (postedSummaryContents[summary.notificationId] == summary) continue
            if (notifyCompat(summary.notificationId, summaryNotification(summary))) {
                postedSummaryContents[summary.notificationId] = summary
            }
        }
    }

    private fun onNotificationDismissed(serverId: String, conversationId: String?) {
        if (conversationId == null) {
            // Dismissing a summary dismisses that server's whole group.
            cancelServerNotifications(serverId)
            return
        }
        val notificationId = notificationIdFor(serverId, conversationId)
        val entry = activeMessageNotifications[notificationId]
        if (entry?.serverId == serverId && entry.conversationId == conversationId) {
            cancelMessageNotification(notificationId)
            activeMessageNotifications.remove(notificationId)
        }
        rebuildSummaries(lastNotificationServers)
    }

    /**
     * Silent, low-priority group summary. Children keep their normal alerting;
     * [NotificationCompat.GROUP_ALERT_CHILDREN] on both sides prevents the
     * summary from producing a second heads-up.
     */
    private fun summaryNotification(summary: NotificationSummaryContent): Notification {
        val style = NotificationCompat.InboxStyle()
            .setBigContentTitle(summary.bigContentTitle)
            .setSummaryText(summary.text)
        for (line in summary.lines) {
            style.addLine(line)
        }
        return NotificationCompat.Builder(this, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(summary.title)
            .setContentText(summary.text)
            .setStyle(style)
            .setContentIntent(
                openAppIntent(
                    serverIdHex = summary.serverId,
                    requestCode = summary.notificationId,
                ),
            )
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setNumber(summary.totalMessages)
            .setGroup(summary.groupKey)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setDeleteIntent(dismissIntent(summary.serverId, null, summary.notificationId))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(this, CHANNEL_MESSAGES)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(NotificationPrivacy.REDACTED_APP_NAME)
                    .setContentText("New messages")
                    .setLocalOnly(true)
                    .build(),
            )
            .setLocalOnly(true)
            .setShowWhen(false)
            .build()
    }

    private fun notifyMessage(
        state: PersistedState,
        peerIdHex: String,
        serverIdHex: String,
        newMessageCount: Int,
        alert: Boolean,
        replyEligible: Boolean,
        actionsEligible: Boolean,
    ) {
        // App lock suppresses sender names/avatars/actions even when the user
        // has not enabled hideNotificationDetails. The pure plan keeps the
        // message notification VISIBILITY_PRIVATE with a redacted public
        // version; it never carries message text.
        val plan = NotificationPrivacy.plan(
            displayName = state.displayNameFor(peerIdHex),
            newMessageCount = newMessageCount,
            serverName = state.serverName.ifBlank { "Syna" },
            hideDetails = state.settings.hideNotificationDetails,
            appLockArmed = state.settings.appLockEnabled,
        )
        val hideDetails = plan.redacted
        val notificationId = notificationIdFor(serverIdHex, peerIdHex)
        val builder = NotificationCompat.Builder(this, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(plan.title)
            .setContentText(plan.text)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(this, CHANNEL_MESSAGES)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(plan.publicTitle)
                    .setContentText(plan.publicText)
                    .setOnlyAlertOnce(true)
                    .setLocalOnly(true)
                    .build(),
            )
            .setLocalOnly(true)
            .setContentIntent(openAppIntent(peerIdHex, serverIdHex, notificationId))
            .setAutoCancel(true)
            .setOnlyAlertOnce(!alert)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setNumber(newMessageCount)
            .setGroup(notificationGroupKeyFor(serverIdHex))
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setDeleteIntent(dismissIntent(serverIdHex, peerIdHex, notificationId))
        if (replyEligible && plan.actionsAllowed) {
            builder.addAction(
                replyAction(
                    serverIdHex = serverIdHex,
                    conversationId = peerIdHex,
                ),
            )
        }
        if (actionsEligible && plan.actionsAllowed) {
            builder.addAction(
                markReadAction(
                    serverIdHex = serverIdHex,
                    conversationId = peerIdHex,
                    notificationId = notificationId,
                ),
            )
            builder.addAction(
                archiveAction(
                    serverIdHex = serverIdHex,
                    conversationId = peerIdHex,
                    notificationId = notificationId,
                ),
            )
        }
        if (!hideDetails) {
            (state.contactFor(peerIdHex)?.avatarPath
                ?: state.groupFor(peerIdHex)?.avatarPath)
                ?.takeIf { it.isNotBlank() }
                ?.let(::loadNotificationAvatar)
                ?.let(builder::setLargeIcon)
        }
        notifyCompat(notificationId, builder.build())
    }

    /**
     * Direct reply action. RemoteInput needs a mutable PendingIntent on Android
     * 12+; the explicit component keeps the mutable intent inside this app.
     * The child notification id doubles as the request code so every
     * server+conversation pair has a stable, unique reply PendingIntent.
     */
    private fun replyAction(
        serverIdHex: String,
        conversationId: String,
    ): NotificationCompat.Action {
        val remoteInput = RemoteInput.Builder(NotificationReplyContract.REMOTE_INPUT_KEY)
            .setLabel(NotificationReplyContract.REMOTE_INPUT_LABEL)
            .build()
        val intent = Intent(this, SynaNotificationReceiver::class.java).apply {
            action = NotificationReplyContract.ACTION_SEND_REPLY
            setPackage(packageName)
            putExtra(NotificationReplyContract.EXTRA_SERVER_ID, serverIdHex)
            putExtra(NotificationReplyContract.EXTRA_CONVERSATION_ID, conversationId)
            putExtra(
                NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH,
                NotificationIdentityEpoch.current(),
            )
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            this,
            notificationIdFor(serverIdHex, conversationId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or replyPendingIntentMutability(),
        )
        return NotificationCompat.Action.Builder(
            R.drawable.ic_notification,
            NotificationReplyContract.REMOTE_INPUT_LABEL,
            replyPendingIntent,
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .build()
    }

    /**
     * Mark-read action. The explicit component, canonical action, and
     * immutable flag keep the broadcast inside the app; the request code is
     * derived from the child notification id plus the action so it stays
     * stable across service and notification rebuilds.
     */
    private fun markReadAction(
        serverIdHex: String,
        conversationId: String,
        notificationId: Int,
    ): NotificationCompat.Action = notificationAction(
        action = NotificationAction.MARK_READ,
        serverIdHex = serverIdHex,
        conversationId = conversationId,
        notificationId = notificationId,
        semanticAction = NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ,
    )

    /** Archive action; carries ids only, never message content. */
    private fun archiveAction(
        serverIdHex: String,
        conversationId: String,
        notificationId: Int,
    ): NotificationCompat.Action = notificationAction(
        action = NotificationAction.ARCHIVE,
        serverIdHex = serverIdHex,
        conversationId = conversationId,
        notificationId = notificationId,
        semanticAction = NotificationCompat.Action.SEMANTIC_ACTION_ARCHIVE,
    )

    private fun notificationAction(
        action: NotificationAction,
        serverIdHex: String,
        conversationId: String,
        notificationId: Int,
        semanticAction: Int,
    ): NotificationCompat.Action {
        val intent = Intent(this, SynaNotificationReceiver::class.java).apply {
            this.action = action.intentAction
            setPackage(packageName)
            putExtra(NotificationActionContract.EXTRA_SERVER_ID, serverIdHex)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_ID, conversationId)
            putExtra(
                NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH,
                NotificationIdentityEpoch.current(),
            )
        }
        val pendingIntent = PendingIntent.getBroadcast(
            this,
            NotificationActionPolicy.requestCodeFor(notificationId, action),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(
            R.drawable.ic_notification,
            action.label,
            pendingIntent,
        )
            .setSemanticAction(semanticAction)
            .build()
    }

    private fun replyPendingIntentMutability(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ requires an explicit mutable flag for RemoteInput.
            PendingIntent.FLAG_MUTABLE
        } else {
            // Before Android 12 PendingIntents default to mutable, which direct
            // reply needs; FLAG_IMMUTABLE would ignore the filled-in results.
            0
        }

    /** Cancels every child and the summary belonging to one server. */
    private fun cancelServerNotifications(serverId: String) {
        val notificationIds = activeMessageNotifications
            .filterValues { it.serverId == serverId }
            .keys
            .toList()
        for (notificationId in notificationIds) {
            cancelMessageNotification(notificationId)
            activeMessageNotifications.remove(notificationId)
        }
        cancelMessageNotification(notificationSummaryIdFor(serverId))
        summaryServerIds.remove(serverId)
    }

    private fun cancelMessageNotification(notificationId: Int) {
        NotificationManagerCompat.from(this).cancel(notificationId)
        postedSummaryContents.remove(notificationId)
    }

    private fun dismissIntent(
        serverId: String,
        conversationId: String?,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(ACTION_DISMISS).apply {
            setPackage(packageName)
            putExtra(EXTRA_SERVER_ID, serverId)
            if (conversationId != null) putExtra(EXTRA_CONVERSATION_ID, conversationId)
        }
        return PendingIntent.getBroadcast(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Reloads the bounded secondary key guard and the per-server high-water
     * marks. A wiped account leaves both empty; old notification actions were
     * invalidated by rotating the process epoch.
     */
    private fun loadDedupeState() {
        val prefs = getSharedPreferences(DeliveryNotifications.PREFERENCES, MODE_PRIVATE)
        seenMessageKeys = BoundedKeySet()
        seenHighWaterMsByServer.clear()
        prefs.getString(DeliveryNotifications.PREF_SEEN_MESSAGE_KEYS, null)
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            ?.forEach(seenMessageKeys::add)
        prefs.all.forEach { (key, value) ->
            if (key.startsWith(DeliveryNotifications.PREF_HIGH_WATER_PREFIX) &&
                value is Long &&
                value > 0
            ) {
                val serverId = key.removePrefix(DeliveryNotifications.PREF_HIGH_WATER_PREFIX)
                if (serverId.isNotBlank()) seenHighWaterMsByServer[serverId] = value
            }
        }
        dedupeEpoch = NotificationIdentityEpoch.current()
    }

    private fun saveDedupeState() {
        val prefs = getSharedPreferences(DeliveryNotifications.PREFERENCES, MODE_PRIVATE)
        val editor = prefs.edit()
        prefs.all.keys
            .filter { it.startsWith(DeliveryNotifications.PREF_HIGH_WATER_PREFIX) }
            .forEach(editor::remove)
        if (seenMessageKeys.size == 0) {
            editor.remove(DeliveryNotifications.PREF_SEEN_MESSAGE_KEYS)
        } else {
            editor.putString(
                DeliveryNotifications.PREF_SEEN_MESSAGE_KEYS,
                seenMessageKeys.toList().joinToString("\n"),
            )
        }
        seenHighWaterMsByServer.forEach { (serverId, timestamp) ->
            editor.putLong(DeliveryNotifications.highWaterPreferenceKey(serverId), timestamp)
        }
        editor.apply()
    }

    /**
     * A wipe/reset rotates the identity epoch and clears the delivery
     * preferences from the repository. Drop every in-memory child/summary and
     * reload; stale PendingIntents no longer validate against the new epoch.
     */
    private fun resetDedupeAfterEpochChange() {
        clearStaleMessageNotifications()
        seenMessageKeys = BoundedKeySet()
        seenHighWaterMsByServer.clear()
        loadDedupeState()
        synchronized(notificationLock) {
            activeMessageNotifications.clear()
            summaryServerIds.clear()
            postedSummaryContents.clear()
            lastNotificationServers = emptyList()
        }
    }

    private fun loadNotificationAvatar(path: String): Bitmap? = runCatching {
        val file = File(path)
        if (!file.isFile) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 256) {
            sample *= 2
        }
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }.getOrNull()

    private fun startForegroundCompat(notification: Notification): Boolean = try {
        val type = when {
            // A messaging app should use the remote-messaging type, which is
            // not subject to the six-hour dataSync budget on Android 15+.
            Build.VERSION.SDK_INT >= 34 ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        ServiceCompat.startForeground(
            this,
            CONNECTION_ID,
            notification,
            type,
        )
        true
    } catch (failure: Exception) {
        if (BuildConfig.DEBUG) {
            android.util.Log.w(TAG, "Foreground delivery window unavailable", failure)
        }
        false
    }

    private fun notifyCompat(id: Int, notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        NotificationManagerCompat.from(this).notify(id, notification)
        return true
    }

    private fun openAppIntent(
        peerIdHex: String? = null,
        serverIdHex: String? = null,
        requestCode: Int = 0,
    ): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (peerIdHex != null) putExtra(SynaNavigation.EXTRA_PEER_ID, peerIdHex)
            if (serverIdHex != null) putExtra(SynaNavigation.EXTRA_SERVER_ID, serverIdHex)
            putExtra(
                NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH,
                NotificationIdentityEpoch.current(),
            )
            NavigationIntentTrust.append(this@SynaDeliveryService, this)
        }
        return PendingIntent.getActivity(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private data class ActiveMessageNotification(
        val notificationId: Int,
        val serverId: String,
        val conversationId: String,
        val newMessageCount: Int,
        val newestTimestamp: Long,
        val hideDetails: Boolean,
        val replyEligible: Boolean,
        val actionsEligible: Boolean,
    )

    private companion object {
        const val TAG = "SynaDelivery"
        const val CHANNEL_SERVICE = "syna-service"
        const val CHANNEL_MESSAGES = MESSAGE_NOTIFICATION_CHANNEL_ID
        const val CONNECTION_ID = 1001
        const val ACTION_DISMISS = "com.syna.app.action.DISMISS_NOTIFICATION"
        const val EXTRA_SERVER_ID = "dismiss-server-id"
        const val EXTRA_CONVERSATION_ID = "dismiss-conversation-id"
        const val REPLY_READY_TIMEOUT_MS = 20_000L
    }
}

/**
 * Receives notification replies/actions only when their PendingIntent carries
 * the current process/identity epoch.
 *
 * It replaces the older receiver targets for notifications created by this
 * build. The epoch is revalidated by [SynaDeliveryService] after restore, so a
 * wipe, reset, or process restart cannot execute a PendingIntent minted for a
 * previous identity.
 */
class SynaNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val epoch = intent.getStringExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH)
            ?: return
        if (!NotificationIdentityEpoch.matches(epoch)) return
        when (intent.action) {
            NotificationReplyContract.ACTION_SEND_REPLY -> handleReply(context, intent, epoch)
            NotificationActionContract.ACTION_MARK_READ,
            NotificationActionContract.ACTION_ARCHIVE,
            -> handleAction(context, intent, epoch)
            else -> Unit
        }
    }

    private fun handleReply(context: Context, intent: Intent, epoch: String) {
        val remoteInput = RemoteInput.getResultsFromIntent(intent)
        val validation = NotificationReplyPolicy.validate(
            serverId = intent.getStringExtra(NotificationReplyContract.EXTRA_SERVER_ID),
            conversationId = intent.getStringExtra(NotificationReplyContract.EXTRA_CONVERSATION_ID),
            text = remoteInput
                ?.getCharSequence(NotificationReplyContract.REMOTE_INPUT_KEY)
                ?.toString(),
        )
        val reply = (validation as? ReplyValidation.Valid)?.reply ?: return
        val snapshot = (context.applicationContext as? SynaApplication)
            ?.repository
            ?.snapshot
            ?.value
        if (snapshot != null &&
            snapshot.phase == Phase.READY &&
            snapshot.state.onboardingComplete &&
            !NotificationReplyPolicy.isEligible(
                serverId = reply.serverId,
                activeServerId = NotificationReplyPolicy.activeServerIdFor(snapshot.state),
                repositoryReady = true,
                conversationExists = true,
            )
        ) {
            return
        }
        val serviceIntent = Intent(context, SynaDeliveryService::class.java).apply {
            action = NotificationReplyContract.ACTION_SEND_REPLY
            setPackage(context.packageName)
            putExtra(NotificationReplyContract.EXTRA_SERVER_ID, reply.serverId)
            putExtra(NotificationReplyContract.EXTRA_CONVERSATION_ID, reply.conversationId)
            putExtra(NotificationReplyContract.EXTRA_TEXT, reply.text)
            putExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH, epoch)
        }
        runCatching { ContextCompat.startForegroundService(context, serviceIntent) }
            .onFailure {
                postReplyFailureNotification(
                    context = context,
                    serverId = reply.serverId,
                    conversationId = reply.conversationId,
                    hideDetails = snapshot?.state?.settings?.hideNotificationDetails ?: true,
                )
            }
    }

    private fun handleAction(context: Context, intent: Intent, epoch: String) {
        val validation = NotificationActionPolicy.validate(
            action = intent.action,
            serverId = intent.getStringExtra(NotificationActionContract.EXTRA_SERVER_ID),
            conversationId = intent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_ID),
        )
        val action = (validation as? NotificationActionValidation.Valid) ?: return
        val snapshot = (context.applicationContext as? SynaApplication)
            ?.repository
            ?.snapshot
            ?.value
        if (snapshot != null &&
            snapshot.phase == Phase.READY &&
            snapshot.state.onboardingComplete &&
            !NotificationActionPolicy.isEligible(
                serverId = action.serverId,
                activeServerId = NotificationReplyPolicy.activeServerIdFor(snapshot.state),
                repositoryReady = true,
                conversationKind = NotificationActionPolicy.conversationKindFor(
                    snapshot.state,
                    action.conversationId,
                ),
            )
        ) {
            return
        }
        val serviceIntent = Intent(context, SynaDeliveryService::class.java).apply {
            this.action = action.action.intentAction
            setPackage(context.packageName)
            putExtra(NotificationActionContract.EXTRA_SERVER_ID, action.serverId)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_ID, action.conversationId)
            putExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH, epoch)
        }
        runCatching { ContextCompat.startForegroundService(context, serviceIntent) }
    }
}
