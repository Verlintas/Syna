package com.syna.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.syna.app.BuildConfig
import com.syna.core.BlobDecryptSession
import com.syna.core.BlobEncryptSession
import com.syna.core.FfiException
import com.syna.core.LocalIdentity
import com.syna.core.MlsHandle
import com.syna.core.PreparedEnvelopeFfi
import com.syna.core.mlsImportState
import com.syna.core.RatchetSession
import com.syna.core.RustTransport
import com.syna.core.acceptRekeySession
import com.syna.core.acceptRekeySessionV2
import com.syna.core.acceptSession
import com.syna.core.advanceIdentityPin
import com.syna.core.acceptSessionV2
import com.syna.core.addGroupMember
import com.syna.core.clearGroupAvatar
import com.syna.core.createGroup
import com.syna.core.removeGroupMember
import com.syna.core.renameGroup
import com.syna.core.setGroupMemberRole
import com.syna.core.transferGroupOwner
import com.syna.core.updateGroupAvatar
import com.syna.core.verifyGroupAdminUpdate
import com.syna.core.verifyGroupCheckpoint
import com.syna.core.verifyGroupTransferUpdate
import com.syna.core.verifyGroupBootstrapChain
import com.syna.core.verifyGroupEventChain
import com.syna.core.repairOwnedGroupState
import com.syna.core.createLocalIdentity
import com.syna.core.decodeMessageBodyForSender
import com.syna.core.decodeGroupEventInfo
import com.syna.core.encodeAttachmentMessage
import com.syna.core.encodeEditMessage
import com.syna.core.encodeGroupCheckpoint
import com.syna.core.encodeProfileUpdate
import com.syna.core.encodeReactionMessage
import com.syna.core.encodeTextMessage
import com.syna.core.messageBodyKind
import com.syna.core.GroupChainEventFfi
import com.syna.core.GroupInfo
import com.syna.core.inspectEnvelope
import com.syna.core.inspectEnvelopeV2
import com.syna.core.initiateRekeySession
import com.syna.core.initiateRekeySessionV2
import com.syna.core.initiateSession
import com.syna.core.initiateSessionV2
import com.syna.core.initiatePqxdhSession
import com.syna.core.PreKeyMaterialV2
import com.syna.core.isEnvelopeV2
import com.syna.core.normalizeSynaId
import com.syna.core.restoreLocalIdentity
import com.syna.core.synaIdHuman
import com.syna.core.PeerInfo
import com.syna.core.ServerProfileInfo
import com.syna.core.verifyPrekeyBundleV2
import com.syna.core.groupEventHash
import com.syna.core.groupStateOwnerId
import com.syna.core.signAdmission
import com.syna.core.signOwnerTransfer
import com.syna.core.verifyGroupState
import com.syna.core.verifyGroupLeaveUpdate
import com.syna.core.verifyIdentityDocV2
import com.syna.core.verifyServerProfileV2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.nio.charset.CodingErrorAction
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class SynaRepository(context: Context) {
    private val appContext = context.applicationContext
    private val store = SecureStateStore(context)
    private val localAttachments = LocalAttachmentStore.forContext(appContext)

    /**
     * Debug-only escape hatch for local testing against a relay that does not
     * advertise `tls-exporter`. Release builds always read `false`; the shipped
     * default follows the relay capability instead.
     */
    private val rustTransportDebugOverride: Boolean =
        BuildConfig.DEBUG && (
            System.getProperty("syna.transport.rust") == "1" ||
                System.getenv("SYNA_RUST_TRANSPORT") == "1"
            )

    /** Cached at-rest key protection level for the Settings diagnostic row. */
    @Volatile
    private var keyProtectionSummary: String = ""

    fun keyProtectionSummary(): String {
        keyProtectionSummary.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            store.keyProtectionSummary()
        }.getOrDefault("Not available").also { keyProtectionSummary = it }
    }

    /**
     * Read-only Settings → Security diagnostics. Keystore reads are cached by
     * [com.syna.app.security.KeystoreKeys]; posture is re-read on each call.
     */
    fun securityDiagnostics(): com.syna.app.security.SecurityDiagnosticsUi = runCatching {
        com.syna.app.security.SecurityDiagnostics.read(
            context = appContext,
            stateKeyLevels = store.keySecurityLevels().values,
            attachmentLevel = localAttachments.keySecurityLevel()
                .takeIf { it != com.syna.app.security.KeySecurityLevel.UNKNOWN },
            localIndexBlindIndexed = store.localMetadataIndexBlindIndexed(),
            relayPqSigned = current.serverPqSignatures,
            sessionSuites = current.sessions.map { it.suite }.distinct().sorted(),
        )
    }.getOrDefault(com.syna.app.security.SecurityDiagnosticsUi())

    /**
     * Chat-list summaries from the index-only query: one decrypted preview row
     * per conversation, not the whole history. Unread counts stay in the
     * in-memory state because direction and read state are sealed.
     */
    suspend fun conversationSummaries(): List<StoredConversationSummary> =
        withContext(Dispatchers.IO) {
            val serverId = current.serverIdHex.ifBlank { current.activeServerId }
            if (serverId.isBlank()) return@withContext emptyList()
            val ids = buildSet {
                current.visibleContacts().forEach { add(it.synaIdHex) }
                current.groups.filterNot { it.left }.forEach { add(it.groupIdHex) }
                current.messages.forEach { add(it.peerIdHex) }
            }.filter { it.isNotBlank() }
            runCatching { store.conversationSummaries(serverId, ids) }
                .getOrDefault(emptyList())
        }

    /** Opens one chat page without decrypting other conversations. */
    suspend fun conversationWindow(
        conversationId: String,
        beforeTimeBucket: Long? = null,
        beforeMessageId: String? = null,
        limit: Int = 60,
    ): List<ChatMessage> = withContext(Dispatchers.IO) {
        val serverId = current.serverIdHex.ifBlank { current.activeServerId }
        if (serverId.isBlank() || conversationId.isBlank()) return@withContext emptyList()
        store.conversationWindow(
            serverId = serverId,
            conversationId = conversationId,
            beforeTimeBucket = beforeTimeBucket,
            beforeMessageId = beforeMessageId,
            limit = limit,
        )
    }

    /**
     * Global search is bounded to the open conversation (handled by the chat
     * screen) or this recent window; there is no searchable encryption.
     */
    suspend fun searchRecent(
        query: String,
        sinceTimestamp: Long,
        limit: Int = 50,
    ): List<MessageSearchHit> = withContext(Dispatchers.IO) {
        val serverId = current.serverIdHex.ifBlank { current.activeServerId }
        if (serverId.isBlank()) return@withContext emptyList()
        val messages = store.recentMessages(serverId, sinceTimestamp, max(limit * 4, 200))
        searchMessages(messages, query, limit)
    }

    private val avatarsDirectory = File(appContext.filesDir, "avatars").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val _snapshot = MutableStateFlow(UiSnapshot())
    val snapshot: StateFlow<UiSnapshot> = _snapshot.asStateFlow()

    /** Index-only chat-list previews, tagged with the server they describe. */
    private data class ConversationPreviewCache(
        val serverId: String,
        val previews: Map<String, StoredConversationSummary>,
    )

    @Volatile
    private var conversationPreviewCache: ConversationPreviewCache =
        ConversationPreviewCache("", emptyMap())
    @Volatile
    private var conversationPreviewRefreshRunning: Boolean = false

    private var current = PersistedState()
    private var identity: LocalIdentity? = null
    private var mls: MlsHandle? = null
    private var lastMlsKeyPackageUpload = 0L
    private var lastMlsPoll = 0L
    private val sessions = mutableMapOf<String, RatchetSession>()
    private var api: SynaApi? = null
    private var storeHealthy = true
    private var pollJob: Job? = null
    private var backgroundSyncJob: Job? = null
    private var eventJob: Job? = null
    private var eventSocket: WebSocket? = null
    private var foreground = false
    private var serviceActive = false
    private var pushWakeActive = false
    private var pushWakeJob: Job? = null
    /** Latest endpoint from the UnifiedPush connector. Memory only. */
    private var unifiedPushEndpoint: String? = null
    private var unifiedPushInstance: String = ""
    /**
     * Server + endpoint pair already registered in this process. The memo is
     * invalidated whenever the relay may have dropped the endpoint (ban/unban,
     * reconnect, role change, reset) or a DELETE succeeded.
     */
    private val pushRegistrationMemo = PushRegistrationMemo()
    private var activeChatPeer: String? = null
    private var busy = false
    private var busyLabel: String? = null
    private var connected = false
    private var error: String? = null
    private var notice: String? = null
    private var syncError: String? = null
    private var fatal: String? = null
    private var started = false
    private val failedEnvelopeAttempts = mutableMapOf<Long, Int>()
    private val mlsMessageFailures = mutableMapOf<String, Int>()
    private val groupEventFailures = mutableMapOf<String, Int>()
    private val typingPeers = mutableMapOf<String, Long>()
    private val lastTypingSent = mutableMapOf<String, Long>()
    private val inFlightEnvelopeIds = mutableSetOf<String>()
    private var lastGroupSync = 0L
    private var lastAvatarRepair = 0L
    private var identityVerifiedThisProcess = false
    private val verifiedServerIds = mutableSetOf<String>()
    /**
     * Whether the last authenticated `GET /v1/server` advertised
     * `header-confidentiality`. Memory only: every fresh authentication
     * re-reads it, and a new session never uses a stale relay capability.
     */
    private var relayOffersHeaderConfidentiality = false
    /**
     * Whether the last authenticated `GET /v1/server` advertised `pqxdh`
     * (PQ-02). Memory only; [PersistedState.serverPqxdh] is the sticky copy so
     * a relay that stops advertising cannot silently downgrade the client.
     */
    private var relayOffersPqxdh = false
    /**
     * Whether the last authenticated `GET /v1/server` advertised
     * `pq-signatures`. A v2 identity/bundle requires both capabilities.
     */
    private var relayOffersPqSignatures = false
    private var backgroundSyncing = false
    private var lastServerProfileSync = 0L
    /**
     * A certificate change that has been probed and verified as belonging to the
     * same server identity, waiting for explicit user trust. Memory only: a
     * process restart must re-verify instead of trusting a stale decision.
     */
    private var pinRotation: PinRotationRequest? = null
    /**
     * Set after the user cancels a rotation review. Further polls stay
     * fail-closed without reopening the dialog until the user asks to reconnect.
     */
    private var pinRotationDismissed = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            mutex.withLock { initializeLocked() }
        }
    }

    fun setForeground(value: Boolean) {
        foreground = value
        if (!value) {
            activeChatPeer = null
            scope.launch(Dispatchers.IO) { localAttachments.pruneOpenCache(maxAgeMs = -1) }
        }
        scope.launch {
            mutex.withLock { updatePollingLocked() }
        }
    }

    fun setServiceActive(value: Boolean) {
        serviceActive = value
        scope.launch {
            mutex.withLock { updatePollingLocked() }
        }
    }

    /**
     * Receives a new endpoint from the UnifiedPush connector and registers it
     * with the active relay once authentication is available.
     */
    fun onUnifiedPushEndpoint(endpoint: String, instance: String) {
        val normalized = validateUnifiedPushEndpoint(endpoint)
        if (normalized == null) {
            PushRegistrationStatus.markFailed("invalid distributor endpoint")
            return
        }
        unifiedPushEndpoint = normalized
        unifiedPushInstance = instance
        pushRegistrationMemo.invalidate()
        PushRegistrationStatus.markRegistering(PushRegistrationStatus.state.value.distributor)
        scope.launch {
            mutex.withLock { syncPushRegistrationLocked() }
        }
    }

    /** The distributor unregistered this app: remove the relay endpoint. */
    fun onUnifiedPushUnregistered() {
        val client = api
        val token = current.token
        unifiedPushEndpoint = null
        unifiedPushInstance = ""
        pushRegistrationMemo.invalidate()
        PushRegistrationStatus.markUnavailable("distributor unregistered")
        if (client != null && token.isNotBlank()) {
            scope.launch(Dispatchers.IO) {
                if (runCatching { client.unregisterPush(token) }.isSuccess) {
                    // The relay no longer has an endpoint for this session.
                    pushRegistrationMemo.invalidate()
                }
            }
        }
    }

    /**
     * Forces one push endpoint PUT even when the in-process memo says the
     * server+endpoint pair is already registered. Used by recovery UI after a
     * ban/unban or when the relay may have lost the endpoint.
     */
    fun forcePushRegistration() {
        scope.launch {
            mutex.withLock {
                pushRegistrationMemo.invalidate()
                syncPushRegistrationLocked(force = true)
            }
        }
    }

    /**
     * A UnifiedPush wake only opens a short sync window. No notification is
     * posted here; the normal delivery service selects and deduplicates
     * messages after authenticated polling.
     */
    fun wakeFromPush() {
        start()
        pushWakeJob?.cancel()
        pushWakeJob = scope.launch {
            mutex.withLock {
                pushWakeActive = true
                updatePollingLocked()
            }
            delay(PUSH_WAKE_WINDOW_MS)
            mutex.withLock {
                pushWakeActive = false
                updatePollingLocked()
            }
        }
    }

    /**
     * PUTs the current endpoint to the active relay once per process/server
     * pair. The token must already be valid; a later authentication refresh
     * retries automatically. A failed PUT is not retried on every poll; the
     * caller must force it, invalidate the memo, or wait for the once-per-
     * session profile-sync refresh.
     */
    private suspend fun syncPushRegistrationLocked(force: Boolean = false) {
        val endpoint = unifiedPushEndpoint ?: return
        if (!PushDeliveryPolicy.shouldMaintainEndpoint(
                enabled = current.settings.pushNotificationsEnabled,
                hasEndpoint = endpoint.isNotBlank(),
                hasSession = current.token.isNotBlank(),
            )
        ) {
            return
        }
        if (backgroundSyncing ||
            !current.onboardingComplete ||
            current.serverUrl.isBlank() ||
            current.token.isBlank()
        ) {
            return
        }
        val client = api ?: return
        val key = pushRegistrationKey(current.serverUrl, current.serverIdHex, endpoint)
        if (!pushRegistrationMemo.shouldAttempt(key, force)) return
        try {
            client.registerPush(
                token = current.token,
                endpoint = endpoint,
                instance = unifiedPushInstance.ifBlank { null },
            )
            pushRegistrationMemo.markRegistered(key)
            PushRegistrationStatus.markActive()
        } catch (failure: Exception) {
            // Any registration failure (including 401/403/404) means the memo
            // must not claim this endpoint is present on the relay.
            pushRegistrationMemo.markFailed(key)
            PushRegistrationStatus.markFailed(failure.javaClass.simpleName)
            if (BuildConfig.DEBUG) {
                // ApiException/IOException text can include the URL. Log only
                // the failure class so capability material stays out of logs.
                Log.w(TAG, "Push endpoint registration failed: ${failure.javaClass.simpleName}")
            }
        }
    }

    /**
     * Recovery path run with the periodic profile sync. It only acts when no
     * registered endpoint is memoized, and claims at most one attempt per
     * app/server session so a broken endpoint cannot cause a PUT every poll.
     */
    private suspend fun refreshPushRegistrationLocked() {
        val endpoint = unifiedPushEndpoint ?: return
        if (!current.onboardingComplete ||
            current.serverUrl.isBlank() ||
            current.token.isBlank()
        ) {
            return
        }
        val key = pushRegistrationKey(current.serverUrl, current.serverIdHex, endpoint)
        if (pushRegistrationMemo.isRegistered(key)) return
        val sessionKey = pushRegistrationServerSessionKey(
            current.serverUrl,
            current.serverIdHex,
        )
        if (!pushRegistrationMemo.claimPeriodicRefresh(sessionKey)) return
        syncPushRegistrationLocked(force = true)
    }

    fun isAppVisible(): Boolean = foreground

    private fun updatePollingLocked() {
        if (foreground || serviceActive || pushWakeActive) {
            if (fatal == null && current.onboardingComplete) {
                startPollingLocked()
            }
        } else {
            stopPolling()
        }
    }

    fun close() {
        stopPolling()
        scope.cancel()
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        runCatching { identity?.close() }
        identity = null
    }

    fun setActiveChat(peerIdHex: String?) {
        activeChatPeer = peerIdHex
        if (peerIdHex == null) {
            scope.launch(Dispatchers.IO) { localAttachments.pruneOpenCache(maxAgeMs = -1) }
        }
    }

    fun dismissError() {
        error = null
        notice = null
        publish()
    }

    suspend fun createIdentity(displayName: String) = mutex.withLock {
        require(identity == null) { "An identity already exists on this device." }
        val name = displayName.trim()
        require(name.isNotEmpty()) { "Enter a display name." }
        require(name.length <= 50) { "Display names are limited to 50 characters." }
        withBusyLocked {
            try {
                val created = createLocalIdentity(name, nowMs().toULong())
                val secrets = created.secretsForStorage()
                val stored = StoredIdentity(
                    signingSeed = secrets.signingSeed.toBase64Url(),
                    dhSecret = secrets.dhSecret.toBase64Url(),
                    identityDoc = secrets.identityDoc.toBase64Url(),
                    identityDocV2 = secrets.identityDocV2?.toBase64Url().orEmpty(),
                    displayName = name,
                )
                secrets.signingSeed.wipe()
                secrets.dhSecret.wipe()
                identity = created
                current = current.copy(identity = stored)
                reloadMlsHandleLocked()
                error = null
                persistLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    private suspend fun refreshServerProfileLocked(client: SynaApi) {
        val response = client.getServerProfile()
        val profileBytes = response.profile.base64UrlBytes()
        val serverPub = response.serverPub.hexToBytes()
        try {
            val info = verifyRelayProfile(profileBytes, serverPub)
            requireServerPublicKeyIdentity(
                serverPublicKey = serverPub,
                expectedServerId = current.serverIdHex,
                expectedFingerprint = current.serverFingerprintHex,
            )
            if (!info.serverIdHex.equals(current.serverIdHex, ignoreCase = true) ||
                !response.serverId.equals(current.serverIdHex, ignoreCase = true)
            ) {
                throw IllegalStateException("The server profile belongs to a different server.")
            }
            if (current.serverProfileVersion > 0 &&
                info.profileVersion < current.serverProfileVersion.toULong()
            ) {
                throw IllegalStateException("The server profile version rolled back.")
            }
            val avatarPath = fetchServerAvatarBytesLocked(client, info)
            current = current.copy(
                serverName = info.name,
                serverProfileVersion = info.profileVersion.toLong(),
                serverAvatarId = info.avatarIdHex.orEmpty(),
                serverAvatarHash = info.avatarHashHex.orEmpty(),
                serverAvatarPath = avatarPath,
            )
            persistLocked()
            publishLocked()
        } finally {
            profileBytes.wipe()
        }
    }

    /**
     * Refreshes the relay role for the current identity-bound token.
     *
     * A server-owner transfer keeps tokens valid, so a promoted or demoted
     * client learns its role here instead of waiting for token expiry.
     */
    private suspend fun refreshServerRoleLocked(client: SynaApi) {
        if (current.token.isBlank()) return
        val response = client.me(current.token)
        if (!OwnerTransferPolicy.isKnownRole(response.role)) {
            throw IllegalStateException("The server returned an unknown server role.")
        }
        val expectedId = identity?.synaIdHex()
        if (expectedId != null && !response.synaId.equals(expectedId, ignoreCase = true)) {
            throw IllegalStateException("The server returned a role for another identity.")
        }
        if (current.serverRole != response.role) {
            current = current.copy(serverRole = response.role)
            // A promotion or demotion can coincide with a relay-side endpoint
            // reset. Drop the memo so the next sync re-registers once.
            pushRegistrationMemo.invalidate()
            persistLocked()
            publishLocked()
        }
    }

    private suspend fun fetchServerAvatarBytesLocked(
        client: SynaApi,
        info: com.syna.core.ServerProfileInfo,
    ): String {
        val avatarId = info.avatarIdHex.orEmpty()
        val avatarHash = info.avatarHashHex.orEmpty()
        if (avatarId.isBlank() || avatarHash.isBlank()) return ""
        val cached = avatarFile(avatarHash)
        if (cached.isFile) {
            val cachedBytes = withContext(Dispatchers.IO) { cached.readBytes() }
            try {
                if (sha256Hex(cachedBytes) == avatarHash.lowercase()) {
                    return cached.absolutePath
                }
            } finally {
                cachedBytes.wipe()
            }
        }
        val bytes = client.fetchServerAvatar(avatarId)
        try {
            require(sha256Hex(bytes) == avatarHash.lowercase()) {
                "The server avatar does not match the signed hash."
            }
            return cacheAvatarBytes(avatarHash, bytes)
        } finally {
            bytes.wipe()
        }
    }

    private suspend fun applyServerProfileLocked(
        client: SynaApi,
        response: com.syna.app.data.ServerProfileResponseDto,
    ) {
        val profileBytes = response.profile.base64UrlBytes()
        val serverPub = response.serverPub.hexToBytes()
        try {
            val info = verifyRelayProfile(profileBytes, serverPub)
            requireServerPublicKeyIdentity(
                serverPublicKey = serverPub,
                expectedServerId = current.serverIdHex,
                expectedFingerprint = current.serverFingerprintHex,
            )
            if (!info.serverIdHex.equals(current.serverIdHex, ignoreCase = true)) {
                throw IllegalStateException("The server profile belongs to a different server.")
            }
            if (current.serverProfileVersion > 0 &&
                info.profileVersion < current.serverProfileVersion.toULong()
            ) {
                throw IllegalStateException("The server profile version rolled back.")
            }
            val avatarPath = fetchServerAvatarBytesLocked(client, info)
            current = current.copy(
                serverName = info.name,
                serverProfileVersion = info.profileVersion.toLong(),
                serverAvatarId = info.avatarIdHex.orEmpty(),
                serverAvatarHash = info.avatarHashHex.orEmpty(),
                serverAvatarPath = avatarPath,
            )
            persistLocked()
            publishLocked()
        } finally {
            profileBytes.wipe()
        }
    }

    suspend fun updateServerName(name: String) = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can rename the server.")
        }
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Enter a server name." }
        require(trimmed.length <= 10) { "Server names are limited to 10 characters." }
        withBusyLocked {
            try {
                val id = identity ?: throw IllegalStateException("Create your identity first.")
                ensureAuthLocked(client, id)
                refreshServerProfileLocked(client)
                val response = client.updateServerProfile(
                    trimmed,
                    current.serverAvatarId.takeIf { it.isNotBlank() },
                    current.serverAvatarHash.takeIf { it.isNotBlank() },
                    current.token,
                )
                applyServerProfileLocked(client, response)
                error = null
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun updateServerAvatar(uri: Uri) = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can change the server photo.")
        }
        withBusyLocked {
            var bytes: ByteArray? = null
            try {
                bytes = withContext(Dispatchers.IO) { prepareAvatarImage(uri) }
                val id = identity ?: throw IllegalStateException("Create your identity first.")
                ensureAuthLocked(client, id)
                refreshServerProfileLocked(client)
                val uploaded = client.uploadServerAvatar(bytes, current.token)
                require(sha256Hex(bytes).equals(uploaded.avatarHash, ignoreCase = true)) {
                    "The server returned a mismatched avatar hash."
                }
                val response = client.updateServerProfile(
                    current.serverName.ifBlank { "Syna" },
                    uploaded.avatarId,
                    uploaded.avatarHash,
                    current.token,
                )
                applyServerProfileLocked(client, response)
                error = null
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            } finally {
                bytes?.wipe()
            }
        }
    }

    suspend fun clearServerAvatar() = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can change the server photo.")
        }
        withBusyLocked {
            try {
                val id = identity ?: throw IllegalStateException("Create your identity first.")
                ensureAuthLocked(client, id)
                refreshServerProfileLocked(client)
                val response = client.updateServerProfile(
                    current.serverName.ifBlank { "Syna" },
                    null,
                    null,
                    current.token,
                )
                applyServerProfileLocked(client, response)
                error = null
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun updateDisplayName(displayName: String) = mutex.withLock {
        val oldIdentity = identity ?: throw IllegalStateException("Create your identity first.")
        val name = displayName.trim()
        require(name.isNotEmpty()) { "Enter a display name." }
        require(name.length <= 50) { "Display names are limited to 50 characters." }
        withBusyLocked {
            try {
                val renamed = oldIdentity.rename(name)
                val stored = current.identity
                applyProfileIdentityLocked(
                    oldIdentity = oldIdentity,
                    updated = renamed,
                    avatarId = stored?.avatarId.orEmpty(),
                    avatarHash = stored?.avatarHash.orEmpty(),
                    avatarPath = stored?.avatarPath.orEmpty(),
                )
                error = null
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun updateAvatar(uri: Uri) = mutex.withLock {
        val oldIdentity = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        withBusyLocked {
            var bytes: ByteArray? = null
            try {
                bytes = withContext(Dispatchers.IO) { prepareAvatarImage(uri) }
                ensureAuthLocked(client, oldIdentity)
                val uploaded = client.uploadAvatar(bytes, current.token)
                val hash = sha256Hex(bytes)
                require(uploaded.avatarHash.equals(hash, ignoreCase = true)) {
                    "The server returned a mismatched avatar hash."
                }
                val avatarId = uploaded.avatarId.lowercase()
                val avatarHash = uploaded.avatarHash.lowercase()
                require(avatarId.length == 32) { "The server returned an invalid avatar ID." }
                val updated = oldIdentity.updateAvatar(
                    avatarId.hexToBytes(),
                    avatarHash.hexToBytes(),
                )
                val path = cacheAvatarBytes(avatarHash, bytes)
                applyProfileIdentityLocked(
                    oldIdentity = oldIdentity,
                    updated = updated,
                    avatarId = avatarId,
                    avatarHash = avatarHash,
                    avatarPath = path,
                )
                error = null
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            } finally {
                bytes?.wipe()
            }
        }
    }

    suspend fun clearAvatar() = mutex.withLock {
        val oldIdentity = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        withBusyLocked {
            try {
                ensureAuthLocked(client, oldIdentity)
                client.deleteAvatar(current.token)
                val updated = oldIdentity.clearAvatar()
                applyProfileIdentityLocked(
                    oldIdentity = oldIdentity,
                    updated = updated,
                    avatarId = "",
                    avatarHash = "",
                    avatarPath = "",
                )
                error = null
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    private suspend fun applyProfileIdentityLocked(
        oldIdentity: LocalIdentity,
        updated: LocalIdentity,
        avatarId: String,
        avatarHash: String,
        avatarPath: String,
    ) {
        val secrets = updated.secretsForStorage()
        try {
            val previous = current.identity
            val queuedPeers = sessions.keys
                .filter { peer ->
                    current.contactFor(peer)?.let { contact ->
                        !contact.hidden && peer !in current.blockedPeerIds
                    } == true
                }
                .distinct()
            // A profile is global to the identity, so every saved server needs
            // to re-upload its bundle and notify its visible contacts on the
            // next switch/sync.
            val queuedSnapshots = current.serverStates.mapValues { (_, snapshot) ->
                snapshot.copy(
                    profileSyncPending = true,
                    pendingProfilePeers = snapshot.contacts
                        .filter { !it.hidden && it.synaIdHex !in snapshot.blockedPeerIds }
                        .map { it.synaIdHex }
                        .distinct(),
                )
            }
            current = current.copy(
                identity = (previous ?: StoredIdentity("", "", "")).copy(
                    signingSeed = secrets.signingSeed.toBase64Url(),
                    dhSecret = secrets.dhSecret.toBase64Url(),
                    identityDoc = secrets.identityDoc.toBase64Url(),
                    identityDocV2 = secrets.identityDocV2?.toBase64Url().orEmpty(),
                    displayName = updated.displayName(),
                    avatarId = avatarId,
                    avatarHash = avatarHash,
                    avatarPath = avatarPath,
                ),
                profileSyncPending = true,
                pendingProfilePeers = queuedPeers,
                serverStates = queuedSnapshots,
            )
        } finally {
            secrets.signingSeed.wipe()
            secrets.dhSecret.wipe()
        }
        identity = updated
        runCatching { oldIdentity.close() }
        persistLocked()
        publishLocked()

        val client = api ?: return
        try {
            syncProfileLocked(client, updated)
        } catch (failure: Exception) {
            syncError = "Profile sync will retry: ${displayError(failure)}"
            publishLocked()
        }
    }

    private suspend fun syncProfileLocked(client: SynaApi, id: LocalIdentity) {
        ensureAuthLocked(client, id)
        // A profile update must not jump ahead of a staged prekey refresh.
        // Finish the exact pending bundle first so the profile re-upload starts
        // from the material the relay has (or is about to have).
        completePendingPrekeyRefreshLocked(client, id)
        val prekeys = current.prekeys ?: return
        if (prekeys.bundleV2.isNotBlank()) {
            val source = prekeys.bundleV2.base64UrlBytes()
            val rebuilt = try {
                id.rebuildPrekeyBundleV2(source, current.serverIdHex)
            } finally {
                source.wipe()
            }
            try {
                uploadPrekeysLocked(
                    client = client,
                    id = id,
                    bundle = rebuilt,
                    updateKind = "profile",
                    clearOneTimePrekey = false,
                    useV2 = true,
                )
                current = current.copy(
                    prekeys = prekeys.copy(bundleV2 = rebuilt.toBase64Url()),
                    profileSyncPending = false,
                )
                persistLocked()
                publishLocked()
            } finally {
                rebuilt.wipe()
            }
            sendProfileUpdatesLocked(id)
            return
        }
        val rebuilt = id.rebuildPrekeyBundle(
            prekeys.bundle.base64UrlBytes(),
            current.serverIdHex,
        )
        try {
            uploadPrekeysLocked(
                client = client,
                id = id,
                bundle = rebuilt,
                updateKind = "profile",
                clearOneTimePrekey = false,
            )
            current = current.copy(
                prekeys = prekeys.copy(bundle = rebuilt.toBase64Url()),
                profileSyncPending = false,
            )
            persistLocked()
            publishLocked()
        } finally {
            rebuilt.wipe()
        }
        sendProfileUpdatesLocked(id)
    }

    /**
     * Fetches and verifies the public identity and signed profile of a server
     * without admitting this identity or changing any saved state.
     *
     * The caller must show this preview and call [connectServer] only after the
     * person confirms the server ID, fingerprint, name, and claim/setup mode.
     */
    suspend fun previewServer(
        rawUrl: String,
        expectedTlsFingerprint: String? = null,
        acceptUnknownTls: Boolean = false,
    ): ServerJoinPreview = mutex.withLock {
        val baseUrl = normalizeServerUrl(rawUrl)
        val pinnedFingerprint = expectedTlsFingerprint
            ?.let(::normalizeTlsFingerprint)
            ?.takeIf { it.isNotBlank() }
        val client = SynaApi(
            baseUrl,
            pinnedTlsFingerprint = pinnedFingerprint,
            allowUnknownCertificate = pinnedFingerprint == null && acceptUnknownTls,
        )
        val info = client.serverInfo()
        val addingServer = current.onboardingComplete && current.serverIdHex.isNotBlank()
        val allowNewServerIdentity = allowServerIdentityChangeForConnect(
            storedServerId = current.serverIdHex,
            storedFingerprint = current.serverFingerprintHex,
            addingServer = addingServer,
        )
        val tlsFingerprint = verifyServerInfoLocked(
            client,
            baseUrl,
            info,
            allowServerChange = allowNewServerIdentity,
        )
        val response = client.getServerProfile()
        val profileBytes = response.profile.base64UrlBytes()
        val serverPublicKey = response.serverPub.hexToBytes()
        try {
            requireServerPublicKeyIdentity(
                serverPublicKey = serverPublicKey,
                expectedServerId = info.serverId,
                expectedFingerprint = info.fingerprint,
            )
            // A not-yet-active server starts in compatibility mode: the sticky
            // flag belongs to the currently active relay, not this preview.
            val profile = verifyRelayProfile(
                profileBytes = profileBytes,
                serverPub = serverPublicKey,
                trackSticky = false,
                requirePq = false,
            )
            require(profile.serverIdHex.equals(info.serverId, ignoreCase = true) &&
                response.serverId.equals(info.serverId, ignoreCase = true)
            ) {
                "The server profile belongs to a different server."
            }
            ServerJoinPreview(
                serverUrl = baseUrl,
                serverIdHex = info.serverId.lowercase(),
                serverFingerprintHex = info.fingerprint.lowercase(),
                tlsFingerprintHex = tlsFingerprint.lowercase(),
                name = profile.name,
                claimed = info.claimed,
                setupRequired = info.setupRequired,
            )
        } finally {
            profileBytes.wipe()
            serverPublicKey.wipe()
        }
    }

    suspend fun connectServer(
        rawUrl: String,
        code: String,
        setupMode: Boolean,
        expectedTlsFingerprint: String? = null,
        acceptUnknownTls: Boolean = false,
        inviteId: String? = null,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val baseUrl = normalizeServerUrl(rawUrl)
        val admissionCode = code.trim().lowercase()
        require(admissionCode.length in 6..64) { "Enter the setup or invite code shown by the server." }
        val addingServer = current.onboardingComplete && current.serverIdHex.isNotBlank()
        val allowNewServerIdentity = allowServerIdentityChangeForConnect(
            storedServerId = current.serverIdHex,
            storedFingerprint = current.serverFingerprintHex,
            addingServer = addingServer,
        )
        val previousServerId = current.serverIdHex
        val previousSnapshot = current.toServerState()
        withBusyLocked {
            try {
                val suppliedFingerprint = expectedTlsFingerprint?.trim().orEmpty()
                val scannedFingerprint = if (suppliedFingerprint.isBlank()) {
                    null
                } else {
                    normalizeTlsFingerprint(suppliedFingerprint)
                        ?: throw IllegalArgumentException(
                            "That TLS fingerprint is not a valid SHA-256 value.",
                        )
                }
                val pinnedFingerprint = scannedFingerprint ?: if (addingServer) {
                    null
                } else {
                    if (current.tlsFingerprintHex.isNotBlank() &&
                        normalizeTlsFingerprint(current.tlsFingerprintHex) == null
                    ) {
                        throw IllegalStateException(
                            "The saved TLS pin is invalid. Remove this server and add it again.",
                        )
                    }
                    normalizeTlsFingerprint(current.tlsFingerprintHex)
                }
                if (baseUrl.startsWith("https://") &&
                    pinnedFingerprint == null &&
                    !acceptUnknownTls
                ) {
                    throw IllegalArgumentException(
                        "Scan the server QR or confirm first-use TLS trust before connecting.",
                    )
                }
                val allowTrustOnFirstUse = pinnedFingerprint == null
                if (scannedFingerprint != null && !baseUrl.startsWith("https://")) {
                    throw IllegalArgumentException("A TLS fingerprint requires an https server URL.")
                }
                val recordedPinSource = tlsPinSourceAfterConnect(
                    scannedFingerprint = scannedFingerprint != null,
                    trustingFirstUse = allowTrustOnFirstUse,
                    previousSource = current.tlsPinSource,
                )
                val client = SynaApi(
                    baseUrl,
                    pinnedTlsFingerprint = pinnedFingerprint,
                    allowUnknownCertificate = allowTrustOnFirstUse,
                )
                val info = client.serverInfo()
                if (expectedServerId != null &&
                    !info.serverId.equals(expectedServerId, ignoreCase = true)
                ) {
                    throw IllegalStateException(
                        "The server identity changed after the preview. Review it again.",
                    )
                }
                // connectServer is an explicit claim/add flow. A fresh install or
                // the first server after removing the last one has no stored
                // identity yet; the TLS pin and signed hello are still verified,
                // but the empty stored ID must not be treated as a mismatch.
                var tlsFingerprint = verifyServerInfoLocked(
                    client,
                    baseUrl,
                    info,
                    allowServerChange = allowNewServerIdentity,
                )
                if (addingServer &&
                    (info.serverId.equals(previousServerId, ignoreCase = true) ||
                        current.serverStates.keys.any {
                            it.equals(info.serverId, ignoreCase = true)
                        })
                ) {
                    throw IllegalStateException("That server is already added.")
                }
                val now = nowMs()
                val signedPrekeyId = if (addingServer) 1 else current.nextPrekeyId
                val oneTimePrekeyId = signedPrekeyId + 1
                val pqSupported = relayAdvertisesPqxdh(info.capabilities) &&
                    relayAdvertisesPqSignatures(info.capabilities)
                val pqSpkId = if (pqSupported) current.nextPqPrekeyId else 0L
                val materialV2 = if (pqSupported) {
                    id.createPrekeysV2(
                        info.serverId,
                        signedPrekeyId.toUInt(),
                        oneTimePrekeyId.toUInt(),
                        pqSpkId.toUInt(),
                        pqOpkId(pqSpkId + 1).toUInt(),
                        PQ_OPK_BATCH_SIZE.toUInt(),
                        now.toULong(),
                        PREKEY_TTL_MS.toULong(),
                    )
                } else {
                    null
                }
                val material = if (materialV2 == null) {
                    id.createPrekeys(
                        info.serverId,
                        signedPrekeyId.toUInt(),
                        oneTimePrekeyId.toUInt(),
                        now.toULong(),
                        PREKEY_TTL_MS.toULong(),
                    )
                } else {
                    null
                }
                val admissionBundle = materialV2?.bundle ?: material!!.bundle
                suspend fun performAdmission(
                    attemptInfo: ServerInfoDto,
                ): AdmissionResponseDto {
                    val nonceBytes = attemptInfo.nonce.hexToBytes()
                    val bundleDigest = admissionBundle.sha256Bytes()
                    val inviteBytes = inviteId
                        ?.takeIf { !setupMode && it.length == 32 }
                        ?.hexToBytes()
                    val admissionSignature = try {
                        signAdmission(
                            id,
                            attemptInfo.serverId.hexToBytes(),
                            nonceBytes,
                            if (setupMode) "setup" else "invite",
                            inviteBytes,
                            bundleDigest,
                        )
                    } finally {
                        nonceBytes.wipe()
                        bundleDigest.wipe()
                        inviteBytes?.wipe()
                    }
                    return try {
                        if (setupMode) {
                            client.setup(
                                admissionBundle,
                                admissionCode,
                                attemptInfo.nonce,
                                admissionSignature,
                            )
                        } else {
                            client.redeemInvite(
                                admissionBundle,
                                admissionCode,
                                inviteId,
                                attemptInfo.nonce,
                                admissionSignature,
                            )
                        }
                    } finally {
                        admissionSignature.wipe()
                    }
                }

                // A lost admission response must recover with the same bundle:
                // the relay recognises the already-registered owner/member and
                // returns the original role. Retry once with a fresh nonce.
                var admission: AdmissionResponseDto? = null
                var admissionFailure: Exception? = null
                for (attempt in 0..1) {
                    val attemptInfo = if (attempt == 0) {
                        info
                    } else {
                        client.serverInfo().also { retryInfo ->
                            tlsFingerprint = verifyServerInfoLocked(
                                client,
                                baseUrl,
                                retryInfo,
                                allowServerChange = allowNewServerIdentity,
                            )
                        }
                    }
                    try {
                        admission = performAdmission(attemptInfo)
                        break
                    } catch (failure: Exception) {
                        admissionFailure = failure
                        val retryable = when (failure) {
                            is ApiException -> failure.status == 409 &&
                                failure.code in setOf(
                                    "server already claimed",
                                    "identity already registered",
                                )
                            is java.io.IOException -> true
                            else -> false
                        }
                        if (!retryable || attempt == 1) throw failure
                    }
                }
                val admitted = admission ?: throw (admissionFailure
                    ?: IllegalStateException("The server did not admit this identity."))
                require(admitted.synaId.equals(id.synaIdHex(), ignoreCase = true)) {
                    "The server admitted a different identity."
                }
                require(OwnerTransferPolicy.isKnownRole(admitted.role)) {
                    "The server returned an unknown server role."
                }
                val authInfo = client.serverInfo()
                require(authInfo.serverId.equals(info.serverId, ignoreCase = true) &&
                    authInfo.fingerprint.equals(info.fingerprint, ignoreCase = true) &&
                    (expectedServerId == null ||
                        authInfo.serverId.equals(expectedServerId, ignoreCase = true))
                ) {
                    "The server identity changed during admission."
                }
                tlsFingerprint = verifyServerInfoLocked(
                    client,
                    baseUrl,
                    authInfo,
                    allowServerChange = allowNewServerIdentity,
                )
                val (authenticatedInfo, auth) = authenticatePreferredLocked(
                    client = client,
                    id = id,
                    baseUrl = baseUrl,
                    info = authInfo,
                    pinnedFingerprint = tlsFingerprint,
                    allowServerChange = allowNewServerIdentity,
                )
                stopPolling()
                sessions.values.forEach { runCatching { it.close() } }
                sessions.clear()
                api = client
                val snapshots = if (addingServer) {
                    current.serverStates + (previousServerId to previousSnapshot)
                } else {
                    current.serverStates
                }
                current = current.copy(
                    activeServerId = authenticatedInfo.serverId,
                    serverStates = snapshots,
                    mlsState = "",
                    serverUrl = baseUrl,
                    serverName = serverDisplayName(baseUrl),
                    serverIdHex = authenticatedInfo.serverId,
                    serverFingerprintHex = authenticatedInfo.fingerprint,
                    tlsFingerprintHex = tlsFingerprint,
                    tlsPinSource = if (tlsFingerprint.isBlank()) {
                        TlsPinSource.NONE
                    } else {
                        recordedPinSource
                    },
                    serverRole = admitted.role,
                    serverProfileVersion = 0,
                    serverAvatarId = "",
                    serverAvatarHash = "",
                    serverAvatarPath = "",
                    token = auth.token,
                    tokenExpiresAt = auth.expiresAt,
                    prekeys = materialV2?.let { materialV2ToStored(it, now) }
                        ?: materialToStored(material!!, now),
                    pendingPrekeys = null,
                    nextPrekeyId = signedPrekeyId + 2,
                    nextPqPrekeyId = if (pqSupported) {
                        pqOpkCounter(pqOpkId(pqSpkId + 1)) + PQ_OPK_BATCH_SIZE
                    } else {
                        current.nextPqPrekeyId
                    },
                    serverPqxdh = pqSupported,
                    onboardingComplete = true,
                    contacts = emptyList(),
                    messages = emptyList(),
                    groups = emptyList(),
                    groupEventsByGroup = emptyMap(),
                    pinnedMessageIdsByConversation = emptyMap(),
                    blockedPeerIds = emptyList(),
                    mutedPeerIds = emptyList(),
                    mutedUntilByPeer = emptyMap(),
                    archivedPeerIds = emptyList(),
                    disappearingByPeer = emptyMap(),
                    lastProcessedSeq = 0,
                    lastAckedSeq = 0,
                    sessions = emptyList(),
                    pendingSends = emptyList(),
                    pendingProfilePeers = emptyList(),
                    profileSyncPending = false,
                    backgroundSync = false,
                )
                reloadMlsHandleLocked()
                activeChatPeer = null
                typingPeers.clear()
                failedEnvelopeAttempts.clear()
                identityVerifiedThisProcess = false
                lastGroupSync = 0
                lastAvatarRepair = 0
                pinRotation = null
                pinRotationDismissed = false
                error = null
                syncError = null
                connected = true
                lastServerProfileSync = 0
                pushRegistrationMemo.invalidate()
                persistLocked()
                publishLocked()
                startPollingLocked()
            } catch (failure: Exception) {
                if (failure is TlsPinMismatchException) {
                    handlePinMismatchLocked(failure)
                }
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /**
     * Probes a new transport address for the active saved server without
     * changing any state.
     *
     * The probe trusts an unknown certificate so a relay whose FRP node
     * changed can be reviewed. The signed hello must still derive the exact
     * stored server ID and fingerprint, and the advertised TLS fingerprint
     * must match the certificate actually presented. The old address is never
     * contacted.
     */
    suspend fun previewServerAddress(rawUrl: String): ServerAddressPreview = mutex.withLock {
        previewServerAddressLocked(rawUrl)
    }

    private suspend fun previewServerAddressLocked(rawUrl: String): ServerAddressPreview {
        require(current.serverUrl.isNotBlank() && current.serverIdHex.isNotBlank()) {
            "Add a server before changing its address."
        }
        require(current.serverFingerprintHex.isNotBlank()) {
            "The saved server identity is incomplete. Remove it and add the server again."
        }
        val candidate = serverAddressCandidate(
            rawUrl = rawUrl,
            currentUrl = current.serverUrl,
            currentServerId = current.serverIdHex,
            savedServers = current.serverStates,
        )
        requireServerAddressChangeAllowed(candidate)
        val baseUrl = candidate.normalizedUrl
        val client = SynaApi(
            baseUrl = baseUrl,
            pinnedTlsFingerprint = null,
            allowUnknownCertificate = isHttpsServerUrl(baseUrl),
        )
        // Bind this probe to fresh randomness. A recorded hello from an earlier
        // preview or apply cannot be replayed for this address check, and the
        // apply path re-probes with a new challenge instead of reusing a
        // reviewed one.
        val clientChallengeHex = secureRandomBytes(32).toHex()
        val info = client.serverInfo(clientChallengeHex)
        val tlsFingerprint = try {
            val verified = verifyServerInfoLocked(
                client,
                baseUrl,
                info,
                clientChallengeHex = clientChallengeHex,
            )
            // verifyServerInfoLocked returns before its key-binding check for
            // plain HTTP, but the hello still carries the server public key.
            // Bind the declared ID/fingerprint to that key here as well so an
            // HTTP-to-HTTP move cannot copy the saved fields onto a new key.
            // On HTTPS this check already ran and is intentionally repeated.
            val serverPublicKey = info.serverPub.hexToBytes()
            try {
                requireServerIdentityBinding(
                    serverPublicKey = serverPublicKey,
                    declaredServerId = info.serverId,
                    declaredFingerprint = info.fingerprint,
                    storedServerId = current.serverIdHex,
                    storedFingerprint = current.serverFingerprintHex,
                )
            } finally {
                serverPublicKey.wipe()
            }
            verified
        } catch (failure: IllegalStateException) {
            throw mapServerAddressIdentityFailure(info, failure)
        }
        val newTlsFingerprint = tlsFingerprint.lowercase()
        if (!candidate.plainHttp && newTlsFingerprint.isBlank()) {
            throw IllegalStateException("The TLS handshake did not provide a certificate.")
        }
        val storedTlsFingerprint =
            normalizeTlsFingerprint(current.tlsFingerprintHex).orEmpty()
        return ServerAddressPreview(
            serverUrl = baseUrl,
            serverIdHex = info.serverId.lowercase(),
            storedServerIdHex = current.serverIdHex.lowercase(),
            serverFingerprintHex = info.fingerprint.lowercase(),
            storedServerFingerprintHex = current.serverFingerprintHex.lowercase(),
            storedTlsFingerprintHex = storedTlsFingerprint,
            tlsFingerprintHex = newTlsFingerprint,
            tlsChanged = serverAddressTlsFingerprintChanged(
                storedTlsFingerprintHex = storedTlsFingerprint,
                newTlsFingerprintHex = newTlsFingerprint,
                currentServerUrl = current.serverUrl,
                newServerUrl = baseUrl,
            ),
            plainHttp = candidate.plainHttp,
            serverName = current.serverName.ifBlank { serverDisplayName(baseUrl) },
        )
    }

    /**
     * Changes the transport address of the active saved server to a previously
     * reviewed address.
     *
     * The preview is re-run under the repository mutex and the reviewed URL,
     * server ID, and TLS fingerprint must still match before anything is
     * written. A changed certificate needs [acceptTlsChange]; a different
     * server identity is always refused. The new state is persisted before the
     * old API client or active state is replaced and before polling stops, so a
     * persist failure leaves the old connection intact. After commit, an
     * authentication failure keeps the new address and restarts polling; the
     * person sees that reconnecting will retry.
     *
     * Local history, identity, token, contacts, groups, sessions, drafts, pins,
     * pending sends, and unread state are untouched. The old address is not
     * required for the change, but its UnifiedPush endpoint is unregistered on
     * a best-effort basis after commit.
     */
    suspend fun changeServerAddress(
        rawUrl: String,
        expectedServerUrl: String,
        expectedServerIdHex: String,
        expectedTlsFingerprintHex: String,
        acceptTlsChange: Boolean,
    ) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        require(expectedServerIdHex.isNotBlank()) {
            "Check the new server address before saving it."
        }
        require(expectedServerUrl.isNotBlank()) {
            "Check the new server address before saving it."
        }
        require(current.serverIdHex.equals(expectedServerIdHex, ignoreCase = true)) {
            "The saved server changed. Check the new address again."
        }
        // A repeated apply for the address, identity, and pin already saved is
        // success, not the preview's same-address error.
        if (serverAddressChangeIsNoOp(
                currentServerUrl = current.serverUrl,
                currentServerIdHex = current.serverIdHex,
                currentTlsFingerprintHex = current.tlsFingerprintHex,
                expectedServerUrl = expectedServerUrl,
                expectedServerIdHex = expectedServerIdHex,
                expectedTlsFingerprintHex = expectedTlsFingerprintHex,
            )
        ) {
            error = null
            notice = "This server already uses that address. Nothing changed."
            publishLocked()
            startPollingLocked()
            return@withLock
        }
        val previousServerUrl = current.serverUrl
        val previousServerIdHex = current.serverIdHex
        val previousTlsFingerprintHex = current.tlsFingerprintHex
        val previousToken = current.token
        withBusyLocked("Checking the new server address…") {
            try {
                val preview = previewServerAddressLocked(rawUrl)
                if (!serverAddressReviewMatches(
                        preview = preview,
                        expectedServerUrl = expectedServerUrl,
                        expectedServerIdHex = expectedServerIdHex,
                        expectedTlsFingerprintHex = expectedTlsFingerprintHex,
                    )
                ) {
                    throw IllegalStateException(
                        "The server identity or certificate changed after you checked it. " +
                            "Check the new address again before saving.",
                    )
                }
                val newTlsFingerprint = if (preview.plainHttp) "" else preview.tlsFingerprintHex
                val newServerName = current.serverName.takeIf { it.isNotBlank() }
                    ?: serverDisplayName(preview.serverUrl)
                val client = SynaApi(
                    baseUrl = preview.serverUrl,
                    pinnedTlsFingerprint = normalizeTlsFingerprint(newTlsFingerprint),
                    allowUnknownCertificate = newTlsFingerprint.isBlank(),
                )
                val result = applyServerAddressChange(
                    state = current,
                    preview = preview,
                    expectedServerUrl = expectedServerUrl,
                    expectedServerIdHex = expectedServerIdHex,
                    expectedTlsFingerprintHex = expectedTlsFingerprintHex,
                    acceptTlsChange = acceptTlsChange,
                    persist = { next -> saveStateLocked(next) },
                    install = { next ->
                        stopPolling()
                        current = next
                        api = client
                        identityVerifiedThisProcess = false
                        connected = false
                        pinRotation = null
                        pinRotationDismissed = false
                        error = null
                        syncError = null
                        pushRegistrationMemo.invalidate()
                    },
                    onCommitted = {
                        scheduleLegacyPushUnregister(
                            serverUrl = previousServerUrl,
                            serverIdHex = previousServerIdHex,
                            tlsFingerprintHex = previousTlsFingerprintHex,
                            token = previousToken,
                        )
                    },
                    restartPolling = { startPollingLocked() },
                    reconnect = {
                        ensureAuthLocked(client, id)
                        connected = true
                        error = null
                        syncError = null
                        lastServerProfileSync = 0
                        persistLocked()
                    },
                    describeError = ::displayError,
                )
                if (result == ServerAddressApplyResult.NoOp) {
                    error = null
                    notice = "This server already uses that address. Nothing changed."
                } else {
                    notice = "Server address changed. Reconnected to " +
                        newServerName + ". Previously shared setup and group invite links still " +
                        "use the old address; generate new links before sharing."
                }
                publishLocked()
                startPollingLocked()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ServerAddressReconnectFailure) {
                val message = (failure.message
                    ?: "The new address was saved, but reconnecting failed. " +
                        "Reconnecting will retry.") +
                    " Previously shared setup and group invite links still use the old " +
                    "address; generate new links before sharing."
                connected = false
                error = message
                syncError = message
                publishLocked()
                throw IllegalStateException(message, failure.cause)
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /**
     * Acknowledges the one-time warning that setup and group invite links
     * created before the address change still use the old address.
     *
     * Existing invites are kept on the relay; the app never revokes them
     * silently.
     */
    suspend fun dismissInviteLinksMayBeStale() = mutex.withLock {
        if (!current.inviteLinksMayBeStale) return@withLock
        val activeId = current.activeServerId.trim()
        val activeServerIdHex = current.serverIdHex.trim()
        current = current.copy(
            inviteLinksMayBeStale = false,
            serverStates = current.serverStates.mapValues { (key, snapshot) ->
                val belongsToActive = activeId.isNotBlank() &&
                    (key.trim().equals(activeId, ignoreCase = true) ||
                        snapshot.serverIdHex.trim().equals(activeId, ignoreCase = true)) ||
                    activeServerIdHex.isNotBlank() &&
                    (key.trim().equals(activeServerIdHex, ignoreCase = true) ||
                        snapshot.serverIdHex.trim().equals(activeServerIdHex, ignoreCase = true))
                if (belongsToActive && snapshot.inviteLinksMayBeStale) {
                    snapshot.copy(inviteLinksMayBeStale = false)
                } else {
                    snapshot
                }
            },
        )
        persistLocked()
        publishLocked()
    }

    /**
     * A different signed server identity is never accepted by the address
     * change flow. The message points at Add server because only the explicit
     * claim flow may bind a new server to this identity.
     */
    private fun mapServerAddressIdentityFailure(
        info: ServerInfoDto,
        failure: IllegalStateException,
    ): IllegalStateException {
        val message = failure.message.orEmpty()
        val identityMismatch = message.contains("different Syna server") ||
            message.contains("identity fingerprint changed") ||
            message.contains("public key does not match the server identity saved") ||
            message.contains("public key does not match the fingerprint saved") ||
            !info.serverId.equals(current.serverIdHex, ignoreCase = true) ||
            !info.fingerprint.equals(current.serverFingerprintHex, ignoreCase = true)
        return if (identityMismatch) {
            IllegalStateException(
                "That address belongs to a different Syna server. Use \"Add server\" to add " +
                    "it instead. The saved server was not changed.",
            )
        } else {
            failure
        }
    }

    /**
     * Best-effort removal of this app's UnifiedPush endpoint from the relay
     * address that was just replaced.
     *
     * Runs off the address-change path and ignores failure, so an old relay
     * that is offline or already gone cannot delay or undo the change. The old
     * token is used only for this cleanup request.
     */
    private fun scheduleLegacyPushUnregister(
        serverUrl: String,
        serverIdHex: String,
        tlsFingerprintHex: String,
        token: String,
    ) {
        val target = pushRegistrationCleanupTarget(
            serverUrl = serverUrl,
            tlsFingerprintHex = tlsFingerprintHex,
            token = token,
        ) ?: return
        val sessionKey = serverIdHex.takeIf { it.isNotBlank() }?.let { id ->
            pushRegistrationServerSessionKey(target.serverUrl, id)
        }
        scope.launch(Dispatchers.IO) {
            val removed = runCatching {
                SynaApi(
                    baseUrl = target.serverUrl,
                    pinnedTlsFingerprint = target.tlsFingerprintHex.takeIf { it.isNotBlank() },
                    allowUnknownCertificate = target.tlsFingerprintHex.isBlank(),
                ).unregisterPush(target.token)
            }.isSuccess
            if (removed && sessionKey != null) {
                pushRegistrationMemo.invalidateServer(sessionKey)
            }
        }
    }

    suspend fun switchServer(serverIdHex: String) = mutex.withLock {
        if (serverIdHex == current.serverIdHex && serverIdHex.isNotBlank()) return@withLock
        val target = current.serverStates[serverIdHex]
            ?: throw IllegalArgumentException("That server is not saved on this device.")
        val previousId = current.serverIdHex
        val previousState = current.toServerState()
        val snapshots = if (previousId.isNotBlank()) {
            current.serverStates + (previousId to current.toServerState())
        } else {
            current.serverStates
        }
        stopPolling()
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        api = null
        identityVerifiedThisProcess = false
        lastGroupSync = 0
        lastServerProfileSync = 0
        lastAvatarRepair = 0
        activeChatPeer = null
        typingPeers.clear()
        failedEnvelopeAttempts.clear()
        pinRotation = null
        pinRotationDismissed = false
        current = current
            .copy(serverStates = snapshots, activeServerId = serverIdHex)
            .withServerState(target)
        reloadMlsHandleLocked()
        restoreSessionsLocked()
        api = SynaApi(
            current.serverUrl,
            pinnedTlsFingerprint = normalizeTlsFingerprint(current.tlsFingerprintHex),
            allowUnknownCertificate = current.tlsFingerprintHex.isBlank(),
        )
        connected = false
        error = null
        syncError = null
        // Relay push registration is per saved server: pushRegistrationKey()
        // includes this server's URL and id. The app-wide UnifiedPush endpoint
        // intentionally stays registered because an inactive background-sync
        // server may still need to wake the app. The memo is dropped so the
        // newly active relay gets its own registration on the next auth sync.
        pushRegistrationMemo.invalidate()
        persistLocked()
        publishLocked()
        startPollingLocked()
        // A relay that is not opted into background sync has no reason to keep
        // this app's wake endpoint. Remove it so switching servers does not
        // leave a live capability on a relay the app no longer polls. A relay
        // with background sync must keep it; switching back re-registers the
        // endpoint through the normal auth sync either way.
        if (!previousState.backgroundSync &&
            previousState.serverUrl.isNotBlank() &&
            previousState.token.isNotBlank()
        ) {
            val removedUrl = previousState.serverUrl
            val removedToken = previousState.token
            val removedPins = previousState.tlsFingerprintHex
            scope.launch(Dispatchers.IO) {
                if (runCatching {
                        SynaApi(
                            removedUrl,
                            pinnedTlsFingerprint = removedPins.takeIf { it.isNotBlank() },
                            allowUnknownCertificate = removedPins.isBlank(),
                        ).unregisterPush(removedToken)
                    }.isSuccess
                ) {
                    pushRegistrationMemo.invalidateServer(
                        pushRegistrationServerSessionKey(removedUrl, previousState.serverIdHex),
                    )
                }
            }
        }
    }

    suspend fun setBackgroundSync(enabled: Boolean) = setServerBackgroundSync(
        current.serverIdHex,
        enabled,
    )

    suspend fun listMembers(): List<ServerMemberSummary> = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can view the member directory.")
        }
        ensureAuthLocked(client, id)
        client.listMembers(current.token).map { dto ->
            ServerMemberSummary(
                synaIdHex = dto.synaId.lowercase(),
                role = dto.role,
                createdAt = dto.createdAt,
                displayName = dto.displayName,
                avatarIdHex = dto.avatarId.orEmpty(),
                avatarHashHex = dto.avatarHash.orEmpty(),
            )
        }
    }

    suspend fun listBans(): List<BannedUser> = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can manage bans.")
        }
        ensureAuthLocked(client, id)
        client.listBans(current.token).map { dto ->
            BannedUser(
                synaIdHex = dto.synaId,
                bannedBy = dto.bannedBy,
                createdAt = dto.createdAt,
                reason = dto.reason,
            )
        }
    }

    suspend fun createBan(synaIdInput: String, reason: String?) = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can manage bans.")
        }
        ensureAuthLocked(client, id)
        val target = normalizeSynaId(synaIdInput)
        client.createBan(current.token, target, reason?.trim()?.takeIf { it.isNotEmpty() })
        notice = "Syna ID banned."
        persistLocked()
        publishLocked()
    }

    suspend fun unban(synaIdHex: String) = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can manage bans.")
        }
        ensureAuthLocked(client, id)
        client.deleteBan(current.token, synaIdHex)
        notice = "Ban removed."
        persistLocked()
        publishLocked()
    }

    suspend fun createInvite(): CreatedInvite = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can create invites.")
        }
        ensureAuthLocked(client, id)
        val dto = client.createInvite(current.token)
        CreatedInvite(
            inviteId = dto.inviteId,
            code = dto.code,
            link = buildSetupLink(
                serverUrl = current.serverUrl,
                code = dto.code,
                setupMode = false,
                tlsFingerprint = current.tlsFingerprintHex.takeIf { it.isNotBlank() },
                inviteId = dto.inviteId,
            ),
            expiresAt = dto.expiresAt,
            maxUses = dto.maxUses,
        )
    }

    suspend fun listInvites(): List<InviteSummary> = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can manage invites.")
        }
        ensureAuthLocked(client, id)
        client.listInvites(current.token).map { dto ->
            InviteSummary(
                inviteId = dto.inviteId,
                createdAt = dto.createdAt,
                expiresAt = dto.expiresAt,
                maxUses = dto.maxUses,
                uses = dto.uses,
                status = dto.status,
            )
        }
    }

    suspend fun revokeInvite(inviteId: String) = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can manage invites.")
        }
        ensureAuthLocked(client, id)
        client.revokeInvite(current.token, inviteId)
    }

    private fun requireGroupInviteManager(
        group: StoredGroup,
        selfIdHex: String,
        action: String,
    ) {
        val role = GroupPermissions.roleOf(group.members, selfIdHex)
        if (!GroupPermissions.canManageInvites(role)) {
            throw IllegalStateException("Only the group owner or an admin can $action.")
        }
    }

    /**
     * Creates a group invite link. Only the group owner or an admin may do this.
     *
     * The link never grants membership: redeeming it creates a pending join
     * request that an owner or admin must approve before the usual signed/MLS add.
     */
    suspend fun createGroupInvite(
        groupIdHex: String,
        expiresInMs: Long? = null,
        maxUses: Int? = null,
    ): CreatedGroupInvite = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        requireGroupInviteManager(group, id.synaIdHex(), "create invite links")
        ensureAuthLocked(client, id)
        val dto = client.createGroupInvite(
            groupIdHex = group.groupIdHex,
            token = current.token,
            expiresInMs = expiresInMs?.coerceIn(1L, GroupInviteOptions.ttlMs(GroupInviteOptions.MAX_TTL_DAYS)),
            maxUses = GroupInviteOptions.normalizeUses(maxUses ?: GroupInviteOptions.DEFAULT_USES),
        )
        CreatedGroupInvite(
            inviteId = dto.inviteId,
            code = dto.code,
            link = buildGroupInviteLink(
                serverUrl = current.serverUrl,
                groupIdHex = group.groupIdHex,
                code = dto.code,
                tlsFingerprint = current.tlsFingerprintHex.takeIf { it.isNotBlank() },
                ownerIdHex = group.ownerIdHex,
            ),
            expiresAt = dto.expiresAt,
            maxUses = dto.maxUses,
            createdAt = dto.createdAt,
        )
    }

    suspend fun listGroupInvites(groupIdHex: String): List<GroupInviteSummary> = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        requireGroupInviteManager(group, id.synaIdHex(), "list invite links")
        ensureAuthLocked(client, id)
        client.listGroupInvites(group.groupIdHex, current.token).map { dto ->
            GroupInviteSummary(
                inviteId = dto.inviteId,
                createdAt = dto.createdAt,
                expiresAt = dto.expiresAt,
                maxUses = dto.maxUses,
                uses = dto.uses,
                status = dto.status,
            )
        }
    }

    suspend fun revokeGroupInvite(groupIdHex: String, inviteId: String) = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        requireGroupInviteManager(group, id.synaIdHex(), "revoke invite links")
        ensureAuthLocked(client, id)
        client.revokeGroupInvite(group.groupIdHex, inviteId, current.token)
    }

    /**
     * Redeems an invite link or bare code into a pending join request.
     *
     * A full link is checked against the connected server URL and stored TLS
     * pin before any request; it can never switch servers. A bare code needs a
     * group ID because only a group owner or admin knows which relay group it
     * belongs to.
     */
    suspend fun redeemGroupInvite(
        input: String,
        groupIdHint: String? = null,
    ): GroupInviteRedemption = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val entry = parseGroupInviteEntry(input)
            ?: throw IllegalArgumentException(
                "Paste a valid group invite link or 10-character invite code.",
            )
        var trustedOwnerId: String? = null
        val (groupIdHex, code) = when (entry) {
            is GroupInviteEntry.Link -> {
                validateGroupInviteForServer(
                    entry.link,
                    current.serverUrl,
                    current.tlsFingerprintHex,
                )?.let { throw IllegalArgumentException(it) }
                trustedOwnerId = entry.link.ownerIdHex
                entry.link.groupIdHex to entry.link.code
            }
            is GroupInviteEntry.Code -> {
                val hint = groupIdHint?.trim()?.lowercase().orEmpty()
                if (!isHex32(hint)) {
                    throw IllegalArgumentException(
                        "Paste the full invite link, or enter the group ID with the code.",
                    )
                }
                hint to entry.code
            }
        }
        ensureAuthLocked(client, id)
        val dto = client.redeemGroupInvite(groupIdHex, code, current.token)
        if (trustedOwnerId != null &&
            !trustedOwnerId.equals(dto.ownerId, ignoreCase = true)
        ) {
            throw IllegalStateException(
                "The server returned a different group owner than the invite link.",
            )
        }
        if (trustedOwnerId != null && isHex32(dto.groupId)) {
            current = current.copy(
                trustedGroupOwnerIds = current.trustedGroupOwnerIds +
                    (dto.groupId.lowercase() to trustedOwnerId.lowercase()),
            )
            persistLocked()
            publishLocked()
        }
        GroupInviteRedemption(
            groupIdHex = dto.groupId,
            name = dto.name,
            ownerIdHex = dto.ownerId,
            requestId = dto.requestId,
            status = dto.status,
        )
    }

    suspend fun listGroupJoinRequests(
        groupIdHex: String,
        includeDecided: Boolean = false,
    ): List<GroupJoinRequest> = mutex.withLock {
        val (client, group) = joinRequestReviewContextLocked(groupIdHex)
        fetchGroupJoinRequestsLocked(client, group, includeDecided)
    }

    /**
     * Lists only the requests an owner or admin still has to act on: pending
     * requests, plus approved requests whose target is not yet in the signed
     * membership.
     *
     * Decided requests are fetched with the server's `all` filter, so the
     * server keeps an approved request available after the manager reopens the
     * sheet or reconnects. Rejected and expired requests are never returned
     * for action.
     */
    suspend fun listGroupJoinRequestsForReview(
        groupIdHex: String,
    ): List<GroupJoinRequest> = mutex.withLock {
        val (client, group) = joinRequestReviewContextLocked(groupIdHex)
        actionableGroupJoinRequests(
            fetchGroupJoinRequestsLocked(client, group, includeDecided = true),
            group,
        )
    }

    private suspend fun joinRequestReviewContextLocked(
        groupIdHex: String,
    ): Pair<SynaApi, StoredGroup> {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        requireGroupInviteManager(group, id.synaIdHex(), "review join requests")
        ensureAuthLocked(client, id)
        return client to group
    }

    private suspend fun fetchGroupJoinRequestsLocked(
        client: SynaApi,
        group: StoredGroup,
        includeDecided: Boolean,
    ): List<GroupJoinRequest> = client.listGroupJoinRequests(
        groupIdHex = group.groupIdHex,
        token = current.token,
        status = if (includeDecided) "all" else "pending",
    ).map { dto ->
        GroupJoinRequest(
            requestId = dto.requestId,
            groupIdHex = dto.groupId,
            synaIdHex = dto.synaId,
            inviteId = dto.inviteId,
            createdAt = dto.createdAt,
            status = dto.status,
            decidedBy = dto.decidedBy,
            decidedAt = dto.decidedAt,
        )
    }

    /**
     * Approves a join request, then adds the member through the existing
     * KeyPackage/MLS path.
     *
     * The server approval is deliberately separate from membership: it only
     * records the owner's or admin's decision. If the MLS add then fails, the
     * request stays approved and the manager can retry with Add member.
     */
    suspend fun approveGroupJoinRequest(
        groupIdHex: String,
        requestId: String,
    ): String {
        var alreadyMember = false
        val target = mutex.withLock {
            val client = api ?: throw IllegalStateException("Connect to the server first.")
            val id = identity ?: throw IllegalStateException("Create your identity first.")
            val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
            requireGroupInviteManager(group, id.synaIdHex(), "approve join requests")
            ensureAuthLocked(client, id)
            val decision = client.approveGroupJoinRequest(group.groupIdHex, requestId, current.token)
            alreadyMember = group.hasMember(decision.synaId)
            notice = if (alreadyMember) {
                "Join request approved; that identity is already a member."
            } else {
                "Join request approved."
            }
            persistLocked()
            publishLocked()
            decision.synaId
        }
        if (alreadyMember) return target
        try {
            addMemberToGroup(groupIdHex, target)
        } catch (failure: Exception) {
            throw IllegalStateException(
                "The request was approved, but adding the member failed. " +
                    "Retry with Add member. ${failure.message.orEmpty()}".trim(),
                failure,
            )
        }
        return target
    }

    /**
     * Retries the member add for an already-approved join request. This never
     * calls the approve endpoint again; the server decision is already final.
     * A failure leaves the approved request available for another retry.
     */
    suspend fun retryAddApprovedGroupJoinRequest(
        groupIdHex: String,
        targetSynaIdHex: String,
    ): String {
        val target = normalizeSynaId(targetSynaIdHex)
        addMemberToGroup(groupIdHex, target)
        return target
    }

    suspend fun rejectGroupJoinRequest(groupIdHex: String, requestId: String) = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        requireGroupInviteManager(group, id.synaIdHex(), "reject join requests")
        ensureAuthLocked(client, id)
        client.rejectGroupJoinRequest(group.groupIdHex, requestId, current.token)
        notice = "Join request rejected."
        persistLocked()
        publishLocked()
    }

    /**
     * Transfers the relay owner role to an existing member.
     *
     * The server applies the change immediately. Tokens are identity-bound, so
     * both sides keep working; this client demotes itself locally on success
     * and the promoted member learns its new role from `GET /v1/me`.
     * Group ownership is separate and is not changed.
     */
    suspend fun transferServerOwnership(targetSynaId: String) = mutex.withLock {
        val client = api ?: throw IllegalStateException("Connect to the server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        if (current.serverRole != "owner") {
            throw IllegalStateException("Only the server owner can transfer ownership.")
        }
        if (current.serverIdHex.isBlank()) {
            throw IllegalStateException("Reconnect to the server before transferring ownership.")
        }
        val selfId = id.synaIdHex()
        val target = normalizeSynaId(targetSynaId)
        OwnerTransferPolicy.validateTarget(target, selfId)?.let {
            throw IllegalArgumentException(it)
        }
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val timestamp = nowMs()
                val nonceHex = secureRandomBytes(32).toHex()
                val signatureHex = signOwnerTransfer(
                    id,
                    current.serverIdHex,
                    target,
                    timestamp.toULong(),
                    nonceHex,
                )
                val response = client.transferServerOwnership(
                    token = current.token,
                    synaIdHex = target,
                    timestamp = timestamp,
                    nonceHex = nonceHex,
                    signatureHex = signatureHex,
                )
                require(response.ownerId.equals(target, ignoreCase = true)) {
                    "The server reported a different new owner."
                }
                require(response.previousOwnerId.equals(selfId, ignoreCase = true)) {
                    "The server reported a different previous owner."
                }
                current = current.copy(serverRole = OwnerTransferPolicy.roleAfterTransfer())
                error = null
                notice = "Ownership transferred to ${synaIdHuman(target)}. " +
                    "You are now a member; only the new owner can transfer it back."
                persistLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /** Removes an inactive server snapshot from this device. */
    suspend fun removeServer(serverIdHex: String) = mutex.withLock {
        val activeId = current.serverIdHex.ifBlank { current.activeServerId }
        if (serverIdHex == activeId) {
            throw IllegalStateException("Switch to another server before removing this one.")
        }
        val removed = current.serverStates[serverIdHex]
            ?: throw IllegalStateException("Unknown server.")
        val removedServerId = removed.serverIdHex.ifBlank { serverIdHex }
        val removedConversationIds = conversationIdsFor(removed)
        val removedUploads = removed.pendingAttachmentUploads.toList()
        current = current.copy(serverStates = current.serverStates - serverIdHex)
        withContext(Dispatchers.IO) {
            // This server's whole namespace is leaving with it; other servers'
            // same-looking blob ids live in different directories.
            removedUploads.forEach { upload ->
                localAttachments.deleteUploadStaging(upload.uploadId, removedServerId)
            }
            localAttachments.wipeServer(removedServerId)
        }
        DeliveryNotifications.clearServer(appContext, removedServerId, removedConversationIds)
        // The endpoint and any resumable reservations are per relay. Remove
        // them from the server being forgotten when the snapshot still has a
        // usable token; every call is idempotent/best effort.
        val removedUrl = removed.serverUrl
        val removedToken = removed.token
        if (removedUrl.isNotBlank() && removedToken.isNotBlank()) {
            val pins = removed.tlsFingerprintHex
            scope.launch(Dispatchers.IO) {
                val client = runCatching {
                    SynaApi(
                        removedUrl,
                        pinnedTlsFingerprint = pins.takeIf { it.isNotBlank() },
                        allowUnknownCertificate = pins.isBlank(),
                    )
                }.getOrNull()
                if (client != null) {
                    removedUploads.forEach { upload ->
                        val plan = planPendingUploadCancellation(
                            upload,
                            PendingUploadCancelReason.Discarded,
                        )
                        if (plan == PendingUploadCancelPlan.Cancel) {
                            cancelBlobReservationBestEffort {
                                client.cancelBlob(upload.blobId, upload.uploadToken)
                            }
                        }
                    }
                    if (runCatching { client.unregisterPush(removedToken) }.isSuccess) {
                        pushRegistrationMemo.invalidateServer(
                            pushRegistrationServerSessionKey(removedUrl, removedServerId),
                        )
                    }
                }
            }
        }
        error = null
        notice = "Removed ${removed.serverName.ifBlank { removed.serverUrl }} from this device."
        persistLocked()
        publishLocked()
    }

    suspend fun setServerBackgroundSync(serverIdHex: String, enabled: Boolean) = mutex.withLock {
        if (serverIdHex.isBlank()) return@withLock
        if (serverIdHex == current.serverIdHex) {
            current = current.copy(backgroundSync = enabled)
        } else {
            val target = current.serverStates[serverIdHex] ?: return@withLock
            current = current.copy(
                serverStates = current.serverStates +
                    (serverIdHex to target.copy(backgroundSync = enabled)),
            )
        }
        persistLocked()
        publishLocked()
        if (foreground || serviceActive) {
            val anyBackgroundServer = current.serverStates.values.any {
                it.backgroundSync && it.serverIdHex.isNotBlank() && it.serverIdHex != current.serverIdHex
            }
            if (!enabled && !anyBackgroundServer) {
                backgroundSyncJob?.cancel()
                backgroundSyncJob = null
            } else {
                startBackgroundSyncLocked()
            }
        }
    }

    /**
     * Fetches and verifies a contact's signed prekey bundle without adding them.
     * The UI must show this preview and call [addContact] only after confirmation.
     */
    suspend fun previewContact(input: String): ContactPreview = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val peerId = normalizeSynaId(input)
        if (peerId == id.synaIdHex()) {
            throw IllegalArgumentException("That is your own Syna ID.")
        }
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val existing = current.contactFor(peerId)
                val bundle = client.fetchBundle(peerId, current.token)
                try {
                    val peer = verifyPeerPrekeyBundle(bundle, current.serverIdHex, nowMs().toULong())
                    val avatar = resolveAvatarLocked(
                        client,
                        peer.synaIdHex,
                        peer.avatarId,
                        peer.avatarHash,
                        existing,
                    )
                    ContactPreview(
                        synaIdHex = peer.synaIdHex,
                        synaIdHuman = peer.synaIdHuman,
                        displayName = peer.displayName,
                        avatarPath = avatar.path,
                        signingPublic = peer.signingPublic.toBase64Url(),
                        profileVersion = peer.profileVersion.toLong(),
                        alreadyContact = existing != null && !existing.hidden,
                    )
                } finally {
                    bundle.wipe()
                }
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun addContact(input: String): String = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val peerId = normalizeSynaId(input)
        if (peerId == id.synaIdHex()) {
            throw IllegalArgumentException("That is your own Syna ID.")
        }
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val existing = current.contactFor(peerId)
                val bundle = client.fetchBundle(peerId, current.token)
                val bundleBytes = bundle
                try {
                    val peer = verifyPeerPrekeyBundle(bundleBytes, current.serverIdHex, nowMs().toULong())
                    val avatar = resolveAvatarLocked(
                        client,
                        peer.synaIdHex,
                        peer.avatarId,
                        peer.avatarHash,
                        existing,
                    )
                    upsertContactLocked(
                        peer.synaIdHex,
                        peer.displayName,
                        peer.synaIdHuman,
                        peer.signingPublic.toBase64Url(),
                        avatar.id,
                        avatar.hash,
                        avatar.path,
                        peer.profileVersion.toLong(),
                        pqSignatures = peer.pqSignatures,
                        identityDocument = peer.identityDocument,
                        visible = true,
                    )
                    error = null
                    notice = if (existing == null || existing.hidden) {
                        "${peer.displayName} added."
                    } else {
                        "Contact refreshed."
                    }
                    persistLocked()
                    publishLocked()
                } finally {
                    bundleBytes.wipe()
                }
                peerId
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun refreshContact(peerIdHex: String) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val existing = current.contactFor(peerIdHex)
            ?: throw IllegalStateException("Add this contact first.")
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val bundle = client.fetchBundle(peerIdHex, current.token)
                try {
                    val peer = verifyPeerPrekeyBundle(bundle, current.serverIdHex, nowMs().toULong())
                    val avatar = resolveAvatarLocked(
                        client,
                        peer.synaIdHex,
                        peer.avatarId,
                        peer.avatarHash,
                        existing,
                    )
                    upsertContactLocked(
                        peer.synaIdHex,
                        peer.displayName,
                        peer.synaIdHuman,
                        peer.signingPublic.toBase64Url(),
                        avatar.id,
                        avatar.hash,
                        avatar.path,
                        peer.profileVersion.toLong(),
                        pqSignatures = peer.pqSignatures,
                        identityDocument = peer.identityDocument,
                        visible = true,
                    )
                    error = null
                    notice = "Profile refreshed."
                    if (BuildConfig.DEBUG) Log.d(TAG, "Refreshed contact profile $peerIdHex")
                    persistLocked()
                    publishLocked()
                } finally {
                    bundle.wipe()
                }
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun sendMessage(
        peerIdHex: String,
        text: String,
        reply: ReplyTo? = null,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        requireServerScopeLocked(
            expectedServerId,
            "This conversation belongs to another server.",
        )
        clearDraftLocked(peerIdHex)
        sendMessageLocked(peerIdHex, text, reply = reply)
    }

    /**
     * Toggles this identity's reaction to one stored message.
     *
     * The reaction is applied locally first (same emoji removes it, another emoji
     * replaces it), then sent as an encrypted control body. Direct reactions use
     * the ratchet envelope outbox; group reactions use the MLS application path.
     * Neither path appends a chat row.
     */
    suspend fun toggleReaction(
        chatIdHex: String,
        targetRef: String,
        emoji: String,
    ) = mutex.withLock {
        val target = targetRef.trim()
        require(isValidReactionTarget(target)) { "That reaction target is invalid." }
        require(isValidReactionEmoji(emoji)) { "That reaction is not supported." }
        val selfId = identity ?: throw IllegalStateException("Create your identity first.")
        val group = current.groupFor(chatIdHex)
        if (group == null) {
            current.contactFor(chatIdHex)
                ?: throw IllegalStateException("Add this contact before reacting.")
            ensureNotBlocked(chatIdHex)
        } else {
            if (group.left) throw IllegalStateException("You left this group.")
            if (!group.mlsEnabled) {
                throw IllegalStateException(
                    "This group is still setting up encryption. Try again in a moment.",
                )
            }
        }
        current.messages.firstOrNull {
            it.peerIdHex == chatIdHex &&
                it.reactionTargetRef() == target &&
                !it.isExpired()
        } ?: throw IllegalStateException(
            "That message is no longer available to react to.",
        )
        val previous = current.reactionsByMessage
        val existing = previous[target].orEmpty()
        val updated = toggleReactionForSender(existing, selfId.synaIdHex(), emoji)
        current = current.copy(
            reactionsByMessage = if (updated.isEmpty()) {
                previous - target
            } else {
                previous + (target to updated)
            },
        )
        persistLocked()
        publishLocked()
        try {
            if (group != null) {
                sendGroupReactionLocked(
                    group = group,
                    targetRef = target,
                    emoji = emoji,
                )
            } else {
                sendDirectReactionLocked(
                    chatIdHex = chatIdHex,
                    targetRef = target,
                    emoji = emoji,
                    selfId = selfId,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Nothing was queued, so the optimistic change is rolled back and
            // the caller can surface the reason.
            current = current.copy(reactionsByMessage = previous)
            error = displayError(failure)
            persistLocked()
            publishLocked()
            throw failure
        }
    }

    /**
     * Edits the text of one of this device's outgoing messages.
     *
     * Only an unexpired outgoing text message with a stable target reference can
     * be edited. The bubble is updated optimistically, then an encrypted `edit`
     * control body is sent through the same durable outbox as reactions: direct
     * chats use the ratchet envelope and MLS groups use an application message.
     * Retries reuse the exact stored ciphertext, and permanent 4xx rejections
     * drop the queue entry and surface an error.
     */
    suspend fun editMessage(messageId: String, newText: String) = mutex.withLock {
        val message = current.messages.firstOrNull { it.id == messageId }
            ?: throw IllegalStateException("That message is no longer on this device.")
        if (!message.isEditableOnThisDevice()) {
            throw IllegalStateException("Only your own unexpired text messages can be edited.")
        }
        val target = message.reactionTargetRef()
            ?: throw IllegalStateException("This message cannot be edited yet.")
        val body = newText.trim()
        require(body.isNotEmpty()) { "Write a message first." }
        require(body.codePointCount(0, body.length) <= MAX_MESSAGE_CHARS) {
            "Messages are limited to $MAX_MESSAGE_CHARS characters."
        }
        require(body.toByteArray(Charsets.UTF_8).size <= MAX_MESSAGE_BYTES) {
            "That message is too long."
        }
        val selfId = identity ?: throw IllegalStateException("Create your identity first.")
        val group = current.groupFor(message.peerIdHex)
        if (group == null) {
            current.contactFor(message.peerIdHex)
                ?: throw IllegalStateException("That contact is no longer on this device.")
            ensureNotBlocked(message.peerIdHex)
        } else {
            if (group.left) throw IllegalStateException("You left this group.")
            if (!group.mlsEnabled) {
                throw IllegalStateException(
                    "This group is still setting up encryption. Try again in a moment.",
                )
            }
        }
        val editedAt = nowMs()
        current = current.copy(
            messages = current.messages.map {
                if (it.id == messageId) it.copy(text = body, editedAt = editedAt) else it
            },
        )
        persistLocked()
        publishLocked()
        try {
            if (group != null) {
                sendGroupEditLocked(
                    group = group,
                    targetRef = target,
                    text = body,
                )
            } else {
                sendDirectEditLocked(
                    chatIdHex = message.peerIdHex,
                    targetRef = target,
                    text = body,
                    selfId = selfId,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The control body was not left queued, so roll the optimistic edit
            // back and let the caller surface the reason.
            current = current.copy(
                messages = current.messages.map {
                    if (it.id == messageId) {
                        it.copy(text = message.text, editedAt = message.editedAt)
                    } else {
                        it
                    }
                },
            )
            error = displayError(failure)
            persistLocked()
            publishLocked()
            throw failure
        }
    }

    suspend fun sendAttachment(
        peerIdHex: String,
        uri: Uri,
        reply: ReplyTo? = null,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        requireServerScopeLocked(
            expectedServerId,
            "This conversation belongs to another server.",
        )
        current.contactFor(peerIdHex)
            ?: throw IllegalStateException("Add this contact before sending a message.")
        ensureNotBlocked(peerIdHex)
        clearDraftLocked(peerIdHex)
        val source = withContext(Dispatchers.IO) { prepareAttachmentSource(uri) }
        try {
            val kind = if (source.mime.startsWith("image/")) "image" else "file"
            sendAttachmentSourceLocked(
                peerIdHex = peerIdHex,
                groupIdHex = null,
                source = source,
                kind = kind,
                durationMs = null,
                reply = reply,
            )
        } finally {
            source.cleanup()
        }
    }

    /**
     * Explicitly discards a resumable attachment upload for this server.
     *
     * The relay reservation is cancelled best-effort before the local pending
     * state, encrypted copy, and `.upload-*` staging file are removed. This is
     * idempotent: an unknown or already-finished upload ID does nothing.
     */
    suspend fun discardPendingAttachmentUpload(
        uploadId: String,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        requireServerScopeLocked(
            expectedServerId,
            "That upload belongs to another server.",
        )
        val upload = current.pendingAttachmentUploads.firstOrNull { it.uploadId == uploadId }
            ?: return@withLock
        abandonPendingUploadLocked(api, upload, PendingUploadCancelReason.Discarded)
    }

    suspend fun sendVoice(
        peerIdHex: String,
        path: String,
        durationMs: Long,
        reply: ReplyTo? = null,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        requireServerScopeLocked(
            expectedServerId,
            "This conversation belongs to another server.",
        )
        current.contactFor(peerIdHex)
            ?: throw IllegalStateException("Add this contact before sending a message.")
        ensureNotBlocked(peerIdHex)
        clearDraftLocked(peerIdHex)
        val file = File(path)
        try {
            sendAttachmentSourceLocked(
                peerIdHex = peerIdHex,
                groupIdHex = null,
                source = fileAttachmentSource(file, "audio/mp4", "voice.m4a"),
                kind = "voice",
                durationMs = durationMs,
                reply = reply,
            )
        } finally {
            runCatching { file.delete() }
        }
    }

    /**
     * Forwards one stored message to another conversation as a fresh message.
     *
     * Text is re-sent as normal text. Attachments that this device uploaded
     * reuse the existing encrypted blob and only add grants for the target;
     * attachments received from someone else are decrypted locally and
     * re-uploaded because only the blob owner may add grants. Replies and the
     * original burn/TTL settings are never copied.
     */
    suspend fun forwardMessage(
        messageId: String,
        targetIdHex: String,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        requireServerScopeLocked(
            expectedServerId,
            "This conversation belongs to another server.",
        )
        val message = current.messages.firstOrNull { it.id == messageId }
            ?: throw IllegalStateException("That message is no longer on this device.")
        if (!message.isForwardable()) {
            throw IllegalStateException("This message can't be forwarded.")
        }
        if (targetIdHex == message.peerIdHex) {
            throw IllegalStateException("Choose a different conversation.")
        }
        val group = current.groupFor(targetIdHex)
        if (group != null) {
            if (group.left) throw IllegalStateException("You left this group.")
            if (!group.mlsEnabled) {
                throw IllegalStateException(
                    "This group is still setting up encryption. Try again in a moment.",
                )
            }
        } else {
            current.contactFor(targetIdHex)
                ?: throw IllegalStateException("Add this contact before sending a message.")
            ensureNotBlocked(targetIdHex)
        }
        val attachment = message.attachment
        withBusyLocked(label = "Forwarding…") {
            try {
                if (attachment == null) {
                    val body = message.text.trim()
                    require(body.isNotEmpty()) { "This message can't be forwarded." }
                    if (group != null) {
                        val ttlMs = disappearingMsFor(targetIdHex)
                        val burnMs = burnMsFor(targetIdHex)
                        val encoded = encodeTextMessage(
                            body,
                            ttlMs.takeIf { it > 0 }?.toULong(),
                            burnMs.takeIf { it > 0 }?.toULong(),
                            null,
                            null,
                        )
                        fanOutGroupBodyLocked(
                            groupIdHex = targetIdHex,
                            bodyBytes = encoded,
                            kind = "text",
                            attachment = null,
                            text = body,
                            ttlMsOverride = ttlMs,
                            burnMsOverride = burnMs,
                            reply = null,
                        )
                    } else {
                        sendMessageLocked(targetIdHex, body, reply = null)
                    }
                } else if (message.outgoing) {
                    val local = withContext(Dispatchers.IO) {
                        localAttachments.has(attachment.blobId, current.serverIdHex)
                    }
                    if (!local) {
                        throw IllegalStateException(
                            "The original attachment isn't stored on this device. Open the " +
                                "original message to download it, then try again.",
                        )
                    }
                    val id = identity ?: throw IllegalStateException("Create your identity first.")
                    val client = api ?: throw IllegalStateException("Connect to a server first.")
                    ensureAuthLocked(client, id)
                    val recipients = if (group != null) {
                        group.members.map { it.synaIdHex }.filter { it != id.synaIdHex() }
                    } else {
                        listOf(targetIdHex)
                    }
                    if (recipients.isEmpty()) {
                        throw IllegalStateException("This group has no other members.")
                    }
                    client.grantBlob(attachment.blobId, recipients, current.token)
                    val ttlMs = disappearingMsFor(targetIdHex)
                    val burnMs = burnMsFor(targetIdHex)
                    val encoded = encodeAttachmentMessage(
                        message.kind,
                        attachment.blobId.hexToBytes(),
                        attachment.key.base64UrlBytes(),
                        attachment.noncePrefix.base64UrlBytes(),
                        attachment.plaintextSize.toULong(),
                        attachment.ciphertextSize.toULong(),
                        attachment.sha256.hexToBytes(),
                        attachment.mime,
                        attachment.fileName,
                        attachment.durationMs?.toULong(),
                        ttlMs.takeIf { it > 0 }?.toULong(),
                        burnMs.takeIf { it > 0 }?.toULong(),
                        null,
                        null,
                    )
                    val forwarded = attachment.copy(downloadState = "ready")
                    if (group != null) {
                        fanOutGroupBodyLocked(
                            groupIdHex = targetIdHex,
                            bodyBytes = encoded,
                            kind = message.kind,
                            attachment = forwarded,
                            text = "",
                            ttlMsOverride = ttlMs,
                            burnMsOverride = burnMs,
                            reply = null,
                        )
                    } else {
                        sendPreparedBodyLocked(
                            peerIdHex = targetIdHex,
                            bodyBytes = encoded,
                            kind = message.kind,
                            attachment = forwarded,
                            text = "",
                            displayName = attachment.fileName,
                            ttlMsOverride = ttlMs,
                            burnMsOverride = burnMs,
                            reply = null,
                        )
                    }
                } else {
                    // Only the uploader can grant a blob. For a received
                    // attachment, decrypt locally and upload a fresh copy.
                    val file = withContext(Dispatchers.IO) {
                        localAttachments.materialize(attachment.blobId, current.serverIdHex)
                    } ?: throw IllegalStateException(
                        "The original attachment isn't stored on this device. Open the " +
                            "original message to download it, then try again.",
                    )
                    sendAttachmentSourceLocked(
                        peerIdHex = targetIdHex,
                        groupIdHex = group?.groupIdHex,
                        source = fileAttachmentSource(
                            file,
                            attachment.mime,
                            attachment.fileName,
                        ),
                        kind = message.kind,
                        durationMs = attachment.durationMs,
                        reply = null,
                    )
                }
                error = null
                notice = "Forwarded to ${current.displayNameFor(targetIdHex)}."
                persistLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /**
     * Forwards one stored message to several conversations, in order.
     *
     * Each target uses the same rules and re-encryption path as
     * [forwardMessage]. A failure is recorded but does not stop later targets.
     * The final status reports only counts and failed target names; message
     * text, attachment names, and other content are never included.
     */
    suspend fun forwardMessageToTargets(
        messageId: String,
        targetIds: List<String>,
        expectedServerId: String? = null,
    ): List<ForwardOutcome> {
        val requested = targetIds
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_FORWARD_TARGETS)
            .toList()
        val message = mutex.withLock {
            requireServerScopeLocked(
                expectedServerId,
                "This conversation belongs to another server.",
            )
            current.messages.firstOrNull { it.id == messageId }
        }
        if (message == null) {
            publishForwardFailure("That message is no longer on this device.")
            return emptyList()
        }
        if (!message.isForwardable()) {
            publishForwardFailure("This message can't be forwarded.")
            return emptyList()
        }
        val allowed = requested.filter { it != message.peerIdHex }
        if (allowed.isEmpty()) {
            publishForwardFailure("Choose a different conversation.")
            return emptyList()
        }
        val outcomes = ArrayList<ForwardOutcome>(allowed.size)
        var firstFailure: String? = null
        for (targetId in allowed) {
            val targetName = mutex.withLock { current.displayNameFor(targetId) }
            val success = try {
                forwardMessage(messageId, targetId, expectedServerId = expectedServerId)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (firstFailure == null) firstFailure = displayError(failure)
                false
            }
            outcomes += ForwardOutcome(
                targetIdHex = targetId,
                targetName = targetName,
                success = success,
            )
        }
        val summary = forwardBatchSummary(outcomes)
        mutex.withLock {
            if (outcomes.any { it.success }) {
                error = null
                notice = summary
            } else {
                // Keep the first concrete reason for a fully failed batch so
                // "open the attachment first" and similar guidance survives.
                error = firstFailure ?: summary
                notice = null
            }
            publishLocked()
        }
        return outcomes
    }

    private suspend fun publishForwardFailure(message: String) {
        mutex.withLock {
            error = message
            notice = null
            publishLocked()
        }
    }

    /**
     * Starts [forwardMessageToTargets] on the repository scope so leaving the
     * source chat does not cancel the remaining targets.
     */
    fun startForwardMessageToTargets(
        messageId: String,
        targetIds: List<String>,
        expectedServerId: String? = null,
    ) {
        val ids = targetIds.toList()
        scope.launch { forwardMessageToTargets(messageId, ids, expectedServerId) }
    }

    suspend fun downloadAttachment(messageId: String) = mutex.withLock {
        val message = current.messages.firstOrNull { it.id == messageId }
            ?: return@withLock
        val attachment = message.attachment ?: return@withLock
        val serverId = current.serverIdHex
        val existingUsable = withContext(Dispatchers.IO) {
            if (!localAttachments.has(attachment.blobId, serverId)) {
                null
            } else {
                val usable = localAttachments.materialize(attachment.blobId, serverId) != null
                if (!usable) {
                    // The current message may replace its own corrupt copy, but
                    // a blob still referenced by another attachment is left
                    // untouched and the download below is refused.
                    if (localBlobIsReferenced(
                            current,
                            attachment.blobId,
                            serverId,
                            exceptMessageId = messageId,
                        )
                    ) {
                        throw IllegalStateException(
                            "This attachment conflicts with another saved file.",
                        )
                    }
                    localAttachments.delete(attachment.blobId, serverId)
                }
                usable
            }
        }
        if (existingUsable == true) return@withLock
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val id = identity ?: return@withLock
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                updateAttachmentStateLocked(messageId, "downloading", progress = 0)
                val partial = withContext(Dispatchers.IO) {
                    localAttachments.downloadPartialFile(attachment.blobId, serverId)
                }
                val localPath = try {
                    setBusyLabelLocked("Downloading ${attachment.fileName ?: "attachment"}…")
                    client.downloadBlobToFile(
                        blobIdHex = attachment.blobId,
                        token = current.token,
                        target = partial,
                        expectedCiphertextSize = attachment.ciphertextSize,
                    ) { received, total ->
                        if (total > 0) {
                            val percent = BlobTransfer.downloadPercent(received, total)
                                .coerceIn(0, 95)
                            updateAttachmentProgressLocked(messageId, percent)
                        }
                    }
                    require(partial.length() == attachment.ciphertextSize) {
                        "The downloaded attachment has an unexpected size."
                    }
                    setBusyLabelLocked("Saving attachment…")
                    withContext(Dispatchers.IO) {
                        decryptAttachmentIntoStore(attachment, partial, serverId, messageId)
                    }
                } catch (failure: Exception) {
                    if (failure is ApiException ||
                        failure is FfiException ||
                        failure is LocalAttachmentException ||
                        failure is IllegalArgumentException
                    ) {
                        withContext(Dispatchers.IO) {
                            localAttachments.discardDownloadPartial(attachment.blobId, serverId)
                        }
                    }
                    throw failure
                }
                withContext(Dispatchers.IO) {
                    localAttachments.discardDownloadPartial(attachment.blobId, serverId)
                }
                current = current.copy(
                    messages = current.messages.map {
                        if (it.id == messageId) {
                            it.copy(
                                attachment = it.attachment?.copy(
                                    localPath = localPath,
                                    downloadState = "ready",
                                    progress = 100,
                                ),
                            )
                        } else {
                            it
                        }
                    },
                )
                persistLocked()
                publishLocked()
                error = null
            } catch (failure: Exception) {
                updateAttachmentStateLocked(messageId, "failed")
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /**
     * Decrypts the staged ciphertext into a new local encrypted file and
     * verifies the descriptor plaintext size and SHA-256 before the atomic
     * rename. Plaintext lives only in one 256 KiB chunk in memory.
     */
    private fun decryptAttachmentIntoStore(
        attachment: MessageAttachment,
        ciphertextFile: File,
        serverId: String,
        messageId: String,
    ): String {
        val keyBytes = attachment.key.base64UrlBytes()
        val session = try {
            BlobDecryptSession(
                keyBytes,
                attachment.noncePrefix.base64UrlBytes(),
                attachment.plaintextSize.toULong(),
            )
        } finally {
            keyBytes.fill(0)
        }
        val writer = try {
            val referencedByAnotherAttachment = localBlobIsReferenced(
                current,
                attachment.blobId,
                serverId,
                exceptMessageId = messageId,
            )
            localAttachments.beginPut(
                blobId = attachment.blobId,
                plaintextSize = attachment.plaintextSize,
                serverId = serverId,
                replaceExisting = !referencedByAnotherAttachment,
            )
        } catch (failure: Exception) {
            runCatching { session.close() }
            throw failure
        }
        try {
            FileInputStream(ciphertextFile).use { input ->
                var remaining = attachment.plaintextSize
                var index = 0L
                while (remaining > 0) {
                    val plaintextLength = min(
                        BlobTransfer.CHUNK_BYTES.toLong(),
                        remaining,
                    ).toInt()
                    val ciphertext = ByteArray(plaintextLength + BlobTransfer.TAG_BYTES)
                    readFully(input, ciphertext)
                    val plaintext = session.decrypt(index.toULong(), ciphertext)
                    try {
                        writer.write(plaintext)
                    } finally {
                        plaintext.fill(0)
                    }
                    remaining -= plaintextLength
                    index += 1
                }
                if (input.read() != -1) {
                    throw LocalAttachmentException(
                        "The downloaded attachment has trailing data.",
                    )
                }
            }
            session.finish(attachment.sha256.hexToBytes())
            return writer.commit()
        } finally {
            runCatching { session.close() }
            writer.close()
        }
    }

    suspend fun createGroup(name: String, memberIds: List<String>) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val members = memberIds.map { normalizeSynaId(it) }
            .filter { it != id.synaIdHex() }
            .distinct()
        withBusyLocked(label = "Preparing group…") {
            try {
                ensureAuthLocked(client, id)
                // Fetch MLS KeyPackages before creating the server mirror so a
                // missing package cannot leave a half-created group behind.
                val memberPackages = mutableListOf<ByteArray>()
                try {
                    for ((index, member) in members.withIndex()) {
                        setBusyLabelLocked("Checking group keys ${index + 1}/${members.size}")
                        memberPackages += try {
                            client.fetchMlsKeyPackage(current.token, member).packageData
                                .base64UrlBytes()
                        } catch (failure: Exception) {
                            throw IllegalStateException(
                                "${current.displayNameFor(member)} has no MLS key package yet. " +
                                    "Ask them to open Syna, then retry.",
                                failure,
                            )
                        }
                    }
                } catch (failure: Exception) {
                    memberPackages.forEach { it.wipe() }
                    throw failure
                }
                setBusyLabelLocked("Creating group…")
                var update = createGroup(id, name.trim(), nowMs().toULong())
                client.createGroup(update.state, update.event, current.token)
                for ((index, member) in members.withIndex()) {
                    setBusyLabelLocked("Adding members ${index + 1}/${members.size}")
                    update = addGroupMember(id, update.state, member, nowMs().toULong())
                    client.updateGroup(
                        update.info.groupIdHex,
                        update.state,
                        update.event,
                        current.token,
                    )
                }
                upsertGroupLocked(update.info, update.state)
                val groupIdHex = update.info.groupIdHex
                if (members.isNotEmpty()) {
                    setBusyLabelLocked("Setting up MLS encryption…")
                    val handle = mls ?: throw IllegalStateException("MLS state is unavailable.")
                    handle.createGroup(id, groupIdHex.hexToBytes())
                    val add = try {
                        handle.addMembers(
                            id,
                            memberPackages,
                            members.map { it.hexToBytes() },
                        )
                    } finally {
                        memberPackages.forEach { it.wipe() }
                    }
                    val epoch = handle.epoch().toLong()
                    val lastSeq = sendMlsHandshakeLocked(
                        client = client,
                        groupIdHex = groupIdHex,
                        commit = add.commit,
                        welcome = add.welcome,
                        epoch = epoch,
                        recipients = members,
                    )
                    current = current.copy(
                        groups = current.groups.map {
                            if (it.groupIdHex == groupIdHex) {
                                it.copy(
                                    mlsEnabled = true,
                                    mlsEpoch = epoch,
                                    mlsLastSeq = lastSeq,
                                )
                            } else {
                                it
                            }
                        },
                    )
                } else {
                    val handle = mls ?: throw IllegalStateException("MLS state is unavailable.")
                    handle.createGroup(id, groupIdHex.hexToBytes())
                    current = current.copy(
                        groups = current.groups.map {
                            if (it.groupIdHex == groupIdHex) {
                                it.copy(mlsEnabled = true, mlsEpoch = 0, mlsLastSeq = 0)
                            } else {
                                it
                            }
                        },
                    )
                }
                persistMlsStateLocked()
                lastGroupSync = nowMs()
                error = null
                publishLocked()
                groupIdHex
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /** Rebuilds MLS state for an owner-created group whose setup failed. */
    suspend fun repairMlsGroup(groupIdHex: String) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        if (group.ownerIdHex != id.synaIdHex()) {
            throw IllegalStateException("Only the owner can repair group encryption.")
        }
        if (group.mlsEnabled) return@withLock
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val members = group.members.map { it.synaIdHex }.filter { it != id.synaIdHex() }
                val packages = members.map { member ->
                    try {
                        client.fetchMlsKeyPackage(current.token, member).packageData
                            .base64UrlBytes()
                    } catch (failure: Exception) {
                        throw IllegalStateException(
                            "${current.displayNameFor(member)} has no MLS key package yet. " +
                                "Ask them to open Syna, then retry.",
                            failure,
                        )
                    }
                }
                val handle = mls ?: throw IllegalStateException("MLS state is unavailable.")
                val gid = groupIdHex.hexToBytes()
                try {
                    handle.forgetGroup(gid)
                } finally {
                    gid.wipe()
                }
                handle.createGroup(id, groupIdHex.hexToBytes())
                val epoch: Long
                val lastSeq: Long
                if (packages.isNotEmpty()) {
                    val add = try {
                        handle.addMembers(
                            id,
                            packages,
                            members.map { it.hexToBytes() },
                        )
                    } finally {
                        packages.forEach { it.wipe() }
                    }
                    epoch = handle.epoch().toLong()
                    lastSeq = sendMlsHandshakeLocked(
                        client = client,
                        groupIdHex = groupIdHex,
                        commit = add.commit,
                        welcome = add.welcome,
                        epoch = epoch,
                        recipients = members,
                    )
                } else {
                    epoch = handle.epoch().toLong()
                    lastSeq = 0
                }
                current = current.copy(
                    groups = current.groups.map {
                        if (it.groupIdHex == groupIdHex) {
                            it.copy(
                                mlsEnabled = true,
                                mlsEpoch = epoch,
                                mlsLastSeq = lastSeq,
                                mlsChecked = true,
                            )
                        } else {
                            it
                        }
                    },
                )
                error = null
                notice = "Group encryption is ready."
                persistMlsStateLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun addMemberToGroup(groupIdHex: String, memberIdInput: String) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex)
            ?: throw IllegalStateException("Unknown group.")
        val actorRole = GroupPermissions.roleOf(group.members, id.synaIdHex())
        if (!GroupPermissions.canAddMember(actorRole)) {
            throw IllegalStateException("Only the owner or an admin can add members.")
        }
        val member = normalizeSynaId(memberIdInput)
        if (member == id.synaIdHex()) return@withLock
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val packageBytes = if (group.mlsEnabled) {
                    try {
                        client.fetchMlsKeyPackage(current.token, member).packageData
                            .base64UrlBytes()
                    } catch (failure: Exception) {
                        throw IllegalStateException(
                            "${current.displayNameFor(member)} has no MLS key package yet. " +
                                "Ask them to open Syna, then retry.",
                            failure,
                        )
                    }
                } else {
                    null
                }
                val update = addGroupMember(
                    id,
                    group.state.base64UrlBytes(),
                    member,
                    nowMs().toULong(),
                )
                client.updateGroup(groupIdHex, update.state, update.event, current.token)
                upsertGroupLocked(update.info, update.state)
                val mlsEnabledNow = current.groupFor(groupIdHex)?.mlsEnabled == true
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "MLS add member $groupIdHex enabled=$mlsEnabledNow package=${packageBytes != null}")
                }
                if (mlsEnabledNow) {
                    val handle = mls ?: throw IllegalStateException("MLS state is unavailable.")
                    handle.selectGroup(groupIdHex.hexToBytes())
                    val bytes = packageBytes
                        ?: throw IllegalStateException("MLS KeyPackage is unavailable.")
                    val add = try {
                        handle.addMembers(
                            id,
                            listOf(bytes),
                            listOf(member.hexToBytes()),
                        )
                    } finally {
                        bytes.wipe()
                    }
                    val epoch = handle.epoch().toLong()
                    val lastSeq = sendMlsHandshakeLocked(
                        client = client,
                        groupIdHex = groupIdHex,
                        commit = add.commit,
                        welcome = add.welcome,
                        epoch = epoch,
                        recipients = listOf(member),
                    )
                    current = current.copy(
                        groups = current.groups.map {
                            if (it.groupIdHex == groupIdHex) {
                                it.copy(mlsEpoch = epoch, mlsLastSeq = maxOf(it.mlsLastSeq, lastSeq))
                            } else {
                                it
                            }
                        },
                    )
                    persistMlsStateLocked()
                    if (BuildConfig.DEBUG) Log.d(TAG, "MLS add member $groupIdHex commit=${lastSeq}")
                }
                error = null
                publishLocked()
            } catch (failure: Exception) {
                if (BuildConfig.DEBUG) Log.w(TAG, "MLS add member failed", failure)
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun removeMemberFromGroup(groupIdHex: String, memberIdInput: String) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        val actorRole = GroupPermissions.roleOf(group.members, id.synaIdHex())
        val member = normalizeSynaId(memberIdInput)
        val targetRole = group.members
            .firstOrNull { it.synaIdHex.equals(member, ignoreCase = true) }
            ?.role
        if (!GroupPermissions.canRemoveMember(actorRole, targetRole) ||
            member == id.synaIdHex()
        ) {
            throw IllegalStateException(
                "Only the owner can remove admins, and an admin can remove only ordinary " +
                    "members.",
            )
        }
        withBusyLocked {
            ensureAuthLocked(client, id)
            val update = removeGroupMember(
                id,
                group.state.base64UrlBytes(),
                member,
                nowMs().toULong(),
            )
            client.updateGroup(groupIdHex, update.state, update.event, current.token)
            upsertGroupLocked(update.info, update.state)
            if (group.mlsEnabled) {
                val handle = mls ?: throw IllegalStateException("MLS state is unavailable.")
                handle.selectGroup(groupIdHex.hexToBytes())
                val commit = handle.removeMembers(id, listOf(member.hexToBytes()))
                val epoch = handle.epoch().toLong()
                try {
                    val result = client.sendGroupMlsMessage(
                        groupIdHex = groupIdHex,
                        ciphertext = commit.commit,
                        epoch = epoch,
                        kind = "commit",
                        messageId = secureRandomBytes(16).toHex(),
                        token = current.token,
                    )
                    current = current.copy(
                        groups = current.groups.map {
                            if (it.groupIdHex == groupIdHex) {
                                it.copy(mlsEpoch = epoch, mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                            } else {
                                it
                            }
                        },
                    )
                } finally {
                    commit.commit.wipe()
                }
                persistMlsStateLocked()
            }
            val removedPending = current.pendingSends.filter {
                it.chatIdHex == groupIdHex && it.recipientIdHex == member
            }
            val removedMessageIds = removedPending.map { it.messageId }.toSet()
            current = current.copy(
                messages = current.messages.map {
                    if (it.id in removedMessageIds) it.copy(status = MessageStatus.FAILED) else it
                },
                pendingSends = current.pendingSends - removedPending.toSet(),
            )
            error = null
            persistLocked()
            publishLocked()
        }
    }

    /**
     * Transfers signed group ownership to another current member.
     *
     * The outgoing owner becomes an admin immediately after the server accepts
     * the transfer. Group membership, the MLS epoch, and MLS keys do not
     * change; the new owner only gains authority over future membership
     * commits and owner-signed state changes.
     */
    suspend fun transferGroupOwner(groupIdHex: String, targetSynaId: String) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        if (group.left) throw IllegalStateException("You left this group.")
        val selfId = id.synaIdHex()
        if (group.ownerIdHex != selfId) {
            throw IllegalStateException("Only the owner can transfer this group.")
        }
        val target = normalizeSynaId(targetSynaId)
        val memberIds = group.members.map { it.synaIdHex }.toSet()
        GroupOwnerTransferPolicy.validateTarget(target, selfId, memberIds)?.let {
            throw IllegalArgumentException(it)
        }
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val update = transferGroupOwner(
                    id,
                    group.state.base64UrlBytes(),
                    target,
                    nowMs().toULong(),
                )
                client.updateGroup(groupIdHex, update.state, update.event, current.token)
                upsertGroupLocked(update.info, update.state)
                error = null
                notice = "Ownership of ${group.name} transferred to " +
                    "${current.displayNameFor(target)}. You are now an admin; " +
                    "only the new owner can transfer it back."
                persistLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /**
     * Records this member's consent to receive ownership of [groupIdHex].
     *
     * The relay requires the target's consent before accepting an owner's
     * transfer. Consent is per member and does not change the current owner,
     * roles, membership, or MLS keys.
     */
    suspend fun acceptGroupOwnership(groupIdHex: String) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        if (group.left) throw IllegalStateException("You left this group.")
        if (group.ownerIdHex.equals(id.synaIdHex(), ignoreCase = true)) {
            throw IllegalStateException("You already own this group.")
        }
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                client.acceptGroupOwnership(groupIdHex, current.token)
                error = null
                notice = "You can now receive ownership of ${group.name} if the owner transfers it."
                persistLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /**
     * Promotes or demotes a group member. Owner only.
     *
     * Role changes update the signed membership mirror and the server routing
     * roles atomically. They do not change the MLS epoch or keys; commit
     * authority is derived from the current signed roles.
     */
    suspend fun setGroupMemberRole(
        groupIdHex: String,
        targetSynaId: String,
        role: String,
    ) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        if (group.left) throw IllegalStateException("You left this group.")
        val actorRole = GroupPermissions.roleOf(group.members, id.synaIdHex())
        if (!GroupPermissions.canChangeRoles(actorRole)) {
            throw IllegalStateException("Only the owner can change group roles.")
        }
        val target = normalizeSynaId(targetSynaId)
        if (target == id.synaIdHex() || target == group.ownerIdHex) {
            throw IllegalArgumentException("Choose another member's role.")
        }
        val normalized = when (role.trim().lowercase()) {
            GroupPermissions.ADMIN -> GroupPermissions.ADMIN
            GroupPermissions.MEMBER -> GroupPermissions.MEMBER
            else -> throw IllegalArgumentException("Role must be admin or member.")
        }
        val targetMember = group.members.firstOrNull {
            it.synaIdHex.equals(target, ignoreCase = true)
        } ?: throw IllegalArgumentException("Choose a current group member.")
        if (GroupPermissions.normalizeRole(targetMember.role) == normalized) {
            throw IllegalStateException(
                if (normalized == GroupPermissions.ADMIN) {
                    "That member is already an admin."
                } else {
                    "That member is already a member."
                },
            )
        }
        val label = if (normalized == GroupPermissions.ADMIN) "promote" else "demote"
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val update = setGroupMemberRole(
                    id,
                    group.state.base64UrlBytes(),
                    target,
                    normalized,
                    nowMs().toULong(),
                )
                client.updateGroup(groupIdHex, update.state, update.event, current.token)
                upsertGroupLocked(update.info, update.state)
                error = null
                notice = "${current.displayNameFor(target)} was ${label}d to " +
                    GroupPermissions.roleLabel(normalized).lowercase() + "."
                persistLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun leaveGroup(groupIdHex: String) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex)
            ?: throw IllegalStateException("Unknown group.")
        if (group.left) return@withLock
        if (group.ownerIdHex == id.synaIdHex() && group.members.size > 1) {
            throw IllegalStateException("Remove other members before leaving this group.")
        }
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                if (group.ownerIdHex == id.synaIdHex() && group.members.size == 1) {
                    client.deleteGroup(groupIdHex, current.token)
                    val droppedPending = current.pendingSends.filter { it.chatIdHex == groupIdHex }
                    val droppedMessageIds = droppedPending.map { it.messageId }.toSet()
                    current = current.copy(
                        messages = current.messages.map {
                            if (it.id in droppedMessageIds) it.copy(status = MessageStatus.FAILED) else it
                        },
                        pendingSends = current.pendingSends - droppedPending.toSet(),
                        pendingMlsSends = current.pendingMlsSends.filterNot {
                            it.groupIdHex == groupIdHex
                        },
                        groups = current.groups.map { existing ->
                            if (existing.groupIdHex == groupIdHex) {
                                existing.copy(
                                    members = emptyList(),
                                    updatedAt = nowMs(),
                                    left = true,
                                )
                            } else {
                                existing
                            }
                        },
                        groupEventsByGroup = current.groupEventsByGroup - groupIdHex,
                    )
                    groupEventFailures.keys.removeAll { key ->
                        key.substringBefore(':') == groupIdHex
                    }
                    runCatching {
                        val gid = groupIdHex.hexToBytes()
                        try {
                            mls?.forgetGroup(gid)
                        } finally {
                            gid.wipe()
                        }
                    }
                    persistMlsStateLocked()
                } else {
                    val mlsGroupId = groupIdHex.hexToBytes()
                    val mlsGroupPresent = try {
                        mls?.groups()?.any { it.contentEquals(mlsGroupId) } == true
                    } finally {
                        mlsGroupId.wipe()
                    }
                    if (group.mlsEnabled || mlsGroupPresent) {
                        if (BuildConfig.DEBUG) {
                            Log.d(
                                TAG,
                                "Leaving MLS group $groupIdHex enabled=${group.mlsEnabled} " +
                                    "present=$mlsGroupPresent",
                            )
                        }
                        val handle = mls ?: throw IllegalStateException("MLS state is unavailable.")
                        handle.selectGroup(groupIdHex.hexToBytes())
                        val proposal = handle.proposeSelfRemove(id)
                        try {
                            val result = client.sendGroupMlsMessage(
                                groupIdHex = groupIdHex,
                                ciphertext = proposal,
                                epoch = handle.epoch().toLong(),
                                kind = "proposal",
                                messageId = secureRandomBytes(16).toHex(),
                                token = current.token,
                            )
                            current = current.copy(
                                groups = current.groups.map {
                                    if (it.groupIdHex == groupIdHex) {
                                        it.copy(mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                                    } else {
                                        it
                                    }
                                },
                            )
                        } finally {
                            proposal.wipe()
                        }
                        persistMlsStateLocked()
                    }
                    val update = com.syna.core.leaveGroup(
                        id,
                        group.state.base64UrlBytes(),
                        nowMs().toULong(),
                    )
                    client.leaveGroup(groupIdHex, update.state, update.event, current.token)
                    val info = update.info
                    val members = info.members.map {
                        GroupMemberRecord(it.synaIdHex, it.role, it.joinedAt.toLong())
                    }
                    val droppedPending = current.pendingSends.filter { it.chatIdHex == groupIdHex }
                    val droppedMessageIds = droppedPending.map { it.messageId }.toSet()
                    current = current.copy(
                        messages = current.messages.map {
                            if (it.id in droppedMessageIds) it.copy(status = MessageStatus.FAILED) else it
                        },
                        pendingSends = current.pendingSends - droppedPending.toSet(),
                        pendingMlsSends = current.pendingMlsSends.filterNot {
                            it.groupIdHex == groupIdHex
                        },
                        groups = current.groups.map { existing ->
                            if (existing.groupIdHex == groupIdHex) {
                                existing.copy(
                                    epoch = info.epoch.toLong(),
                                    revision = info.revision.toLong(),
                                    membershipHashHex = info.membershipHashHex,
                                    members = members,
                                    state = update.state.toBase64Url(),
                                    updatedAt = nowMs(),
                                    left = true,
                                )
                            } else {
                                existing
                            }
                        },
                    )
                    runCatching {
                        val gid = groupIdHex.hexToBytes()
                        try {
                            mls?.forgetGroup(gid)
                        } finally {
                            gid.wipe()
                        }
                    }
                    persistMlsStateLocked()
                }
                error = null
                notice = "You left ${group.name}."
                persistLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun renameGroup(groupIdHex: String, name: String) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        if (!GroupPermissions.canRename(GroupPermissions.roleOf(group.members, id.synaIdHex()))) {
            throw IllegalStateException("Only the owner or an admin can rename this group.")
        }
        withBusyLocked {
            ensureAuthLocked(client, id)
            val update = renameGroup(
                id,
                group.state.base64UrlBytes(),
                name.trim(),
                nowMs().toULong(),
            )
            client.updateGroup(groupIdHex, update.state, update.event, current.token)
            upsertGroupLocked(update.info, update.state)
            error = null
            persistLocked()
            publishLocked()
        }
    }

    suspend fun updateGroupAvatar(groupIdHex: String, uri: Uri) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        if (!GroupPermissions.canChangeAvatar(
                GroupPermissions.roleOf(group.members, id.synaIdHex()),
            )
        ) {
            throw IllegalStateException("Only the owner or an admin can change the group photo.")
        }
        withBusyLocked {
            var bytes: ByteArray? = null
            try {
                bytes = withContext(Dispatchers.IO) { prepareAvatarImage(uri) }
                ensureAuthLocked(client, id)
                val uploaded = client.uploadGroupAvatar(groupIdHex, bytes, current.token)
                val hash = sha256Hex(bytes)
                require(uploaded.avatarHash.equals(hash, ignoreCase = true)) {
                    "The server returned a mismatched group avatar hash."
                }
                val update = updateGroupAvatar(
                    id,
                    group.state.base64UrlBytes(),
                    uploaded.avatarId,
                    uploaded.avatarHash,
                    nowMs().toULong(),
                )
                client.updateGroup(groupIdHex, update.state, update.event, current.token)
                val path = cacheAvatarBytes(uploaded.avatarHash, bytes)
                upsertGroupLocked(update.info, update.state, path)
                error = null
                persistLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            } finally {
                bytes?.wipe()
            }
        }
    }

    suspend fun clearGroupAvatar(groupIdHex: String) = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        if (!GroupPermissions.canChangeAvatar(
                GroupPermissions.roleOf(group.members, id.synaIdHex()),
            )
        ) {
            throw IllegalStateException("Only the owner or an admin can change the group photo.")
        }
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val update = clearGroupAvatar(
                    id,
                    group.state.base64UrlBytes(),
                    nowMs().toULong(),
                )
                client.updateGroup(groupIdHex, update.state, update.event, current.token)
                upsertGroupLocked(update.info, update.state, "")
                error = null
                persistLocked()
                publishLocked()
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    suspend fun sendGroupMessage(
        groupIdHex: String,
        text: String,
        ttlMsOverride: Long? = null,
        reply: ReplyTo? = null,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        requireGroupConsistencyLocked(groupIdHex)
        requireServerScopeLocked(
            expectedServerId,
            "This group belongs to another server.",
        )
        val body = text.trim()
        require(body.isNotEmpty()) { "Write a message first." }
        require(body.length <= MAX_MESSAGE_CHARS) { "Message is too long." }
        val ttlMs = ttlMsOverride ?: disappearingMsFor(groupIdHex)
        val burnMs = burnMsFor(groupIdHex)
        val normalizedReply = normalizeReply(reply)
        clearDraftLocked(groupIdHex)
        val encoded = encodeTextMessage(
            body,
            ttlMs.takeIf { it > 0 }?.toULong(),
            burnMs.takeIf { it > 0 }?.toULong(),
            normalizedReply?.senderIdHex,
            normalizedReply?.preview,
        )
        fanOutGroupBodyLocked(
            groupIdHex = groupIdHex,
            bodyBytes = encoded,
            kind = "text",
            attachment = null,
            text = body,
            ttlMsOverride = ttlMs,
            burnMsOverride = burnMs,
            reply = normalizedReply,
        )
    }

    suspend fun sendGroupAttachment(
        groupIdHex: String,
        uri: Uri,
        reply: ReplyTo? = null,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        requireGroupConsistencyLocked(groupIdHex)
        requireServerScopeLocked(
            expectedServerId,
            "This group belongs to another server.",
        )
        current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        clearDraftLocked(groupIdHex)
        val source = withContext(Dispatchers.IO) { prepareAttachmentSource(uri) }
        try {
            val kind = if (source.mime.startsWith("image/")) "image" else "file"
            sendAttachmentSourceLocked(
                peerIdHex = groupIdHex,
                groupIdHex = groupIdHex,
                source = source,
                kind = kind,
                durationMs = null,
                reply = reply,
            )
        } finally {
            source.cleanup()
        }
    }

    suspend fun sendGroupVoice(
        groupIdHex: String,
        path: String,
        durationMs: Long,
        reply: ReplyTo? = null,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        requireGroupConsistencyLocked(groupIdHex)
        requireServerScopeLocked(
            expectedServerId,
            "This group belongs to another server.",
        )
        current.groupFor(groupIdHex) ?: throw IllegalStateException("Unknown group.")
        clearDraftLocked(groupIdHex)
        val file = File(path)
        try {
            sendAttachmentSourceLocked(
                peerIdHex = groupIdHex,
                groupIdHex = groupIdHex,
                source = fileAttachmentSource(file, "audio/mp4", "voice.m4a"),
                kind = "voice",
                durationMs = durationMs,
                reply = reply,
            )
        } finally {
            runCatching { file.delete() }
        }
    }

    private fun validateVoice(size: Long, durationMs: Long) {
        require(size in 1..MAX_VOICE_BYTES.toLong()) {
            "Voice messages are limited to ${MAX_VOICE_BYTES / (1024 * 1024)} MiB."
        }
        require(durationMs in 1..300_000) { "Voice messages are limited to 5 minutes." }
    }

    /**
     * Validates the quoted sender and normalizes the preview the same way the
     * composer does, so retries and API callers cannot send an invalid body.
     */
    private fun normalizeReply(reply: ReplyTo?): ReplyTo? {
        if (reply == null) return null
        val sender = reply.senderIdHex.trim().lowercase()
        require(sender.length == 32 && sender.all { it in "0123456789abcdef" }) {
            "The quoted sender ID is invalid."
        }
        return ReplyTo(senderIdHex = sender, preview = sanitizeReplyPreview(reply.preview))
    }

    private fun replyFromMessage(message: ChatMessage): ReplyTo? {
        val sender = message.replyToSenderIdHex ?: return null
        val preview = message.replyToPreview ?: return null
        return normalizeReply(ReplyTo(sender, preview))
    }

    /**
     * Encrypts and uploads an attachment without holding the whole file in
     * memory.
     *
     * The source is streamed once into an encrypted staging file (for resume)
     * and the local encrypted store at the same time. Chunk uploads then read
     * one 256 KiB chunk at a time and persist `nextChunk` after every accepted
     * chunk, so a retry with the same source continues instead of restarting.
     */
    private suspend fun sendAttachmentSourceLocked(
        peerIdHex: String,
        groupIdHex: String?,
        source: AttachmentSource,
        kind: String,
        durationMs: Long?,
        reply: ReplyTo? = null,
    ) {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val normalizedReply = normalizeReply(reply)
        if (groupIdHex == null) ensureNotBlocked(peerIdHex)
        require(source.size in 1..MAX_ATTACHMENT_BYTES.toLong()) {
            if (source.size == 0L) {
                "That file is empty."
            } else {
                "Attachments are limited to ${MAX_ATTACHMENT_BYTES / (1024 * 1024)} MiB."
            }
        }
        if (kind == "voice") validateVoice(source.size, durationMs ?: 0)
        withBusyLocked {
            try {
                ensureAuthLocked(client, id)
                val prepared = prepareAttachmentUploadLocked(
                    client = client,
                    peerIdHex = peerIdHex,
                    groupIdHex = groupIdHex,
                    source = source,
                    kind = kind,
                    durationMs = durationMs,
                )
                try {
                    uploadPreparedAttachmentLocked(client, prepared) { percent ->
                        setBusyLabelLocked("Uploading… $percent%")
                    }
                } catch (failure: ApiException) {
                    if (failure.status in setOf(403, 404, 410)) {
                        // The reservation or upload token expired. Drop the
                        // staged state so the next attempt reserves a fresh
                        // blob instead of retrying the same dead token. The
                        // cancel call releases any still-live reservation.
                        abandonPendingUploadLocked(
                            client,
                            prepared.upload,
                            PendingUploadCancelReason.Failed,
                        )
                    }
                    throw failure
                }
                val recipients = if (groupIdHex != null) {
                    val group = current.groupFor(groupIdHex)
                        ?: throw IllegalStateException("Unknown group.")
                    group.members.map { it.synaIdHex }.filter { it != id.synaIdHex() }
                } else {
                    listOf(peerIdHex)
                }
                client.grantBlob(prepared.upload.blobId, recipients, current.token)
                val upload = prepared.upload
                val attachment = MessageAttachment(
                    blobId = upload.blobId,
                    key = upload.key,
                    noncePrefix = upload.noncePrefix,
                    plaintextSize = upload.plaintextSize,
                    ciphertextSize = upload.ciphertextSize,
                    sha256 = upload.plaintextSha256,
                    mime = upload.mime,
                    fileName = upload.fileName,
                    durationMs = upload.durationMs,
                    localPath = upload.localPath,
                    downloadState = "ready",
                    progress = 100,
                )
                val body = encodeAttachmentMessage(
                    kind,
                    upload.blobId.hexToBytes(),
                    upload.key.base64UrlBytes(),
                    upload.noncePrefix.base64UrlBytes(),
                    upload.plaintextSize.toULong(),
                    upload.ciphertextSize.toULong(),
                    upload.plaintextSha256.hexToBytes(),
                    upload.mime,
                    upload.fileName,
                    upload.durationMs?.toULong(),
                    disappearingMsFor(peerIdHex).takeIf { it > 0 }?.toULong(),
                    burnMsFor(peerIdHex).takeIf { it > 0 }?.toULong(),
                    normalizedReply?.senderIdHex,
                    normalizedReply?.preview,
                )
                if (groupIdHex != null) {
                    fanOutGroupBodyLocked(
                        groupIdHex = groupIdHex,
                        bodyBytes = body,
                        kind = kind,
                        attachment = attachment,
                        text = "",
                        ttlMsOverride = disappearingMsFor(peerIdHex),
                        burnMsOverride = burnMsFor(peerIdHex),
                        reply = normalizedReply,
                    )
                } else {
                    sendPreparedBodyLocked(
                        peerIdHex = peerIdHex,
                        bodyBytes = body,
                        kind = kind,
                        attachment = attachment,
                        text = "",
                        displayName = upload.fileName,
                        reply = normalizedReply,
                    )
                }
                finishPendingUploadLocked(upload.uploadId)
            } catch (failure: Exception) {
                error = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /**
     * Reuses a matching staged upload when the user retries the same source,
     * otherwise reserves and encrypts a fresh one.
     */
    private suspend fun prepareAttachmentUploadLocked(
        client: SynaApi,
        peerIdHex: String,
        groupIdHex: String?,
        source: AttachmentSource,
        kind: String,
        durationMs: Long?,
    ): PreparedAttachmentUpload {
        val chatKey = conversationKey(peerIdHex, groupIdHex)
        pruneStaleUploadsLocked(client)
        val reusable = current.pendingAttachmentUploads.firstOrNull {
            it.sourceKey == source.sourceKey &&
                it.chatKey == chatKey &&
                it.plaintextSize == source.size
        }
        if (reusable != null) {
            // Only a retry needs the extra full read; a fresh send computes the
            // same digest while it streams the source into staging.
            val sourceContentSha256 = withContext(Dispatchers.IO) { source.contentSha256() }
            val sameSource = pendingUploadSourceMatches(
                upload = reusable,
                sourceKey = source.sourceKey,
                chatKey = chatKey,
                plaintextSize = source.size,
                sourceContentSha256 = sourceContentSha256,
            )
            val staged = File(reusable.ciphertextPath)
            val intact = sameSource && withContext(Dispatchers.IO) {
                stagedFileMatches(
                    file = staged,
                    expectedLength = reusable.ciphertextSize,
                    expectedSha256Hex = reusable.ciphertextSha256,
                )
            }
            if (intact) {
                val serverId = current.serverIdHex
                if (!withContext(Dispatchers.IO) {
                        localAttachments.has(reusable.blobId, serverId)
                    }
                ) {
                    withContext(Dispatchers.IO) {
                        writeLocalCopyFromSource(
                            blobId = reusable.blobId,
                            source = source,
                            expectedSha256 = reusable.sourceContentSha256,
                            serverId = serverId,
                        )
                    }
                }
                return PreparedAttachmentUpload(
                    upload = reusable.copy(
                        mime = source.mime,
                        fileName = source.fileName,
                        kind = kind,
                        durationMs = durationMs,
                    ),
                    stagingFile = staged,
                )
            }
            // The staged ciphertext must match its recorded hash and the source
            // URI must still resolve to the same bytes. A URI can be reused with
            // different content of the same size, so the content digest is the
            // only safe identity. Drop the local copy and reserve a fresh blob.
            abandonPendingUploadLocked(
                client,
                reusable,
                PendingUploadCancelReason.Discarded,
            )
        }

        val plaintextSize = source.size
        val ciphertextSize = BlobTransfer.ciphertextSize(plaintextSize)
        val chunkCount = BlobTransfer.chunkCount(plaintextSize)
        val uploadId = UUID.randomUUID().toString().replace("-", "")
        val serverId = current.serverIdHex
        val staging = withContext(Dispatchers.IO) {
            localAttachments.uploadStagingFile(uploadId, serverId)
        }
        val reservation = try {
            client.reserveBlob(
                ciphertextSize = ciphertextSize,
                token = current.token,
                chunkSize = BlobTransfer.CHUNK_BYTES,
                chunkCount = chunkCount,
            )
        } catch (failure: Exception) {
            withContext(Dispatchers.IO) { runCatching { staging.delete() } }
            throw failure
        }
        val session = try {
            BlobEncryptSession(plaintextSize.toULong())
        } catch (failure: Exception) {
            try {
                cancelBlobReservationBestEffort {
                    client.cancelBlob(reservation.blobId, reservation.uploadToken)
                }
            } finally {
                withContext(Dispatchers.IO) { runCatching { staging.delete() } }
            }
            throw failure
        }
        val localWriter = try {
            withContext(Dispatchers.IO) {
                localAttachments.beginPut(reservation.blobId, plaintextSize, serverId)
            }
        } catch (failure: Exception) {
            runCatching { session.close() }
            try {
                cancelBlobReservationBestEffort {
                    client.cancelBlob(reservation.blobId, reservation.uploadToken)
                }
            } finally {
                withContext(Dispatchers.IO) {
                    runCatching { staging.delete() }
                    deleteLocalBlobIfUnreferencedLocked(reservation.blobId, serverId)
                }
            }
            throw failure
        }
        val ciphertextDigest = MessageDigest.getInstance("SHA-256")
        var ciphertextWritten = 0L
        var nextChunkIndex = 0L
        try {
            val (localPath, material) = withContext(Dispatchers.IO) {
                var plaintextRead = 0L
                source.open().use { input ->
                    FileOutputStream(staging).use { ciphertextOutput ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            plaintextRead += read
                            require(plaintextRead <= plaintextSize) {
                                "The attachment changed while it was being encrypted."
                            }
                            val piece = buffer.copyOf(read)
                            try {
                                for (chunk in session.feed(piece)) {
                                    require(chunk.index == nextChunkIndex.toULong()) {
                                        "The attachment encryption stream is out of order."
                                    }
                                    writeCiphertextChunk(
                                        ciphertextOutput,
                                        ciphertextDigest,
                                        chunk.ciphertext,
                                    )
                                    ciphertextWritten += chunk.ciphertext.size
                                    nextChunkIndex += 1
                                }
                                localWriter.write(piece)
                            } finally {
                                piece.fill(0)
                            }
                        }
                        val finish = session.finish()
                        finish.finalChunk?.let { chunk ->
                            require(chunk.index == nextChunkIndex.toULong()) {
                                "The attachment encryption stream is out of order."
                            }
                            writeCiphertextChunk(
                                ciphertextOutput,
                                ciphertextDigest,
                                chunk.ciphertext,
                            )
                            ciphertextWritten += chunk.ciphertext.size
                            nextChunkIndex += 1
                        }
                        require(plaintextRead == plaintextSize) {
                            "The attachment changed while it was being encrypted."
                        }
                        require(
                            ciphertextWritten == finish.ciphertextSize.toLong() &&
                                ciphertextWritten == ciphertextSize,
                        ) { "The attachment ciphertext has an unexpected size." }
                        ciphertextOutput.flush()
                        ciphertextOutput.fd.sync()
                        val completed = EncryptedAttachmentMaterial(
                            key = finish.key.toBase64Url(),
                            noncePrefix = finish.noncePrefix.toBase64Url(),
                            plaintextSha256 = finish.plaintextSha256.toHex(),
                            ciphertextSha256 = ciphertextDigest.digest().toHex(),
                        )
                        localWriter.commit() to completed
                    }
                }
            }
            val upload = PendingAttachmentUpload(
                uploadId = uploadId,
                sourceKey = source.sourceKey,
                sourceContentSha256 = material.plaintextSha256,
                chatKey = chatKey,
                peerIdHex = peerIdHex,
                groupIdHex = groupIdHex,
                blobId = reservation.blobId,
                uploadToken = reservation.uploadToken,
                nextChunk = 0,
                plaintextSize = plaintextSize,
                ciphertextSize = ciphertextSize,
                plaintextSha256 = material.plaintextSha256,
                ciphertextSha256 = material.ciphertextSha256,
                key = material.key,
                noncePrefix = material.noncePrefix,
                ciphertextPath = staging.absolutePath,
                mime = source.mime,
                fileName = source.fileName,
                kind = kind,
                durationMs = durationMs,
                mode = "unknown",
                createdAt = nowMs(),
                localPath = localPath,
            )
            current = current.copy(
                pendingAttachmentUploads = current.pendingAttachmentUploads + upload,
            )
            persistLocked()
            publishLocked()
            return PreparedAttachmentUpload(upload, staging)
        } catch (failure: Exception) {
            try {
                // Encryption or local persistence failed after the reservation
                // was created. Release that reservation now instead of letting
                // it consume quota for the seven-day TTL.
                cancelBlobReservationBestEffort {
                    client.cancelBlob(reservation.blobId, reservation.uploadToken)
                }
            } finally {
                withContext(Dispatchers.IO) {
                    runCatching { localWriter.abort() }
                    runCatching { localWriter.close() }
                    runCatching { staging.delete() }
                    deleteLocalBlobIfUnreferencedLocked(reservation.blobId, serverId)
                }
                // If the encrypted copy committed but persisting the pending row
                // failed, drop the in-memory row too so it cannot linger.
                runCatching { removePendingUploadLocked(uploadId) }
            }
            throw failure
        } finally {
            session.close()
        }
    }

    private fun writeCiphertextChunk(
        output: FileOutputStream,
        digest: MessageDigest,
        ciphertext: ByteArray,
    ) {
        output.write(ciphertext)
        digest.update(ciphertext)
    }

    private fun writeLocalCopyFromSource(
        blobId: String,
        source: AttachmentSource,
        expectedSha256: String,
        serverId: String,
    ) {
        val referencedByAnotherAttachment = localBlobIsReferenced(
            current,
            blobId,
            serverId,
        )
        val writer = localAttachments.beginPut(
            blobId = blobId,
            plaintextSize = source.size,
            serverId = serverId,
            replaceExisting = !referencedByAnotherAttachment,
        )
        var committed = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            source.open().use { input ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= source.size) {
                        "The attachment changed while it was being saved."
                    }
                    digest.update(buffer, 0, read)
                    writer.write(buffer, 0, read)
                }
                require(total == source.size) {
                    "The attachment changed while it was being saved."
                }
                buffer.fill(0)
            }
            require(digest.digest().toHex().equals(expectedSha256, ignoreCase = true)) {
                "The attachment changed while it was being saved."
            }
            writer.commit()
            committed = true
        } finally {
            writer.close()
            if (!committed) {
                deleteLocalBlobIfUnreferencedLocked(blobId, serverId)
            }
        }
    }

    private suspend fun uploadPreparedAttachmentLocked(
        client: SynaApi,
        prepared: PreparedAttachmentUpload,
        onProgress: (Int) -> Unit,
    ) {
        var upload = prepared.upload
        val chunkCount = BlobTransfer.chunkCount(upload.plaintextSize)
        require(
            withContext(Dispatchers.IO) {
                stagedFileMatches(
                    file = prepared.stagingFile,
                    expectedLength = upload.ciphertextSize,
                    expectedSha256Hex = upload.ciphertextSha256,
                )
            },
        ) {
            "The staged attachment is no longer intact. Retry the upload."
        }
        if (upload.mode == "chunk" && upload.nextChunk > 0) {
            upload = reconcileChunkProgress(client, upload, chunkCount)
        }
        onProgress(BlobTransfer.uploadPercent(upload.nextChunk, chunkCount).coerceAtMost(99))
        if (upload.mode != "legacy") {
            while (upload.nextChunk < chunkCount) {
                val index = upload.nextChunk
                try {
                    uploadBlobChunkAt(client, prepared.stagingFile, upload, index)
                } catch (failure: ApiException) {
                    if (index == 0 && upload.mode == "unknown" &&
                        failure.status in setOf(404, 405)
                    ) {
                        // The relay predates the chunk API; one streaming PUT
                        // still keeps the ciphertext out of the heap.
                        upload = upload.copy(mode = "legacy", nextChunk = 0)
                        updatePendingUploadLocked(upload)
                        break
                    }
                    throw failure
                }
                upload = upload.copy(nextChunk = index + 1, mode = "chunk")
                updatePendingUploadLocked(upload)
                onProgress(BlobTransfer.uploadPercent(index + 1, chunkCount).coerceAtMost(99))
            }
        }
        if (upload.mode == "legacy") {
            client.uploadBlobFile(
                blobIdHex = upload.blobId,
                uploadToken = upload.uploadToken,
                ciphertext = prepared.stagingFile,
            ) { sent, total ->
                onProgress(BlobTransfer.downloadPercent(sent, total).coerceAtMost(99))
            }
        } else {
            try {
                client.completeBlob(upload.blobId, upload.uploadToken)
            } catch (failure: ApiException) {
                // Only 2xx is success. A 409 must be reconciled against the
                // relay's received-chunk bitmap; never treat it as committed.
                if (failure.status != 409) throw failure
                upload = recoverBlobCompletion(
                    client = client,
                    prepared = prepared,
                    upload = upload,
                    chunkCount = chunkCount,
                    conflict = failure,
                    onProgress = onProgress,
                )
            }
            upload = upload.copy(
                nextChunk = chunkCount,
                mode = "chunk",
                serverCommitted = true,
            )
            updatePendingUploadLocked(upload)
        }
        onProgress(100)
    }

    /**
     * Resolves a completion conflict exactly once.
     *
     * Missing chunks are resent from the verified staging file and completion
     * is attempted again with only a 2xx accepted. Any other conflict leaves
     * the pending upload in place so the caller never sends an attachment
     * descriptor for a blob the relay did not commit.
     */
    private suspend fun recoverBlobCompletion(
        client: SynaApi,
        prepared: PreparedAttachmentUpload,
        upload: PendingAttachmentUpload,
        chunkCount: Int,
        conflict: ApiException,
        onProgress: (Int) -> Unit,
    ): PendingAttachmentUpload {
        val status = try {
            client.blobStatus(upload.blobId, upload.uploadToken)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (statusFailure: Exception) {
            conflict.addSuppressed(statusFailure)
            throw conflict
        }
        val missing = when (
            val recovery = planBlobCompletionRecovery(
                status = status,
                errorCode = conflict.code,
                chunkCount = chunkCount,
                alreadyRetried = false,
            )
        ) {
            BlobCompletionRecovery.Complete ->
                return upload.copy(
                    nextChunk = chunkCount,
                    mode = "chunk",
                    serverCommitted = true,
                )
            BlobCompletionRecovery.RetainPending -> throw conflict
            is BlobCompletionRecovery.RetryMissing -> recovery.chunkIndexes
        }
        val retried = upload.copy(
            nextChunk = BlobTransfer.nextChunkAfterStatus(
                received = status.receivedChunkIndexes.toSet(),
                persistedNext = upload.nextChunk,
                chunkCount = chunkCount,
            ),
            mode = "chunk",
        )
        updatePendingUploadLocked(retried)
        for (index in missing) {
            uploadBlobChunkAt(client, prepared.stagingFile, retried, index)
            onProgress(BlobTransfer.uploadPercent(index + 1, chunkCount).coerceAtMost(99))
        }
        // Retry completion once. A second conflict propagates and keeps the
        // pending row (and its staging/local ciphertext) for the next attempt.
        client.completeBlob(retried.blobId, retried.uploadToken)
        return retried
    }

    private suspend fun uploadBlobChunkAt(
        client: SynaApi,
        stagingFile: File,
        upload: PendingAttachmentUpload,
        index: Int,
    ) {
        val offset = BlobTransfer.ciphertextOffset(index, upload.plaintextSize)
        val length = BlobTransfer.ciphertextChunkLength(index, upload.plaintextSize)
        val ciphertext = readFileRange(stagingFile, offset, length)
        try {
            val sha256 = MessageDigest.getInstance("SHA-256")
                .digest(ciphertext)
                .toHex()
            client.uploadBlobChunk(
                blobIdHex = upload.blobId,
                uploadToken = upload.uploadToken,
                chunkIndex = index,
                ciphertext = ciphertext,
                chunkSha256Hex = sha256,
            )
        } finally {
            ciphertext.fill(0)
        }
    }

    /**
     * Queries the optional status endpoint after a resumed upload. Relays that
     * do not implement it simply fall back to the locally persisted counter.
     */
    private suspend fun reconcileChunkProgress(
        client: SynaApi,
        upload: PendingAttachmentUpload,
        chunkCount: Int,
    ): PendingAttachmentUpload {
        val status = try {
            client.blobStatus(upload.blobId, upload.uploadToken)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return upload
        }
        if (status.complete || status.state.equals("committed", ignoreCase = true)) {
            return upload.copy(
                nextChunk = chunkCount,
                mode = "chunk",
                serverCommitted = true,
            )
        }
        val received = status.receivedChunkIndexes.toSet()
        if (received.isEmpty()) return upload
        val next = BlobTransfer.nextChunkAfterStatus(
            received = received,
            persistedNext = upload.nextChunk,
            chunkCount = chunkCount,
        )
        return if (next != upload.nextChunk) {
            upload.copy(nextChunk = next, mode = "chunk")
        } else {
            upload
        }
    }

    private fun readFileRange(file: File, offset: Long, length: Int): ByteArray {
        val data = ByteArray(length)
        RandomAccessFile(file, "r").use { input ->
            input.seek(offset)
            input.readFully(data)
        }
        return data
    }

    private fun readFully(input: InputStream, destination: ByteArray) {
        var offset = 0
        while (offset < destination.size) {
            val read = input.read(destination, offset, destination.size - offset)
            if (read < 0) {
                throw LocalAttachmentException("The downloaded attachment is truncated.")
            }
            offset += read
        }
    }

    private fun updatePendingUploadLocked(upload: PendingAttachmentUpload) {
        if (current.pendingAttachmentUploads.none { it.uploadId == upload.uploadId }) return
        current = current.copy(
            pendingAttachmentUploads = current.pendingAttachmentUploads.map {
                if (it.uploadId == upload.uploadId) upload else it
            },
        )
        persistLocked()
        publishLocked()
    }

    private fun removePendingUploadLocked(uploadId: String) {
        val existing = current.pendingAttachmentUploads.firstOrNull { it.uploadId == uploadId }
            ?: return
        current = current.copy(
            pendingAttachmentUploads = current.pendingAttachmentUploads.filterNot {
                it.uploadId == uploadId
            },
        )
        persistLocked()
        publishLocked()
        localAttachments.deleteUploadStaging(existing.uploadId, current.serverIdHex)
    }

    private fun finishPendingUploadLocked(uploadId: String) {
        removePendingUploadLocked(uploadId)
    }

    /**
     * Drops a pending upload after cancelling its relay reservation.
     *
     * Cancellation is best-effort and bounded: `404`/`405`/`409`/network
     * failures are expected for an already expired, absent, committed, or
     * unreachable reservation. Local state and files are removed in a `finally`
     * regardless of the server outcome, so a slow relay can never retain an
     * orphaned encrypted copy on this device. A committed blob is never
     * cancelled, and a legacy single-PUT upload is only cancelled after status
     * confirms the reservation is still incomplete.
     */
    private suspend fun abandonPendingUploadLocked(
        client: SynaApi?,
        upload: PendingAttachmentUpload,
        reason: PendingUploadCancelReason,
    ) {
        val cleanup = { discardPendingUploadLocallyLocked(upload) }
        if (client == null) {
            cleanup()
            return
        }
        cancelPendingUploadReservation(
            upload = upload,
            reason = reason,
            lookupStatus = {
                if (upload.mode == "legacy" && !upload.serverCommitted) {
                    try {
                        client.blobStatus(upload.blobId, upload.uploadToken).state
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
            },
            cancel = { blobId, uploadToken -> client.cancelBlob(blobId, uploadToken) },
            cleanup = cleanup,
        )
    }

    private fun discardPendingUploadLocallyLocked(upload: PendingAttachmentUpload) {
        if (current.pendingAttachmentUploads.any { it.uploadId == upload.uploadId }) {
            current = current.copy(
                pendingAttachmentUploads = current.pendingAttachmentUploads.filterNot {
                    it.uploadId == upload.uploadId
                },
            )
            persistLocked()
            publishLocked()
        }
        val serverId = current.serverIdHex
        localAttachments.deleteUploadStaging(upload.uploadId, serverId)
        // The blob may already have been committed and referenced by a sent
        // message. A discarded reservation must never delete that copy.
        if (!localBlobIsReferenced(current, upload.blobId, serverId)) {
            localAttachments.delete(upload.blobId, serverId)
        }
    }

    private suspend fun pruneStaleUploadsLocked(client: SynaApi?, now: Long = nowMs()) {
        val staleIds = stalePendingUploadIds(
            uploads = current.pendingAttachmentUploads,
            now = now,
            ttlMs = PENDING_UPLOAD_TTL_MS,
        )
        if (staleIds.isEmpty()) return
        val stale = current.pendingAttachmentUploads.filter { it.uploadId in staleIds }
        // A stale reservation can never become the sent attachment, so its
        // server quota, local encrypted copy, and resume file must not keep
        // consuming resources. Cancellation is best-effort; cleanup is not.
        stale.forEach { upload ->
            abandonPendingUploadLocked(client, upload, PendingUploadCancelReason.Stale)
        }
    }

    /**
     * Removes staging files that no persisted pending upload references.
     *
     * The staging directory belongs to [LocalAttachmentStore]; this sweep only
     * mirrors its `.upload-<id>.ct` naming and asks the store to delete each
     * orphan by ID. It runs under the repository mutex at startup.
     */
    private fun sweepOrphanUploadStagingLocked() {
        val keep = pendingUploadStagingIds(current)
        val directory = File(appContext.filesDir, "attachments")
        val directories = buildList {
            add(directory)
            directory.listFiles()?.filter { it.isDirectory }?.let(::addAll)
        }
        for (serverDirectory in directories) {
            val files = serverDirectory.listFiles() ?: continue
            val names = files.filter { it.isFile }.map { it.name }
            val orphans = orphanUploadStagingIds(names, keep).toSet()
            files.forEach { file ->
                if (file.name !in orphans) return@forEach
                runCatching { file.delete() }
            }
        }
    }

    private fun conversationKey(peerIdHex: String, groupIdHex: String?): String =
        groupIdHex?.let { "group:$it" } ?: peerIdHex

    /** Every conversation id that may own a notification for one server snapshot. */
    private fun conversationIdsFor(state: PersistedState): Set<String> = buildSet {
        state.messages.forEach { add(notificationConversationId(it)) }
        state.contacts.forEach { add(it.synaIdHex) }
        state.groups.forEach { add(it.groupIdHex) }
    }

    /** Same as above for an inactive server snapshot. */
    private fun conversationIdsFor(state: PersistedServerState): Set<String> = buildSet {
        state.messages.forEach { add(notificationConversationId(it)) }
        state.contacts.forEach { add(it.synaIdHex) }
        state.groups.forEach { add(it.groupIdHex) }
    }

    private data class PreparedAttachmentUpload(
        val upload: PendingAttachmentUpload,
        val stagingFile: File,
    )

    private data class EncryptedAttachmentMaterial(
        val key: String,
        val noncePrefix: String,
        val plaintextSha256: String,
        val ciphertextSha256: String,
    )

    private interface AttachmentSource {
        val sourceKey: String
        val size: Long
        val mime: String
        val fileName: String?
        fun open(): InputStream
        fun cleanup()

        /** SHA-256 of the current source bytes, used to validate resumed uploads. */
        fun contentSha256(): String {
            val digest = MessageDigest.getInstance("SHA-256")
            open().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
                buffer.fill(0)
            }
            return digest.digest().toHex()
        }
    }

    private class UriAttachmentSource(
        private val resolver: android.content.ContentResolver,
        private val uri: Uri,
        override val sourceKey: String,
        override val size: Long,
        override val mime: String,
        override val fileName: String?,
    ) : AttachmentSource {
        override fun open(): InputStream =
            resolver.openInputStream(uri)
                ?: throw IllegalArgumentException("That file could not be opened.")

        override fun cleanup() = Unit
    }

    private class FileAttachmentSource(
        private val file: File,
        override val sourceKey: String,
        override val mime: String,
        override val fileName: String?,
        private val deleteOnCleanup: Boolean,
    ) : AttachmentSource {
        override val size: Long get() = file.length()

        override fun open(): InputStream {
            if (!file.isFile) throw IllegalArgumentException("That file could not be opened.")
            return FileInputStream(file)
        }

        override fun cleanup() {
            if (deleteOnCleanup) runCatching { file.delete() }
        }
    }

    private fun fileAttachmentSource(
        file: File,
        mime: String,
        fileName: String?,
    ): AttachmentSource {
        require(file.isFile) { "That file could not be opened." }
        return FileAttachmentSource(
            file = file,
            sourceKey = "file:${file.absolutePath}",
            mime = mime,
            fileName = fileName,
            deleteOnCleanup = false,
        )
    }

    /**
     * Compares the relay's advertised checkpoint with the event it served
     * (MET-01), stores the local latest event hash, and applies the verdict.
     *
     * A mismatch means two relay answers disagree about group history. Syna
     * pauses sending and keeps local history; it never picks a winner. A relay
     * match must not clear a fork that a signed peer checkpoint reported, so a
     * peer-origin flag survives until that peer's next checkpoint agrees.
     */
    private fun applyGroupConsistencyLocked(
        groupIdHex: String,
        advertised: String?,
        servedEvent: String?,
    ) {
        val servedHash = servedEvent
            ?.takeIf { it.isNotBlank() }
            ?.let { encoded ->
                runCatching { groupEventHash(encoded.base64UrlBytes()) }.getOrNull()
            }
        val group = current.groupFor(groupIdHex) ?: return
        val comparison = GroupConsistency.matches(advertised, servedHash)
        val relayDiverged = when (comparison) {
            null -> group.consistencyDiverged
            // A peer-reported fork stays until that peer's checkpoint agrees.
            true -> group.consistencyDiverged && group.consistencyPeerIdHex.isNotBlank()
            false -> true
        }
        val peerId = if (comparison == false) "" else group.consistencyPeerIdHex
        val latestHash = servedHash ?: group.latestEventHashHex
        if (relayDiverged == group.consistencyDiverged &&
            peerId == group.consistencyPeerIdHex &&
            latestHash == group.latestEventHashHex
        ) {
            return
        }
        current = current.copy(
            groups = current.groups.map {
                if (it.groupIdHex == group.groupIdHex) {
                    it.copy(
                        consistencyDiverged = relayDiverged,
                        consistencyPeerIdHex = peerId,
                        latestEventHashHex = latestHash,
                    )
                } else {
                    it
                }
            },
        )
        persistLocked()
        publishLocked()
        if (relayDiverged && BuildConfig.DEBUG) {
            Log.w(TAG, "Group checkpoint mismatch; sending paused for $groupIdHex")
        }
    }

    /**
     * Exchanges a signed MET-01 checkpoint after a verified membership sync.
     *
     * The body is an encrypted group control message, so the relay learns
     * nothing new. Sending is best-effort and rate-limited: at most one new
     * checkpoint per group per five minutes, and never for a hash already sent.
     * The group must be MLS-enabled, which implies the members run a build that
     * understands the additive `checkpoint` message kind.
     */
    private suspend fun maybeSendPeerCheckpointLocked(
        client: SynaApi,
        identity: LocalIdentity,
        groupIdHex: String,
    ) {
        if (!GroupConsistency.CHECKPOINT_EXCHANGE_ENABLED) return
        val group = current.groupFor(groupIdHex) ?: return
        if (group.left || group.isEnded || !group.mlsEnabled) return
        val eventHash = group.latestEventHashHex
        if (eventHash.isBlank() ||
            eventHash.equals(group.lastPeerCheckpointSentHashHex, ignoreCase = true)
        ) {
            return
        }
        val now = nowMs()
        if (group.lastPeerCheckpointSentAt > 0 &&
            now - group.lastPeerCheckpointSentAt < GroupConsistency.CHECKPOINT_MIN_INTERVAL_MS
        ) {
            return
        }
        val bodyBytes = runCatching {
            encodeGroupCheckpoint(
                identity = identity,
                groupIdHex = group.groupIdHex,
                epoch = group.epoch.coerceAtLeast(0).toULong(),
                revision = group.revision.coerceAtLeast(0).toULong(),
                eventHashHex = eventHash,
            )
        }.getOrElse { failure ->
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "Could not encode peer checkpoint for $groupIdHex", failure)
            }
            return
        }
        try {
            sendGroupCheckpointLocked(
                client = client,
                identity = identity,
                group = group,
                bodyBytes = bodyBytes,
            )
        } finally {
            bodyBytes.wipe()
        }
    }

    /**
     * Sends one checkpoint control body over MLS without adding a chat row.
     *
     * The MLS ratchet advances before the ciphertext leaves the device, so the
     * state is persisted first, exactly like a normal group send. Failures are
     * best-effort: the surrounding group sync is never failed because the
     * relay refused an optional checkpoint.
     */
    private suspend fun sendGroupCheckpointLocked(
        client: SynaApi,
        identity: LocalIdentity,
        group: StoredGroup,
        bodyBytes: ByteArray,
    ) {
        val handle = mls ?: return
        val sendServerId = current.serverIdHex
        withBusyLocked {
            try {
                ensureAuthLocked(client, identity)
                if (current.pendingMlsSends.any { it.groupIdHex == group.groupIdHex }) return@withBusyLocked
                handle.selectGroup(group.groupIdHex.hexToBytes())
                val ciphertext = try {
                    handle.createMessage(identity, bodyBytes)
                } finally {
                    bodyBytes.wipe()
                }
                val protocolId = secureRandomBytes(16).toHex()
                val epoch = handle.epoch().toLong()
                val sentAt = nowMs()
                current = current.copy(
                    mlsState = captureMlsStateLocked(),
                    groups = current.groups.map {
                        if (it.groupIdHex == group.groupIdHex) {
                            it.copy(
                                mlsEpoch = epoch,
                                lastPeerCheckpointSentHashHex = group.latestEventHashHex,
                                lastPeerCheckpointSentAt = sentAt,
                            )
                        } else {
                            it
                        }
                    },
                )
                persistLocked()
                publishLocked()
                val sendToken = current.token
                mutex.unlock()
                val result = try {
                    client.sendGroupMlsMessage(
                        groupIdHex = group.groupIdHex,
                        ciphertext = ciphertext,
                        epoch = epoch,
                        kind = "application",
                        messageId = protocolId,
                        token = sendToken,
                    )
                } finally {
                    withContext(NonCancellable) { mutex.lock() }
                }
                if (current.serverIdHex.equals(sendServerId, ignoreCase = true)) {
                    current = current.copy(
                        groups = current.groups.map {
                            if (it.groupIdHex == group.groupIdHex) {
                                it.copy(mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                            } else {
                                it
                            }
                        },
                    )
                    persistLocked()
                    publishLocked()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!current.serverIdHex.equals(sendServerId, ignoreCase = true)) throw failure
                // Record the attempt so a flapping relay cannot cause a
                // checkpoint storm, but never fail the surrounding sync.
                current = current.copy(
                    groups = current.groups.map {
                        if (it.groupIdHex == group.groupIdHex) {
                            it.copy(lastPeerCheckpointSentAt = nowMs())
                        } else {
                            it
                        }
                    },
                )
                persistLocked()
                publishLocked()
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "Peer checkpoint send failed for ${group.groupIdHex}", failure)
                }
            }
        }
    }

    /**
     * Verifies one peer checkpoint and compares it with local group state.
     *
     * The signer public key comes from the member's verified identity document
     * or prekey bundle; the relay's labels are never trusted. A malformed or
     * unverifiable body is ignored and cannot clear an existing warning.
     */
    private suspend fun applyPeerCheckpointLocked(
        client: SynaApi,
        groupIdHex: String,
        senderIdHex: String,
        plaintext: ByteArray,
    ) {
        val group = current.groupFor(groupIdHex) ?: return
        val signerPublic = resolveGroupSignerPublicLocked(client, senderIdHex) ?: return
        val peer = try {
            verifyGroupCheckpoint(
                bodyBytes = plaintext,
                expectedSenderIdHex = senderIdHex,
                signingPublic = signerPublic,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "Peer checkpoint could not be verified for $groupIdHex", failure)
            }
            return
        } finally {
            signerPublic.wipe()
        }
        val peerEpoch = peer.epoch.coerceAtMost(Long.MAX_VALUE.toULong()).toLong()
        val peerRevision = peer.revision.coerceAtMost(Long.MAX_VALUE.toULong()).toLong()
        val verdict = GroupConsistency.peerVerdict(
            localGroupIdHex = group.groupIdHex,
            localEpoch = group.epoch,
            localRevision = group.revision,
            localEventHashHex = group.latestEventHashHex,
            peerGroupIdHex = peer.groupIdHex,
            peerEpoch = peerEpoch,
            peerRevision = peerRevision,
            peerEventHashHex = peer.eventHashHex,
        )
        val updated = GroupConsistency.refreshPeer(
            current = group.consistencyDiverged,
            currentPeerIdHex = group.consistencyPeerIdHex,
            verdict = verdict,
            signerIdHex = senderIdHex,
        )
        val peerId = when {
            verdict == GroupConsistency.PeerVerdict.DIVERGED -> senderIdHex
            verdict == GroupConsistency.PeerVerdict.MATCH && !updated -> ""
            else -> group.consistencyPeerIdHex
        }
        if (updated == group.consistencyDiverged && peerId == group.consistencyPeerIdHex) return
        current = current.copy(
            groups = current.groups.map {
                if (it.groupIdHex == group.groupIdHex) {
                    it.copy(
                        consistencyDiverged = updated,
                        consistencyPeerIdHex = peerId,
                    )
                } else {
                    it
                }
            },
        )
        persistLocked()
        publishLocked()
        if (updated && BuildConfig.DEBUG) {
            Log.w(
                TAG,
                "Peer checkpoint mismatch; sending paused for $groupIdHex (peer $senderIdHex)",
            )
        }
    }

    /**
     * Resolves a group member's Ed25519 signing key from a verified identity
     * document or prekey bundle. Returns null when the key cannot be trusted.
     */
    private suspend fun resolveGroupSignerPublicLocked(
        client: SynaApi,
        senderIdHex: String,
    ): ByteArray? {
        val contactPublic = current.contactFor(senderIdHex)
            ?.signingPublic
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { it.base64UrlBytes() }.getOrNull() }
            ?.takeIf { it.size == 32 }
        if (contactPublic != null) return contactPublic
        return runCatching {
            val bundle = client.fetchBundle(senderIdHex, current.token)
            val peer = try {
                verifyPeerPrekeyBundle(bundle, current.serverIdHex, nowMs().toULong())
            } finally {
                bundle.wipe()
            }
            if (!peer.synaIdHex.equals(senderIdHex, ignoreCase = true)) {
                peer.signingPublic.wipe()
                null
            } else {
                peer.signingPublic.takeIf { it.size == 32 }
            }
        }.getOrNull()
    }

    /** Refuses to send into a group whose history does not match a checkpoint. */
    private fun requireGroupConsistencyLocked(groupIdHex: String) {
        val group = current.groupFor(groupIdHex) ?: return
        check(!group.consistencyDiverged) {
            GroupConsistency.warning(group.consistencyPeerIdHex)
        }
    }

    private suspend fun fanOutGroupBodyLocked(
        groupIdHex: String,
        bodyBytes: ByteArray,
        kind: String,
        attachment: MessageAttachment?,
        text: String,
        ttlMsOverride: Long? = null,
        burnMsOverride: Long? = null,
        reply: ReplyTo? = null,
    ) {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val group = current.groupFor(groupIdHex)
            ?: throw IllegalStateException("Unknown group.")
        if (group.isEnded) {
            throw IllegalStateException(
                "This group ended because no members remain. Its history is read-only.",
            )
        }
        if (group.left) throw IllegalStateException("You left this group.")
        if (!group.mlsEnabled) {
            throw IllegalStateException(
                "This group is still setting up encryption. Try again in a moment.",
            )
        }
        sendMlsGroupBodyLocked(
            client = client,
            identity = id,
            group = group,
            bodyBytes = bodyBytes,
            kind = kind,
            attachment = attachment,
            text = text,
            ttlMsOverride = ttlMsOverride,
            burnMsOverride = burnMsOverride,
            reply = reply,
        )
    }

    /**
     * Sends already-encrypted outbox entries. Reuses the stored ciphertext, so
     * a retry after a crash cannot reuse the ratchet chain step or GCM nonce.
     */
    private suspend fun flushPendingSendsLocked(
        client: SynaApi,
        onlyMessageId: String? = null,
    ) {
        val pending = current.pendingSends.filter {
            (onlyMessageId == null || it.messageId == onlyMessageId) &&
                it.envelopeId !in inFlightEnvelopeIds
        }
        if (pending.isEmpty()) return
        // Never send an outbox entry that may not have reached disk. If the
        // last save failed, wait for a later successful save before flushing.
        if (!storeHealthy) return
        val attemptedMessageIds = pending.map { it.messageId }.toSet()
        val knownMessages = current.messages.map { it.id }.toSet()
        val completed = mutableSetOf<String>()
        val failedMessages = mutableSetOf<String>()
        val queuedMessages = mutableSetOf<String>()
        var lastFailure: String? = null
        for (entry in pending) {
            if (entry.messageId !in knownMessages) {
                completed += entry.envelopeId
                continue
            }
            val isDirect = entry.chatIdHex == entry.recipientIdHex
            if (isDirect && entry.recipientIdHex in current.blockedPeerIds) {
                failedMessages += entry.messageId
                completed += entry.envelopeId
                continue
            }
            if (!isDirect &&
                (current.groupFor(entry.chatIdHex)?.hasMember(entry.recipientIdHex) != true)
            ) {
                failedMessages += entry.messageId
                completed += entry.envelopeId
                continue
            }
            try {
                client.sendEnvelope(
                    entry.envelopeId,
                    entry.recipientIdHex,
                    entry.envelope.base64UrlBytes(),
                    current.token,
                )
                completed += entry.envelopeId
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure is ApiException && failure.status == 401) throw failure
                if (isQueueableSendFailure(failure)) {
                    queuedMessages += entry.messageId
                } else {
                    failedMessages += entry.messageId
                }
                lastFailure = displayError(failure)
            }
        }
        val remaining = current.pendingSends.filterNot { it.envelopeId in completed }
        val remainingMessageIds = remaining.map { it.messageId }.toSet()
        current = current.copy(
            pendingSends = remaining,
            messages = current.messages.map { message ->
                if (message.id !in attemptedMessageIds) {
                    message
                } else {
                    when {
                        message.id in failedMessages -> message.copy(status = MessageStatus.FAILED)
                        message.id in queuedMessages || message.id in remainingMessageIds ->
                            message.copy(status = MessageStatus.QUEUED)
                        else -> message.copy(status = MessageStatus.SENT)
                    }
                }
            },
        )
        if (lastFailure != null) {
            error = lastFailure
        } else if (completed.isNotEmpty()) {
            connected = true
            syncError = null
        }
        persistLocked()
        publishLocked()
    }

    /**
     * Retries queued reaction control bodies with their exact stored ciphertext.
     * Direct reactions use the mailbox envelope; group reactions use the MLS
     * application endpoint. Permanent 4xx rejections are dropped so one bad
     * entry cannot block the queue forever.
     */
    private suspend fun flushPendingReactionsLocked(client: SynaApi) {
        if (current.pendingReactions.isEmpty()) return
        if (!storeHealthy) return
        var changed = false
        for (entry in current.pendingReactions.toList()) {
            try {
                if (entry.kind == "mls") {
                    if (current.pendingMlsSends.any { it.groupIdHex == entry.chatIdHex }) break
                    val bytes = entry.ciphertext.base64UrlBytes()
                    try {
                        val result = client.sendGroupMlsMessage(
                            groupIdHex = entry.chatIdHex,
                            ciphertext = bytes,
                            epoch = entry.epoch,
                            kind = "application",
                            messageId = entry.messageId,
                            token = current.token,
                        )
                        current = current.copy(
                            pendingReactions = current.pendingReactions.filterNot {
                                it.id == entry.id
                            },
                            groups = current.groups.map {
                                if (it.groupIdHex == entry.chatIdHex) {
                                    it.copy(mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                                } else {
                                    it
                                }
                            },
                        )
                        changed = true
                    } finally {
                        bytes.wipe()
                    }
                } else {
                    val envelope = entry.envelope.base64UrlBytes()
                    try {
                        client.sendEnvelope(
                            entry.envelopeId,
                            entry.chatIdHex,
                            envelope,
                            current.token,
                        )
                    } finally {
                        envelope.wipe()
                    }
                    current = current.copy(
                        pendingReactions = current.pendingReactions.filterNot {
                            it.id == entry.id
                        },
                    )
                    changed = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApiException) {
                if (failure.status == 401) throw failure
                val permanent = isPermanentControlFailure(failure)
                if (permanent) {
                    current = current.copy(
                        pendingReactions = current.pendingReactions.filterNot {
                            it.id == entry.id
                        },
                    )
                    error = "A queued reaction could not be sent: ${displayError(failure)}"
                    changed = true
                    continue
                }
                error = displayError(failure)
                changed = true
                break
            } catch (failure: Exception) {
                error = displayError(failure)
                changed = true
                break
            }
        }
        if (changed) {
            persistLocked()
            publishLocked()
        }
    }

    /**
     * Retries queued edit control bodies with their exact stored ciphertext.
     * Direct edits use the mailbox envelope; group edits use the MLS application
     * endpoint. Permanent 4xx rejections are dropped so one bad entry cannot
     * block the queue forever.
     */
    private suspend fun flushPendingEditsLocked(client: SynaApi) {
        if (current.pendingEdits.isEmpty()) return
        if (!storeHealthy) return
        val beforePrune = current.pendingEdits
        prunePendingEditsLocked()
        if (current.pendingEdits !== beforePrune) {
            persistLocked()
            publishLocked()
        }
        if (current.pendingEdits.isEmpty()) return
        var changed = false
        for (entry in current.pendingEdits.toList()) {
            try {
                if (entry.kind == "mls") {
                    if (current.pendingMlsSends.any { it.groupIdHex == entry.chatIdHex }) break
                    val bytes = entry.ciphertext.base64UrlBytes()
                    try {
                        val result = client.sendGroupMlsMessage(
                            groupIdHex = entry.chatIdHex,
                            ciphertext = bytes,
                            epoch = entry.epoch,
                            kind = "application",
                            messageId = entry.messageId,
                            token = current.token,
                        )
                        current = current.copy(
                            pendingEdits = current.pendingEdits.filterNot {
                                it.id == entry.id
                            },
                            groups = current.groups.map {
                                if (it.groupIdHex == entry.chatIdHex) {
                                    it.copy(mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                                } else {
                                    it
                                }
                            },
                        )
                        changed = true
                    } finally {
                        bytes.wipe()
                    }
                } else {
                    val envelope = entry.envelope.base64UrlBytes()
                    try {
                        client.sendEnvelope(
                            entry.envelopeId,
                            entry.chatIdHex,
                            envelope,
                            current.token,
                        )
                    } finally {
                        envelope.wipe()
                    }
                    current = current.copy(
                        pendingEdits = current.pendingEdits.filterNot {
                            it.id == entry.id
                        },
                    )
                    changed = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApiException) {
                if (failure.status == 401) throw failure
                val permanent = isPermanentControlFailure(failure)
                if (permanent) {
                    current = current.copy(
                        pendingEdits = current.pendingEdits.filterNot {
                            it.id == entry.id
                        },
                    )
                    error = "A queued edit could not be sent: ${displayError(failure)}"
                    changed = true
                    continue
                }
                error = displayError(failure)
                changed = true
                break
            } catch (failure: Exception) {
                error = displayError(failure)
                changed = true
                break
            }
        }
        if (changed) {
            persistLocked()
            publishLocked()
        }
    }

    /**
     * Cancels one queued direct or group message before it reaches the relay.
     *
     * Only a message still in [MessageStatus.QUEUED] can be cancelled. The
     * exact encrypted outbox entry is removed under the repository mutex, the
     * bubble becomes [MessageStatus.CANCELLED], and the ratchet/MLS state is
     * kept unchanged. A [MessageStatus.SENDING] message is already in flight
     * and is refused. Any staging file for a pending attachment upload that
     * belongs to this queued message is removed; its blob stays because the
     * cancelled message still references it.
     */
    suspend fun cancelQueuedMessage(
        messageId: String,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        when (val result = current.cancelQueuedSend(messageId, expectedServerId)) {
            is QueuedSendCancelResult.Rejected -> {
                throw IllegalStateException(queuedSendCancelMessage(result.reason))
            }
            is QueuedSendCancelResult.Cancelled -> {
                current = result.state
                error = null
                notice = "Queued message cancelled. It will not be sent."
                persistLocked()
                publishLocked()
                result.discardedUploads.forEach { upload ->
                    discardPendingUploadLocallyLocked(upload)
                }
            }
        }
    }

    suspend fun retryMessage(messageId: String) = mutex.withLock {
        val failed = current.messages.firstOrNull {
            it.id == messageId && it.outgoing && it.status == MessageStatus.FAILED
        } ?: throw IllegalArgumentException("That message is no longer available.")
        val pendingForMessage = current.pendingSends.filter { it.messageId == messageId }
        if (pendingForMessage.isNotEmpty()) {
            val client = api ?: throw IllegalStateException("Connect to a server first.")
            val id = identity ?: throw IllegalStateException("Create your identity first.")
            ensureAuthLocked(client, id)
            current = current.copy(
                messages = current.messages.map {
                    if (it.id == messageId) it.copy(status = MessageStatus.SENDING) else it
                },
            )
            persistLocked()
            publishLocked()
            flushPendingSendsLocked(client, onlyMessageId = messageId)
            return@withLock
        }
        val peerId = failed.peerIdHex
        val text = failed.text
        // A retry must preserve the original expiry semantics even if the chat
        // setting changed after the first attempt.
        val originalTtlMs = if (failed.expiresAt > failed.timestamp) {
            failed.expiresAt - failed.timestamp
        } else {
            0L
        }
        val originalBurnMs = failed.burnAfterReadMs
        val originalReply = replyFromMessage(failed)
        current = current.copy(messages = current.messages.filterNot { it.id == messageId })
        persistLocked()
        publishLocked()
        val attachment = failed.attachment
        if (failed.groupIdHex != null) {
            if (attachment == null) {
                val encoded = encodeTextMessage(
                    text,
                    originalTtlMs.takeIf { it > 0 }?.toULong(),
                    originalBurnMs.takeIf { it > 0 }?.toULong(),
                    originalReply?.senderIdHex,
                    originalReply?.preview,
                )
                fanOutGroupBodyLocked(
                    groupIdHex = failed.groupIdHex,
                    bodyBytes = encoded,
                    kind = "text",
                    attachment = null,
                    text = text,
                    ttlMsOverride = originalTtlMs,
                    burnMsOverride = originalBurnMs,
                    reply = originalReply,
                )
            } else {
                val groupBody = encodeAttachmentMessage(
                    failed.kind,
                    attachment.blobId.hexToBytes(),
                    attachment.key.base64UrlBytes(),
                    attachment.noncePrefix.base64UrlBytes(),
                    attachment.plaintextSize.toULong(),
                    attachment.ciphertextSize.toULong(),
                    attachment.sha256.hexToBytes(),
                    attachment.mime,
                    attachment.fileName,
                    attachment.durationMs?.toULong(),
                    originalTtlMs.takeIf { it > 0 }?.toULong(),
                    originalBurnMs.takeIf { it > 0 }?.toULong(),
                    originalReply?.senderIdHex,
                    originalReply?.preview,
                )
                fanOutGroupBodyLocked(
                    groupIdHex = failed.groupIdHex,
                    bodyBytes = groupBody,
                    kind = failed.kind,
                    attachment = attachment,
                    text = text,
                    ttlMsOverride = originalTtlMs,
                    burnMsOverride = originalBurnMs,
                    reply = originalReply,
                )
            }
        } else if (attachment == null) {
            sendMessageLocked(
                peerId,
                text,
                ttlMsOverride = originalTtlMs,
                burnMsOverride = originalBurnMs,
                reply = originalReply,
            )
        } else {
            val body = encodeAttachmentMessage(
                failed.kind,
                attachment.blobId.hexToBytes(),
                attachment.key.base64UrlBytes(),
                attachment.noncePrefix.base64UrlBytes(),
                attachment.plaintextSize.toULong(),
                attachment.ciphertextSize.toULong(),
                attachment.sha256.hexToBytes(),
                attachment.mime,
                attachment.fileName,
                attachment.durationMs?.toULong(),
                originalTtlMs.takeIf { it > 0 }?.toULong(),
                originalBurnMs.takeIf { it > 0 }?.toULong(),
                originalReply?.senderIdHex,
                originalReply?.preview,
            )
            sendPreparedBodyLocked(
                peerIdHex = peerId,
                bodyBytes = body,
                kind = failed.kind,
                attachment = attachment,
                text = text,
                displayName = null,
                ttlMsOverride = originalTtlMs,
                burnMsOverride = originalBurnMs,
                reply = originalReply,
            )
        }
    }

    fun markRead(peerIdHex: String, expectedServerId: String? = null) {
        scope.launch {
            mutex.withLock {
                if (expectedServerId != null &&
                    !expectedServerId.equals(current.serverIdHex, ignoreCase = true)
                ) {
                    return@withLock
                }
                // Burn timers start only from actual message visibility
                // (markBurnVisible), never merely from opening the chat.
                val toAcknowledge = current.messages.filter {
                    it.peerIdHex == peerIdHex && !it.outgoing && !it.receiptSent &&
                        it.burnAfterReadMs == 0L
                }
                val changedRead = current.messages.any {
                    it.peerIdHex == peerIdHex && !it.outgoing && !it.read
                }
                if (toAcknowledge.isEmpty() && !changedRead) return@withLock
                current = current.copy(
                    messages = current.messages.map {
                        if (it.peerIdHex == peerIdHex && !it.outgoing) it.copy(read = true) else it
                    },
                )
                persistLocked()
                publishLocked()
                if (toAcknowledge.isNotEmpty() && current.settings.readReceipts) {
                    sendReceiptLocked(peerIdHex, toAcknowledge)
                }
            }
        }
    }

    /**
     * Starts burn timers for messages the UI actually rendered.
     *
     * Only these messages produce the forced minimal receipt; unrelated read
     * state is never disclosed when general receipts are off.
     */
    suspend fun markBurnVisible(peerIdHex: String, messageIds: Set<String>) = mutex.withLock {
        if (messageIds.isEmpty()) return@withLock
        val openedAt = nowMs()
        val toOpen = current.messages.filter {
            it.peerIdHex == peerIdHex &&
                !it.outgoing &&
                it.id in messageIds &&
                it.burnAfterReadMs > 0 &&
                it.expiresAt == 0L
        }
        if (toOpen.isEmpty()) return@withLock
        val openedIds = toOpen.map { it.id }.toSet()
        current = current.copy(
            messages = current.messages.map {
                if (it.id in openedIds) {
                    it.copy(read = true, expiresAt = openedAt + it.burnAfterReadMs)
                } else {
                    it
                }
            },
        )
        persistLocked()
        publishLocked()
        val toReceipt = toOpen.filter { !it.receiptSent }
        if (toReceipt.isNotEmpty()) {
            sendReceiptLocked(peerIdHex, toReceipt)
        }
    }

    /**
     * Starts group burn timers for messages the group UI actually rendered.
     *
     * Groups have no per-member read receipts in v1, so this only deletes the
     * local copy. The sender falls back to [BURN_SENDER_FALLBACK_MS].
     */
    suspend fun markGroupBurnVisible(groupIdHex: String, messageIds: Set<String>) =
        mutex.withLock {
            if (messageIds.isEmpty()) return@withLock
            val openedAt = nowMs()
            val toOpen = current.messages.filter {
                it.groupIdHex == groupIdHex &&
                    !it.outgoing &&
                    it.id in messageIds &&
                    it.burnAfterReadMs > 0 &&
                    it.expiresAt == 0L
            }
            if (toOpen.isEmpty()) return@withLock
            val openedIds = toOpen.map { it.id }.toSet()
            current = current.copy(
                messages = current.messages.map {
                    if (it.id in openedIds) {
                        it.copy(read = true, expiresAt = openedAt + it.burnAfterReadMs)
                    } else {
                        it
                    }
                },
            )
            persistLocked()
            publishLocked()
        }

    /** Deletes locally expired messages promptly while a chat is open. */
    suspend fun sweepExpired() = mutex.withLock {
        purgeExpiredMessagesLocked()
    }

    /** Retries read/burn receipts until each one is acknowledged. */
    private suspend fun retryPendingReceiptsLocked(client: SynaApi) {
        val pending = current.messages.filter {
            !it.outgoing &&
                !it.receiptSent &&
                (
                    (it.burnAfterReadMs > 0 && it.expiresAt > 0) ||
                        (current.settings.readReceipts && it.read)
                    )
        }
        if (pending.isEmpty()) return
        for ((peerIdHex, messages) in pending.groupBy { it.peerIdHex }) {
            ensureAuthLocked(client, identity ?: return)
            sendReceiptLocked(peerIdHex, messages)
        }
    }

    private suspend fun sendReceiptLocked(peerIdHex: String, messages: List<ChatMessage>) {
        val id = identity ?: return
        val client = api ?: return
        val session = sessions[peerIdHex] ?: return
        val protocolIds = messages.mapNotNull { message ->
            if (message.id.length == 32) {
                runCatching { message.id.hexToBytes() }.getOrNull()
            } else {
                null
            }
        }
        if (protocolIds.isEmpty()) return
        try {
            ensureAuthLocked(client, id)
            val envelope = session.encryptReceipt(protocolIds, nowMs().toULong())
            val envelopeId = secureRandomBytes(16).toHex()
            // Persist the advanced chain state before the receipt leaves the
            // device; otherwise a crash could reuse this nonce for a different
            // receipt payload.
            current = current.copy(sessions = upsertSessionLocked(peerIdHex, session))
            persistLocked()
            client.sendEnvelope(envelopeId, peerIdHex, envelope, current.token)
            val acknowledged = protocolIds.map { it.toHex() }.toSet()
            current = current.copy(
                messages = current.messages.map {
                    if (!it.outgoing && it.peerIdHex == peerIdHex && it.id in acknowledged) {
                        it.copy(receiptSent = true)
                    } else {
                        it
                    }
                },
            )
            persistLocked()
        } catch (failure: Exception) {
            Log.w(TAG, "Read receipt failed: ${failure.javaClass.simpleName}")
            syncError = "A read receipt could not be sent."
            publishLocked()
        }
    }

    fun sendTyping(peerIdHex: String) {
        if (!current.settings.typingIndicators) return
        val now = nowMs()
        if (now - (lastTypingSent[peerIdHex] ?: 0) < TYPING_THROTTLE_MS) return
        lastTypingSent[peerIdHex] = now
        scope.launch {
            mutex.withLock {
                val session = sessions[peerIdHex] ?: return@withLock
                val client = api ?: return@withLock
                if (!connected) return@withLock
                val envelope = runCatching {
                    session.encryptTyping(nowMs().toULong())
                }.getOrNull() ?: return@withLock
                // Persist before sending for the same nonce-reuse reason as
                // message and receipt envelopes.
                current = current.copy(sessions = upsertSessionLocked(peerIdHex, session))
                persistLocked()
                val sendToken = current.token
                // A typing ping is best-effort and short-lived. Do not hold the
                // state mutex while the relay responds; the next keystroke or
                // send must never queue behind it.
                mutex.unlock()
                try {
                    client.sendEnvelope(
                        secureRandomBytes(16).toHex(),
                        peerIdHex,
                        envelope,
                        sendToken,
                    )
                } catch (_: Exception) {
                    // Typing indicators are best-effort and must not surface errors.
                } finally {
                    withContext(NonCancellable) { mutex.lock() }
                }
            }
        }
    }

    /** The locally stored composer draft for a conversation, or an empty string. */
    fun draftFor(peerIdHex: String): String = current.draftsByPeer[peerIdHex].orEmpty()

    /**
     * Stores the raw typed draft for one conversation. Text is bounded to the
     * message limits and blank input removes the entry. The write is debounced
     * by the composers so typing does not save on every keystroke.
     */
    suspend fun setDraft(
        peerIdHex: String,
        text: String,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        if (expectedServerId != null &&
            !expectedServerId.equals(current.serverIdHex, ignoreCase = true)
        ) {
            return@withLock
        }
        val stored = draftTextOrNull(text)
        val drafts = if (stored == null) {
            current.draftsByPeer - peerIdHex
        } else {
            current.draftsByPeer + (peerIdHex to stored)
        }
        if (drafts == current.draftsByPeer) return@withLock
        current = current.copy(draftsByPeer = drafts)
        persistLocked()
        publishLocked()
    }

    /**
     * Pins or unpins one local message in a conversation.
     *
     * Only an unexpired text, image, file, or voice chat row that belongs to
     * [conversationId] can be pinned. Pins are newest-first, capped at
     * [MAX_PINNED_MESSAGES_PER_CONVERSATION], and stored only on this device;
     * no relay request is made and other members never see them.
     */
    suspend fun togglePinnedMessage(conversationId: String, messageId: String) = mutex.withLock {
        val conversation = conversationId.trim()
        val id = messageId.trim()
        require(conversation.isNotEmpty() && id.isNotEmpty()) {
            "Choose a conversation and message to pin."
        }
        val message = current.messages.firstOrNull {
            it.id == id && it.peerIdHex == conversation
        } ?: throw IllegalStateException("That message is no longer on this device.")
        val now = nowMs()
        if (message.isExpired(now)) {
            throw IllegalStateException("That message is no longer available to pin.")
        }
        if (!canPinMessage(message)) {
            throw IllegalStateException(
                "Only text, photo, file, and voice messages can be pinned.",
            )
        }
        val updated = current.togglePinnedMessage(conversation, id, now)
        if (updated.pinnedMessageIdsByConversation == current.pinnedMessageIdsByConversation) {
            return@withLock
        }
        current = updated
        persistLocked()
        publishLocked()
    }

    /**
     * Removes one local pin. Unlike [togglePinnedMessage], a stale pin can be
     * cleared even when its message was already deleted or expired, which lets
     * the pinned-messages sheet clean up a missing target.
     */
    suspend fun unpinMessage(conversationId: String, messageId: String) = mutex.withLock {
        val conversation = conversationId.trim()
        val id = messageId.trim()
        if (conversation.isEmpty() || id.isEmpty()) return@withLock
        val existing = current.pinnedMessageIdsFor(conversation)
        if (id !in existing) return@withLock
        val remaining = existing.filterNot { it == id }
        current = current.copy(
            pinnedMessageIdsByConversation = if (remaining.isEmpty()) {
                current.pinnedMessageIdsByConversation - conversation
            } else {
                current.pinnedMessageIdsByConversation + (conversation to remaining)
            },
        )
        persistLocked()
        publishLocked()
    }

    suspend fun clearChat(peerIdHex: String) = mutex.withLock {
        val removed = current.messages.filter { it.peerIdHex == peerIdHex }
        val removedIds = removed.map { it.id }.toSet()
        current = current.copy(
            messages = current.messages.filterNot { it.peerIdHex == peerIdHex },
            pendingSends = current.pendingSends.filterNot { it.messageId in removedIds },
        )
        persistLocked()
        publishLocked()
        withContext(Dispatchers.IO) {
            for (message in removed) {
                message.attachment?.let { deleteLocalBlobIfUnreferencedLocked(it.blobId) }
            }
        }
    }

    /**
     * Removes one local message and its cached attachment. Any pending send for
     * that message is cancelled first so an unsent message does not remain in
     * the outbox. Server history, the other party, and group membership are
     * untouched.
     */
    suspend fun deleteMessageForMe(messageId: String) = mutex.withLock {
        val message = current.messages.firstOrNull { it.id == messageId }
            ?: return@withLock
        val cancelledPending = current.pendingSends.any { it.messageId == messageId }
        current = current.withoutLocalMessage(messageId)
        error = null
        notice = if (cancelledPending) {
            "Message deleted for you and its pending send cancelled."
        } else {
            "Message deleted for you."
        }
        persistLocked()
        publishLocked()
        withContext(Dispatchers.IO) {
            message.attachment?.let { deleteLocalBlobIfUnreferencedLocked(it.blobId) }
        }
    }

    /**
     * Marks the newest incoming message in a conversation unread. Receipts
     * already sent are not retracted and no new receipt is sent.
     */
    suspend fun markUnread(conversationId: String): Boolean = mutex.withLock {
        val updated = current.markLatestIncomingUnread(conversationId)
        if (updated == null) {
            error = null
            notice = "No incoming message to mark unread."
            publishLocked()
            return@withLock false
        }
        current = updated
        error = null
        notice = "Marked unread."
        persistLocked()
        publishLocked()
        true
    }

    suspend fun deleteContact(peerIdHex: String) = mutex.withLock {
        val contact = current.contactFor(peerIdHex)
            ?: throw IllegalStateException("That contact is no longer on this device.")
        val removedMessages = current.messages.filter { it.peerIdHex == peerIdHex }
        typingPeers.remove(peerIdHex)
        lastTypingSent.remove(peerIdHex)
        if (activeChatPeer == peerIdHex) activeChatPeer = null
        // Keep a hidden profile and ratchet session. Shared groups need the
        // contact's signing key, avatar, and pairwise session to keep working;
        // the session also lets a future 1:1 message re-surface the contact
        // instead of being undecryptable.
        current = current.hideContactConversation(peerIdHex)
        current = current.copy(
            pendingSends = current.pendingSends.filterNot { it.chatIdHex == peerIdHex },
            pendingProfilePeers = current.pendingProfilePeers.filterNot { it == peerIdHex },
        )
        error = null
        notice = "${contact.displayName} removed from contacts."
        persistLocked()
        publishLocked()
        withContext(Dispatchers.IO) {
            for (message in removedMessages) {
                message.attachment?.let { deleteLocalBlobIfUnreferencedLocked(it.blobId) }
            }
        }
    }

    suspend fun setMuted(peerIdHex: String, muted: Boolean) = mutex.withLock {
        applyMuteLocked(peerIdHex, if (muted) MUTE_UNTIL_ALWAYS else 0L)
    }

    /**
     * Applies one of the timed mute choices. Null and 0 restore notifications,
     * -1 mutes permanently, and 1, 8, or 168 adds that many hours. Permanent
     * mutes also keep the legacy [PersistedState.mutedPeerIds] entry current.
     */
    suspend fun setMuteDuration(peerIdHex: String, hours: Int?) = mutex.withLock {
        if (hours != null &&
            hours != 0 &&
            hours != MUTE_DURATION_ALWAYS &&
            hours != MUTE_DURATION_ONE_HOUR &&
            hours != MUTE_DURATION_EIGHT_HOURS &&
            hours != MUTE_DURATION_ONE_WEEK
        ) {
            throw IllegalArgumentException("Choose off, 1 hour, 8 hours, 1 week, or always.")
        }
        val now = nowMs()
        applyMuteLocked(peerIdHex, mutedUntilForSelection(hours, now), now)
    }

    /** Sets an exact mute deadline; a deadline at or before now restores notifications. */
    suspend fun setMutedUntil(peerIdHex: String, untilMs: Long) = mutex.withLock {
        val now = nowMs()
        val normalized = when {
            untilMs == MUTE_UNTIL_ALWAYS -> MUTE_UNTIL_ALWAYS
            untilMs > now -> untilMs
            else -> 0L
        }
        applyMuteLocked(peerIdHex, normalized, now)
    }

    private fun applyMuteLocked(peerIdHex: String, untilMs: Long, now: Long = nowMs()) {
        val contact = current.contactFor(peerIdHex)
        val group = current.groupFor(peerIdHex)
        val name = contact?.displayName ?: group?.name ?: "This chat"
        val permanent = untilMs == MUTE_UNTIL_ALWAYS
        val active = untilMs > now
        // Drop other expired entries while writing so mute maps stay bounded.
        val activeMutes = current.mutedUntilByPeer.filterValues { it > now }
        current = current.copy(
            mutedPeerIds = when {
                permanent -> (current.mutedPeerIds + peerIdHex).distinct()
                else -> current.mutedPeerIds.filterNot { it == peerIdHex }
            },
            mutedUntilByPeer = if (active) {
                activeMutes + (peerIdHex to untilMs)
            } else {
                activeMutes - peerIdHex
            },
        )
        error = null
        notice = when {
            !active -> "$name notifications restored."
            permanent -> "$name muted."
            else -> "$name muted for ${muteLabel(untilMs, now)}."
        }
        persistLocked()
        publishLocked()
    }

    suspend fun setArchived(
        peerIdHex: String,
        archived: Boolean,
        expectedServerId: String? = null,
    ) = mutex.withLock {
        requireServerScopeLocked(
            expectedServerId,
            "This conversation belongs to another server.",
        )
        val contact = current.contactFor(peerIdHex)
        val group = current.groupFor(peerIdHex)
        val name = contact?.displayName ?: group?.name ?: "This chat"
        current = current.copy(
            archivedPeerIds = if (archived) {
                (current.archivedPeerIds + peerIdHex).distinct()
            } else {
                current.archivedPeerIds.filterNot { it == peerIdHex }
            },
        )
        error = null
        notice = if (archived) "$name archived." else "$name restored to Chats."
        persistLocked()
        publishLocked()
    }

    suspend fun setDisappearing(peerIdHex: String, durationMs: Long) = mutex.withLock {
        if (durationMs != 0L &&
            durationMs != 60L * 60 * 1000 &&
            durationMs != 24L * 60 * 60 * 1000 &&
            durationMs != 7L * 24 * 60 * 60 * 1000
        ) {
            throw IllegalArgumentException("Choose off, 1 hour, 1 day, or 7 days.")
        }
        current = current.copy(
            disappearingByPeer = if (durationMs == 0L) {
                current.disappearingByPeer - peerIdHex
            } else {
                current.disappearingByPeer + (peerIdHex to durationMs)
            },
            burnAfterReadByPeer = if (durationMs > 0L) {
                current.burnAfterReadByPeer - peerIdHex
            } else {
                current.burnAfterReadByPeer
            },
        )
        error = null
        persistLocked()
        publishLocked()
    }

    suspend fun setBurnAfterRead(peerIdHex: String, durationMs: Long) = mutex.withLock {
        require(current.contactFor(peerIdHex) != null || current.isGroupConversation(peerIdHex)) {
            "Open a chat or group before choosing burn-after-reading."
        }
        if (durationMs != 0L &&
            durationMs != 8_000L &&
            durationMs != 30_000L &&
            durationMs != 120_000L
        ) {
            throw IllegalArgumentException("Choose off, 8 seconds, 30 seconds, or 2 minutes.")
        }
        current = current.copy(
            burnAfterReadByPeer = if (durationMs == 0L) {
                current.burnAfterReadByPeer - peerIdHex
            } else {
                current.burnAfterReadByPeer + (peerIdHex to durationMs)
            },
            disappearingByPeer = if (durationMs > 0L) {
                current.disappearingByPeer - peerIdHex
            } else {
                current.disappearingByPeer
            },
        )
        error = null
        persistLocked()
        publishLocked()
    }

    private fun disappearingMsFor(peerIdHex: String): Long =
        current.disappearingByPeer[peerIdHex] ?: 0L

    private fun burnMsFor(peerIdHex: String): Long =
        current.burnAfterReadByPeer[peerIdHex] ?: 0L

    private fun expiresAtFor(peerIdHex: String, now: Long): Long =
        expiryFromTtl(disappearingMsFor(peerIdHex), now)

    private fun expiryFromTtl(ttlMs: Long, now: Long): Long =
        if (ttlMs > 0) now + ttlMs else 0

    private fun purgeExpiredMessagesLocked(): Boolean {
        val now = nowMs()
        val expired = current.messages.filter { it.expiresAt in 1..now || it.burnFallbackExpired(now) }
        if (expired.isEmpty()) return false
        val expiredIds = expired.map { it.id }.toSet()
        current = current.copy(
            messages = current.messages.filterNot {
                it.expiresAt in 1..now || it.burnFallbackExpired(now)
            },
            pendingSends = current.pendingSends.filterNot { it.messageId in expiredIds },
        )
        for (message in expired) {
            message.attachment?.let { deleteLocalBlobIfUnreferencedLocked(it.blobId) }
        }
        persistLocked()
        publishLocked()
        return true
    }

    suspend fun setBlocked(peerIdHex: String, blocked: Boolean) = mutex.withLock {
        val contact = current.contactFor(peerIdHex)
            ?: throw IllegalStateException("That contact is no longer on this device.")
        val droppedPending = if (blocked) {
            current.pendingSends.filter {
                it.chatIdHex == peerIdHex && it.recipientIdHex == peerIdHex
            }
        } else {
            emptyList()
        }
        val droppedMessageIds = droppedPending.map { it.messageId }.toSet()
        current = current.copy(
            messages = current.messages.map {
                if (it.id in droppedMessageIds) it.copy(status = MessageStatus.FAILED) else it
            },
            pendingProfilePeers = if (blocked) {
                current.pendingProfilePeers.filterNot { it == peerIdHex }
            } else {
                current.pendingProfilePeers
            },
            blockedPeerIds = if (blocked) {
                (current.blockedPeerIds + peerIdHex).distinct()
            } else {
                current.blockedPeerIds.filterNot { it == peerIdHex }
            },
            pendingSends = if (blocked) {
                current.pendingSends - droppedPending.toSet()
            } else {
                current.pendingSends
            },
        )
        typingPeers.remove(peerIdHex)
        error = null
        notice = if (blocked) {
            "${contact.displayName} blocked. New direct messages are discarded on this device."
        } else {
            "${contact.displayName} unblocked."
        }
        persistLocked()
        publishLocked()
    }

    fun updateSettings(settings: Settings) {
        scope.launch {
            val previous = mutex.withLock {
                val before = current.settings
                current = current.copy(settings = settings)
                persistLocked()
                publishLocked()
                before
            }
            if (previous.pushNotificationsEnabled != settings.pushNotificationsEnabled) {
                applyPushPreference(
                    PushDeliveryPolicy.toggleAction(
                        wasEnabled = previous.pushNotificationsEnabled,
                        enabled = settings.pushNotificationsEnabled,
                        hasSession = current.token.isNotBlank(),
                    ),
                )
            }
        }
    }

    /**
     * Applies the user's push switch to the relay (MET-06).
     *
     * Turning push off removes the stored wake endpoint so the distributor no
     * longer sees delivery timing for this identity; turning it on registers
     * again immediately instead of waiting for the next profile sync. Wake
     * delivery is best-effort either way, so the foreground service keeps
     * working when the relay has no endpoint.
     */
    private suspend fun applyPushPreference(action: PushDeliveryPolicy.ToggleAction) {
        mutex.withLock {
            pushRegistrationMemo.invalidate()
            val client = api
            val token = current.token
            when (action) {
                PushDeliveryPolicy.ToggleAction.UNREGISTER -> {
                    if (client != null && token.isNotBlank()) {
                        runCatching { client.unregisterPush(token) }
                    }
                    PushRegistrationStatus.markUnavailable("disabled in settings")
                }
                PushDeliveryPolicy.ToggleAction.REGISTER ->
                    syncPushRegistrationLocked(force = true)
                PushDeliveryPolicy.ToggleAction.NONE -> Unit
            }
        }
    }

    suspend fun reconnect() = mutex.withLock {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        if (current.serverUrl.isBlank()) throw IllegalStateException("Add a server first.")
        pinRotationDismissed = false
        withBusyLocked {
            try {
                val client = SynaApi(
                    current.serverUrl,
                    pinnedTlsFingerprint = normalizeTlsFingerprint(current.tlsFingerprintHex),
                    allowUnknownCertificate = current.tlsFingerprintHex.isBlank(),
                )
                api = client
                pushRegistrationMemo.invalidate()
                ensureAuthLocked(client, id, force = true)
                connected = true
                pinRotation = null
                syncError = null
                error = null
                persistLocked()
                publishLocked()
                startPollingLocked()
            } catch (failure: Exception) {
                connected = false
                if (failure is TlsPinMismatchException) {
                    handlePinMismatchLocked(failure)
                }
                syncError = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /**
     * Trusts the exact certificate that was reviewed and re-pins it.
     *
     * Before persisting anything the server is probed again without
     * credentials. The signed hello must still name the stored server ID and
     * the certificate must still match [request]. A changed identity refuses the
     * re-pin and keeps the server unreachable.
     */
    suspend fun confirmTlsPinRotation(
        request: PinRotationRequest,
        userConfirmed: Boolean,
    ) = mutex.withLock {
        val pending = pinRotation
            ?: throw IllegalStateException("There is no certificate change waiting for review.")
        if (!tlsFingerprintsMatch(pending.newTlsFingerprint, request.newTlsFingerprint) ||
            !pending.serverId.equals(request.serverId, ignoreCase = true)
        ) {
            throw IllegalStateException("That certificate change is no longer pending.")
        }
        if (!userConfirmed) {
            throw IllegalArgumentException("Confirm that you trust the new certificate.")
        }
        if (!tlsFingerprintsMatch(current.tlsFingerprintHex, pending.oldTlsFingerprint)) {
            pinRotation = null
            publishLocked()
            throw IllegalStateException(
                "The saved certificate pin changed. Reconnect to review the server again.",
            )
        }
        withBusyLocked("Checking the new certificate…") {
            try {
                val probed = probePinRotationLocked(
                    baseUrl = pending.baseUrl,
                    expectedObservedFingerprint = pending.newTlsFingerprint,
                    observedHost = pending.host,
                )
                val approved = canConfirmTlsPinRotation(
                    request = pending,
                    storedServerId = current.serverIdHex,
                    observedServerId = probed.observedServerId,
                    observedFingerprint = probed.newTlsFingerprint,
                    userConfirmed = true,
                )
                if (!approved) {
                    if (!pending.identityMatches ||
                        !pending.serverId.equals(probed.observedServerId, ignoreCase = true)
                    ) {
                        pinRotation = probed.copy(identityMatches = false)
                    }
                    throw IllegalStateException(
                        "The server identity changed. Remove it and add it again; " +
                            "the new certificate was not trusted.",
                    )
                }
                current = current.copy(
                    tlsFingerprintHex = probed.newTlsFingerprint,
                    tlsPinSource = TlsPinSource.ROTATION,
                )
                pinRotation = null
                pinRotationDismissed = false
                persistLocked()
                val id = identity
                    ?: throw IllegalStateException("Create your identity first.")
                val client = SynaApi(
                    current.serverUrl,
                    pinnedTlsFingerprint = probed.newTlsFingerprint,
                    allowUnknownCertificate = false,
                )
                api = client
                pushRegistrationMemo.invalidate()
                ensureAuthLocked(client, id, force = true)
                connected = true
                error = null
                syncError = null
                notice = "Trusted the new server certificate and reconnected."
                lastServerProfileSync = 0
                persistLocked()
                publishLocked()
                startPollingLocked()
            } catch (failure: Exception) {
                connected = false
                error = displayError(failure)
                syncError = displayError(failure)
                publishLocked()
                throw failure
            }
        }
    }

    /**
     * Clears a pending certificate review without trusting it. Polling stays
     * fail-closed; the next explicit reconnect verifies the certificate again.
     */
    suspend fun cancelTlsPinRotation() = mutex.withLock {
        pinRotation = null
        pinRotationDismissed = true
        connected = false
        syncError = "Certificate review dismissed. Reconnect to review it again."
        publishLocked()
    }

    /**
     * Removes the active server after a verified identity change so it can be
     * added again with a fresh setup or invite code. The local identity and any
     * other saved servers are kept.
     */
    suspend fun removeServerAfterIdentityChange() = mutex.withLock {
        val pending = pinRotation
            ?: throw IllegalStateException("There is no server identity change to remove.")
        if (pending.identityMatches) {
            throw IllegalStateException("Trust the new certificate or cancel it first.")
        }
        if (!pending.serverId.equals(current.serverIdHex, ignoreCase = true)) {
            throw IllegalStateException("The active server changed. Review it again.")
        }
        detachCurrentServerLocked(leaving = false)
    }

    /**
     * Removes the active server from this device without deleting the identity
     * on the relay. The local account and other saved servers stay.
     */
    suspend fun removeActiveServerFromDevice() = mutex.withLock {
        detachCurrentServerLocked(leaving = false, localOnly = true)
    }

    /**
     * Leaves the active relay after deleting this identity there.
     *
     * The local identity, local verified contacts, and other saved servers stay.
     * If this was the last server, onboarding returns to the server step with
     * the same identity so it can join or claim another relay.
     */
    suspend fun leaveServer() = mutex.withLock {
        val client = api
            ?: throw IllegalStateException("Connect to the server to leave it.")
        val id = identity
            ?: throw IllegalStateException("Create your identity first.")
        try {
            deleteCurrentIdentityOnServerLocked(client, id)
        } catch (failure: Exception) {
            error = displayError(failure)
            publishLocked()
            throw failure
        }
        detachCurrentServerLocked(leaving = true)
    }

    private suspend fun detachCurrentServerLocked(
        leaving: Boolean,
        localOnly: Boolean = false,
    ) {
        val removed = current
        val removedId = current.serverIdHex
        val removedName = current.serverName.ifBlank { current.serverUrl }
        val removedUrl = current.serverUrl
        val removedToken = current.token
        val removedPins = current.tlsFingerprintHex
        val removedConversationIds = conversationIdsFor(removed)
        // Cancel/drop every resumable upload before the server snapshot is
        // discarded. abandonPendingUploadLocked persists each removal and only
        // deletes a local blob that no remaining message references.
        for (upload in removed.pendingAttachmentUploads.toList()) {
            try {
                abandonPendingUploadLocked(api, upload, PendingUploadCancelReason.Discarded)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Cleanup continues below; a relay failure must not keep the
                // server's local pending rows/files alive.
            }
        }
        stopPolling()
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        api = null
        identityVerifiedThisProcess = false
        verifiedServerIds.clear()
        activeChatPeer = null
        typingPeers.clear()
        failedEnvelopeAttempts.clear()
        mlsMessageFailures.clear()
        groupEventFailures.clear()
        lastGroupSync = 0
        lastServerProfileSync = 0
        lastAvatarRepair = 0
        backgroundSyncing = false
        val remaining = current.serverStates - removedId
        val remainingIdentity = current.identity
        val settings = current.settings
        current = if (remaining.isNotEmpty()) {
            val (nextId, nextState) = remaining.entries.first()
            PersistedState(
                identity = remainingIdentity,
                settings = settings,
                serverStates = remaining - nextId,
                activeServerId = nextId,
            ).copy(onboardingComplete = true).withServerState(nextState)
        } else {
            PersistedState(identity = remainingIdentity, settings = settings)
        }
        withContext(Dispatchers.IO) {
            // Everything under this server's namespace belongs to the snapshot
            // that is being removed. Other servers use their own directories,
            // so a same blob id elsewhere is never touched.
            localAttachments.wipeServer(removedId)
        }
        if (remaining.isEmpty()) {
            // Removing the last server leaves no reason to keep sender/server
            // names in the shade, seen/high-water metadata, or an app-wide
            // UnifiedPush registration with nothing left to sync.
            DeliveryNotifications.clearAll(appContext)
            runCatching { com.syna.app.UnifiedPushRegistration.unregister(appContext) }
            pushRegistrationMemo.invalidate()
        } else if (removedId.isNotBlank()) {
            DeliveryNotifications.clearServer(appContext, removedId, removedConversationIds)
        }
        pinRotation = null
        pinRotationDismissed = false
        connected = false
        busy = false
        busyLabel = null
        error = null
        syncError = null
        notice = when {
            localOnly ->
                "Removed $removedName from this device. The identity remains on the relay."
            leaving ->
                "Left $removedName. Your identity on that relay was deleted."
            else ->
                "Removed $removedName. Add the server again with a fresh setup or invite code."
        }
        reloadMlsHandleLocked()
        restoreSessionsLocked()
        if (current.onboardingComplete && current.serverUrl.isNotBlank()) {
            api = SynaApi(
                current.serverUrl,
                pinnedTlsFingerprint = normalizeTlsFingerprint(current.tlsFingerprintHex),
                allowUnknownCertificate = current.tlsFingerprintHex.isBlank(),
            )
        }
        persistLocked()
        publishLocked()
        startPollingLocked()
        // Best effort: drop this relay's wake endpoint before its token expires.
        if (removedUrl.isNotBlank() && removedToken.isNotBlank()) {
            scope.launch(Dispatchers.IO) {
                if (runCatching {
                        SynaApi(
                            removedUrl,
                            pinnedTlsFingerprint = removedPins.takeIf { it.isNotBlank() },
                            allowUnknownCertificate = removedPins.isBlank(),
                        ).unregisterPush(removedToken)
                    }.isSuccess
                ) {
                    pushRegistrationMemo.invalidateServer(
                        pushRegistrationServerSessionKey(removedUrl, removedId),
                    )
                }
            }
        }
    }

    suspend fun retryLoad() = mutex.withLock {
        withBusyLocked {
            sessions.values.forEach { runCatching { it.close() } }
            sessions.clear()
            runCatching { identity?.close() }
            identity = null
            identityVerifiedThisProcess = false
            verifiedServerIds.clear()
            fatal = null
            storeHealthy = true
            initializeLocked()
        }
    }

    suspend fun resetAccount() = mutex.withLock {
        val client = api
            ?: throw IllegalStateException("Connect to the server to delete your identity.")
        val id = identity
            ?: throw IllegalStateException("Create your identity first.")
        try {
            deleteCurrentIdentityOnServerLocked(client, id)
        } catch (failure: Exception) {
            // Owner/group preconditions and offline failures keep all local data.
            error = displayError(failure)
            publishLocked()
            throw failure
        }
        val otherRelays = current.serverStates.values.mapNotNull { server ->
            val url = server.serverUrl.takeIf { it.isNotBlank() }
            val token = server.token.takeIf { it.isNotBlank() }
            if (url != null && token != null) {
                SavedRelay(
                    url = url,
                    token = token,
                    pins = server.tlsFingerprintHex,
                    serverId = server.serverIdHex,
                )
            } else {
                null
            }
        }
        try {
            if (otherRelays.isNotEmpty()) {
                unregisterSavedRelaysBestEffort(otherRelays)
            }
            // The app-wide connector instance would otherwise keep delivering
            // wake hints after the local identity and every relay token are gone.
            runCatching { com.syna.app.UnifiedPushRegistration.unregister(appContext) }
            wipeLocalAccountLocked()
            if (otherRelays.isNotEmpty()) {
                notice = "Local data was erased. Push was unregistered from " +
                    "${otherRelays.size} other saved server" +
                    (if (otherRelays.size == 1) "." else "s.") +
                    " Their identities were not deleted."
                publishLocked()
            }
        } catch (failure: Exception) {
            error = "Your server identity was deleted, but local data could not be wiped. Retry."
            publishLocked()
            throw failure
        }
    }

    private data class SavedRelay(
        val url: String,
        val token: String,
        val pins: String,
        val serverId: String,
    )

    private suspend fun unregisterSavedRelaysBestEffort(relays: List<SavedRelay>) {
        withContext(Dispatchers.IO) {
            relays.forEach { relay ->
                runCatching {
                    SynaApi(
                        relay.url,
                        pinnedTlsFingerprint = relay.pins.takeIf { it.isNotBlank() },
                        allowUnknownCertificate = relay.pins.isBlank(),
                    ).unregisterPush(relay.token)
                }.onSuccess {
                    if (BuildConfig.DEBUG) {
                        Log.d(TAG, "Push unregistered from a saved relay (${relay.serverId.take(8)})")
                    }
                }.onFailure { failure ->
                    if (BuildConfig.DEBUG) {
                        Log.w(
                            TAG,
                            "Saved relay push unregister failed: ${failure.javaClass.simpleName}",
                        )
                    }
                }
            }
        }
        pushRegistrationMemo.invalidate()
    }

    /**
     * Deletes this identity from the active relay with a signed deletion
     * transcript. The local identity and all local data are left untouched;
     * callers decide whether to wipe or detach the server.
     */
    private suspend fun deleteCurrentIdentityOnServerLocked(
        client: SynaApi,
        id: LocalIdentity,
    ) {
        // The server removes the endpoint with the identity anyway; deleting
        // it first avoids leaving a capability URL if identity deletion is
        // refused by an owner/group precondition. Clear the memo on a
        // successful DELETE so a later failure path can re-register.
        if (runCatching { client.unregisterPush(current.token) }.isSuccess) {
            pushRegistrationMemo.invalidate()
        }
        val info = client.serverInfo()
        verifyServerInfoLocked(client, current.serverUrl, info)
        val timestamp = nowMs()
        val nonceBytes = info.nonce.hexToBytes()
        val signature = try {
            id.signDeletion(
                info.serverId,
                nonceBytes,
                timestamp.toULong(),
                "delete",
            )
        } finally {
            nonceBytes.wipe()
        }
        try {
            withBusyLocked {
                try {
                    client.deleteIdentity(
                        token = current.token,
                        synaIdHex = id.synaIdHex(),
                        nonceHex = info.nonce,
                        timestamp = timestamp,
                        signatureHex = signature.toHex(),
                    )
                } catch (failure: ApiException) {
                    // A lost 204 leaves the token revoked. The server accepts
                    // the same signed transcript without a bearer token when
                    // the tombstone already exists; a fresh nonce is still
                    // required, so fetch one and retry once.
                    if (failure.status != 401) throw failure
                    val retryInfo = client.serverInfo()
                    verifyServerInfoLocked(client, current.serverUrl, retryInfo)
                    val retryNonce = retryInfo.nonce.hexToBytes()
                    val retryTimestamp = nowMs()
                    val retrySignature = try {
                        id.signDeletion(
                            retryInfo.serverId,
                            retryNonce,
                            retryTimestamp.toULong(),
                            "delete",
                        )
                    } finally {
                        retryNonce.wipe()
                    }
                    try {
                        client.deleteIdentity(
                            token = "",
                            synaIdHex = id.synaIdHex(),
                            nonceHex = retryInfo.nonce,
                            timestamp = retryTimestamp,
                            signatureHex = retrySignature.toHex(),
                        )
                    } finally {
                        retrySignature.wipe()
                    }
                }
            }
        } finally {
            signature.wipe()
        }
    }

    /** Local-only destructive reset for a corrupt state; never contacts the server. */
    suspend fun resetLocalData() = mutex.withLock {
        try {
            wipeLocalAccountLocked()
        } catch (failure: Exception) {
            error = displayError(failure)
            publishLocked()
            throw failure
        }
    }

    private fun wipeLocalAccountLocked() {
        // Delete the durable state first. If this fails, keep the in-memory
        // identity so the user can retry the reset instead of being stranded.
        store.wipe()
        stopPolling()
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        failedEnvelopeAttempts.clear()
        mlsMessageFailures.clear()
        groupEventFailures.clear()
        runCatching { mls?.close() }
        mls = null
        runCatching { identity?.close() }
        identity = null
        api = null
        identityVerifiedThisProcess = false
        verifiedServerIds.clear()
        backgroundSyncing = false
        pushWakeJob?.cancel()
        pushWakeJob = null
        pushWakeActive = false
        pushRegistrationMemo.invalidate()
        runCatching {
            localAttachments.wipe()
            avatarsDirectory.listFiles()?.forEach { it.delete() }
            File(appContext.filesDir, "chat-wallpaper").delete()
        }
        // The delivery service may not be running, so wipe its dedupe cache,
        // seen keys, and any message/summary/reply-failure notifications here.
        runCatching { DeliveryNotifications.clearAll(appContext) }
        runCatching { com.syna.app.UnifiedPushRegistration.unregister(appContext) }
        PushRegistrationStatus.markUnavailable("account reset")
        current = PersistedState()
        storeHealthy = true
        connected = false
        pinRotation = null
        pinRotationDismissed = false
        error = null
        notice = null
        syncError = null
        fatal = null
        busy = false
        activeChatPeer = null
        typingPeers.clear()
        lastTypingSent.clear()
        lastServerProfileSync = 0
        publishLocked()
    }

    private suspend fun initializeLocked() {
        try {
            val loaded = store.load()
            if (loaded == null) {
                current = PersistedState()
                storeHealthy = true
                withContext(Dispatchers.IO) { sweepOrphanUploadStagingLocked() }
                publishLocked()
                return
            }
            current = loaded.restoreActiveServer().migrateDefaultUiScale()
            storeHealthy = true
            current.identity?.let { stored ->
                identity = restoreLocalIdentity(
                    stored.signingSeed.base64UrlBytes(),
                    stored.dhSecret.base64UrlBytes(),
                    stored.identityDoc.base64UrlBytes(),
                    stored.identityDocV2
                        .takeIf { it.isNotEmpty() }
                        ?.base64UrlBytes(),
                )
            }
            reloadMlsHandleLocked()
            restoreSessionsLocked()
            if (current.onboardingComplete && current.serverUrl.isNotBlank()) {
                api = SynaApi(
                    current.serverUrl,
                    pinnedTlsFingerprint = current.tlsFingerprintHex.takeIf { it.isNotBlank() },
                    allowUnknownCertificate = current.tlsFingerprintHex.isBlank(),
                )
            }
            // Publish the restored local snapshot before attachment
            // maintenance. The sweep can scan every saved server and cancel
            // stale upload reservations against a slow relay; the first frame
            // must not wait for that network or file I/O.
            purgeExpiredMessagesLocked()
            publishLocked()
            pruneStaleUploadsLocked(api)
            withContext(Dispatchers.IO) {
                // Any staging file without a persisted pending upload was left
                // by a crash before the record was saved, or by an old install.
                sweepOrphanUploadStagingLocked()
                migrateLegacyAttachmentsLocked()
                localAttachments.pruneOpenCache()
                // Plaintext cache copies whose message/upload vanished while the
                // process was killed must not outlive the one-hour sweep.
                localAttachments.pruneUnreferencedOpenCopies(referencedBlobIds(current))
            }
            if (current.onboardingComplete) startPollingLocked()
        } catch (failure: Exception) {
            fatal = displayError(failure)
            publishLocked()
        }
    }

    /**
     * Migrates pre-namespace encrypted and plaintext attachment copies for
     * every saved server and every resumable upload. The old code migrated only
     * the active server's messages, which left other servers' plaintext files
     * on disk forever when the user never switched back to them.
     */
    private fun migrateLegacyAttachmentsLocked() {
        val activeServerId = current.serverIdHex.ifBlank { current.activeServerId }
        fun migrateServer(serverId: String, server: PersistedServerState) {
            if (serverId.isBlank()) return
            val blobIds = buildSet {
                server.messages.forEach { message ->
                    message.attachment?.blobId?.takeIf { it.isNotBlank() }?.let(::add)
                }
                server.pendingAttachmentUploads.forEach { upload ->
                    upload.blobId.takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            blobIds.forEach { localAttachments.migrateLegacy(it, serverId) }
        }
        migrateServer(activeServerId, current.toServerState())
        current.serverStates.forEach { (serverId, server) ->
            migrateServer(serverId, server)
        }
    }

    private fun reloadMlsHandleLocked() {
        runCatching { mls?.close() }
        mls = if (current.mlsState.isBlank()) {
            MlsHandle()
        } else {
            val bytes = current.mlsState.base64UrlBytes()
            try {
                mlsImportState(bytes)
            } finally {
                bytes.wipe()
            }
        }
    }

    private fun captureMlsStateLocked(): String {
        val handle = mls ?: return current.mlsState
        val bytes = handle.exportState()
        return try {
            bytes.toBase64Url()
        } finally {
            bytes.wipe()
        }
    }

    private fun persistMlsStateLocked() {
        current = current.copy(mlsState = captureMlsStateLocked())
        persistLocked()
    }

    private suspend fun ensureMlsKeyPackagesLocked(
        client: SynaApi,
        id: LocalIdentity,
    ) {
        val handle = mls ?: return
        val now = nowMs()
        val firstUploadThisProcess = lastMlsKeyPackageUpload == 0L
        if (!firstUploadThisProcess &&
            handle.keyPackageCount().toInt() >= MLS_KEY_PACKAGE_TARGET &&
            now - lastMlsKeyPackageUpload < MLS_KEY_PACKAGE_UPLOAD_INTERVAL_MS
        ) {
            return
        }
        val packages = mutableListOf<ByteArray>()
        try {
            while (handle.keyPackageCount().toInt() + packages.size < MLS_KEY_PACKAGE_TARGET) {
                packages += handle.createKeyPackage(id)
            }
            if (packages.isEmpty() && firstUploadThisProcess) {
                // The provider may already contain packages whose serialized
                // bytes were lost by a failed upload. Publish a fresh batch.
                repeat(MLS_KEY_PACKAGE_TARGET) {
                    packages += handle.createKeyPackage(id)
                }
            }
            if (packages.isNotEmpty()) {
                persistMlsStateLocked()
                client.uploadMlsKeyPackages(current.token, packages)
            }
            lastMlsKeyPackageUpload = now
        } finally {
            packages.forEach { it.wipe() }
        }
    }

    private fun restoreSessionsLocked() {
        val dropped = mutableSetOf<String>()
        for (record in current.sessions) {
            val bytes = record.state.base64UrlBytes()
            try {
                val session = RatchetSession.fromStateBytes(bytes)
                sessions[record.peerIdHex]?.close()
                sessions[record.peerIdHex] = session
            } catch (_: Exception) {
                dropped += record.peerIdHex
            } finally {
                bytes.wipe()
            }
        }
        if (dropped.isNotEmpty()) {
            current = current.copy(sessions = current.sessions.filterNot { it.peerIdHex in dropped })
        }
    }

    private suspend fun sendMlsHandshakeLocked(
        client: SynaApi,
        groupIdHex: String,
        commit: ByteArray,
        welcome: ByteArray,
        epoch: Long,
        recipients: List<String>,
    ): Long {
        try {
            val commitCiphertext = commit.toBase64Url()
            val welcomeCiphertext = welcome.toBase64Url()
            val entries = buildList {
                add(
                    PendingMlsSend(
                        groupIdHex = groupIdHex,
                        kind = "commit",
                        messageId = secureRandomBytes(16).toHex(),
                        ciphertext = commitCiphertext,
                        epoch = epoch,
                        createdAt = nowMs(),
                    ),
                )
                recipients.forEach { recipient ->
                    add(
                        PendingMlsSend(
                            groupIdHex = groupIdHex,
                            kind = "welcome",
                            recipientIdHex = recipient,
                            messageId = secureRandomBytes(16).toHex(),
                            ciphertext = welcomeCiphertext,
                            epoch = epoch,
                            createdAt = nowMs(),
                        ),
                    )
                }
            }
            current = current.copy(
                pendingMlsSends = current.pendingMlsSends + entries,
                mlsState = captureMlsStateLocked(),
            )
            persistLocked()
            publishLocked()
            flushPendingMlsSendsLocked(client, groupIdHex)
            return current.groupFor(groupIdHex)?.mlsLastSeq ?: 0L
        } finally {
            commit.wipe()
            welcome.wipe()
        }
    }

    private suspend fun flushPendingMlsSendsLocked(
        client: SynaApi,
        groupIdHex: String? = null,
    ) {
        val pending = current.pendingMlsSends.filter {
            groupIdHex == null || it.groupIdHex == groupIdHex
        }
        if (pending.isEmpty()) return
        var changed = false
        for (entry in pending) {
            val bytes = entry.ciphertext.base64UrlBytes()
            try {
                val result = client.sendGroupMlsMessage(
                    groupIdHex = entry.groupIdHex,
                    ciphertext = bytes,
                    epoch = entry.epoch,
                    kind = entry.kind,
                    recipientId = entry.recipientIdHex,
                    messageId = entry.messageId,
                    token = current.token,
                )
                current = current.copy(
                    pendingMlsSends = current.pendingMlsSends - entry,
                    groups = current.groups.map {
                        if (it.groupIdHex == entry.groupIdHex) {
                            it.copy(mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                        } else {
                            it
                        }
                    },
                )
                changed = true
            } catch (failure: Exception) {
                error = displayError(failure)
                break
            } finally {
                bytes.wipe()
            }
        }
        if (changed) {
            persistLocked()
            publishLocked()
        }
    }

    private suspend fun sendMlsGroupBodyLocked(
        client: SynaApi,
        identity: LocalIdentity,
        group: StoredGroup,
        bodyBytes: ByteArray,
        kind: String,
        attachment: MessageAttachment?,
        text: String,
        ttlMsOverride: Long? = null,
        burnMsOverride: Long? = null,
        reply: ReplyTo? = null,
    ) {
        val handle = mls ?: throw IllegalStateException("MLS state is unavailable.")
        val sendServerId = current.serverIdHex
        var pendingMessageId: String? = null
        withBusyLocked {
            try {
                ensureAuthLocked(client, identity)
                if (current.pendingMlsSends.any { it.groupIdHex == group.groupIdHex }) {
                    throw IllegalStateException(
                        "A group key update is still sending. Try again in a moment.",
                    )
                }
                handle.selectGroup(group.groupIdHex.hexToBytes())
                val sentAt = nowMs()
                val ciphertext = try {
                    handle.createMessage(identity, bodyBytes)
                } finally {
                    bodyBytes.wipe()
                }
                val protocolId = secureRandomBytes(16).toHex()
                val pending = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    peerIdHex = group.groupIdHex,
                    outgoing = true,
                    text = text,
                    timestamp = sentAt,
                    status = MessageStatus.SENDING,
                    groupIdHex = group.groupIdHex,
                    senderIdHex = identity.synaIdHex(),
                    kind = kind,
                    attachment = attachment,
                    protocolId = protocolId,
                    expiresAt = expiryFromTtl(
                        ttlMsOverride ?: disappearingMsFor(group.groupIdHex),
                        sentAt,
                    ),
                    burnAfterReadMs = burnMsOverride ?: burnMsFor(group.groupIdHex),
                    replyToSenderIdHex = reply?.senderIdHex,
                    replyToPreview = reply?.preview,
                )
                pendingMessageId = pending.id
                val epoch = handle.epoch().toLong()
                // Persist the advanced MLS ratchet and the local message before
                // the ciphertext leaves the device.
                current = current.copy(
                    messages = appendMessageLocked(pending),
                    mlsState = captureMlsStateLocked(),
                    groups = current.groups.map {
                        if (it.groupIdHex == group.groupIdHex) {
                            it.copy(mlsEpoch = epoch)
                        } else {
                            it
                        }
                    },
                )
                persistLocked()
                publishLocked()
                val sendToken = current.token
                // The signed local bubble and MLS state are durable. Release the
                // mutex across the relay round-trip so one slow group send does
                // not freeze typing, drafts or other conversations.
                mutex.unlock()
                val result = try {
                    client.sendGroupMlsMessage(
                        groupIdHex = group.groupIdHex,
                        ciphertext = ciphertext,
                        epoch = epoch,
                        kind = "application",
                        messageId = protocolId,
                        token = sendToken,
                    )
                } finally {
                    withContext(NonCancellable) { mutex.lock() }
                }
                if (current.serverIdHex.equals(sendServerId, ignoreCase = true)) {
                    current = current.copy(
                        messages = current.messages.map {
                            if (it.id == pending.id) {
                                it.copy(status = MessageStatus.SENT, serverSeq = result.seq)
                            } else {
                                it
                            }
                        },
                        groups = current.groups.map {
                            if (it.groupIdHex == group.groupIdHex) {
                                it.copy(mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                            } else {
                                it
                            }
                        },
                    )
                    error = null
                    persistLocked()
                    publishLocked()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!current.serverIdHex.equals(sendServerId, ignoreCase = true)) throw failure
                val failedId = pendingMessageId
                current = current.copy(
                    messages = current.messages.map {
                        if (it.id == failedId) {
                            it.copy(status = MessageStatus.FAILED)
                        } else {
                            it
                        }
                    },
                )
                error = displayError(failure)
                persistLocked()
                publishLocked()
                throw failure
            }
        }
    }

    private suspend fun sendPreparedBodyLocked(
        peerIdHex: String,
        bodyBytes: ByteArray,
        kind: String,
        attachment: MessageAttachment?,
        text: String,
        @Suppress("UNUSED_PARAMETER") displayName: String?,
        ttlMsOverride: Long? = null,
        burnMsOverride: Long? = null,
        reply: ReplyTo? = null,
    ) {
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val contact = current.contactFor(peerIdHex)
            ?: throw IllegalStateException("Add this contact before sending a message.")
        requireContactTrusted(peerIdHex)
        ensureNotBlocked(peerIdHex)
        ensureAuthLocked(client, id)
        val sendServerId = current.serverIdHex
        var inFlightEnvelopeId: String? = null
        val messageId = UUID.randomUUID().toString()
        val sentAt = nowMs()
        val pending = ChatMessage(
            id = messageId,
            peerIdHex = peerIdHex,
            outgoing = true,
            text = text,
            timestamp = sentAt,
            status = MessageStatus.SENDING,
            kind = kind,
            attachment = attachment,
            expiresAt = expiryFromTtl(
                ttlMsOverride ?: disappearingMsFor(peerIdHex),
                sentAt,
            ),
            burnAfterReadMs = burnMsOverride ?: burnMsFor(peerIdHex),
            replyToSenderIdHex = reply?.senderIdHex,
            replyToPreview = reply?.preview,
        )
        current = current.copy(messages = appendMessageLocked(pending))
        publishLocked()
        try {
            val currentSession =
                sessions[peerIdHex] ?: establishSessionLocked(client, id, contact.synaIdHex)
            val (session, prepared) = try {
                prepareWithRekeyLocked(client, id, peerIdHex, currentSession, bodyBytes)
            } finally {
                bodyBytes.wipe()
            }
            val envelope = prepared.envelope
            val advancedState = prepared.nextState
            val envelopeId = secureRandomBytes(16).toHex()
            inFlightEnvelopeId = envelopeId
            val protocolId = prepared.messageIdHex
            val pendingSend = PendingSend(
                messageId = messageId,
                chatIdHex = peerIdHex,
                recipientIdHex = peerIdHex,
                envelopeId = envelopeId,
                envelope = envelope.toBase64Url(),
                createdAt = nowMs(),
            )
            current = current.copy(
                messages = current.messages.map {
                    if (it.id == messageId) it.copy(protocolId = protocolId) else it
                },
                sessions = upsertSessionStateLocked(peerIdHex, session, advancedState),
                pendingSends = current.pendingSends + pendingSend,
            )
            inFlightEnvelopeIds += envelopeId
            // Persist the advanced ratchet state and ciphertext before the
            // network call. A retry after a crash must resend this envelope,
            // never encrypt the body again with the same chain step.
            persistLocked()
            advancedState.wipe()
            publishLocked()
            val sendToken = current.token
            // The pending bubble and its exact ciphertext are already durable.
            // Do not hold the repository mutex across a slow relay response:
            // typing, draft saves, read receipts and other local actions must
            // keep working while this envelope is in flight.
            mutex.unlock()
            try {
                client.sendEnvelope(envelopeId, peerIdHex, envelope, sendToken)
            } finally {
                withContext(NonCancellable) { mutex.lock() }
            }
            inFlightEnvelopeIds -= envelopeId
            if (!current.serverIdHex.equals(sendServerId, ignoreCase = true)) return
            current = current.copy(
                messages = current.messages.map {
                    if (it.id == messageId) it.copy(status = MessageStatus.SENT) else it
                },
                pendingSends = current.pendingSends.filterNot { it.envelopeId == envelopeId },
            )
            connected = true
            syncError = null
            error = null
            persistLocked()
            publishLocked()
        } catch (cancelled: CancellationException) {
            inFlightEnvelopeId?.let { inFlightEnvelopeIds -= it }
            throw cancelled
        } catch (unavailable: RekeyUnavailableException) {
            inFlightEnvelopeId?.let { inFlightEnvelopeIds -= it }
            if (!current.serverIdHex.equals(sendServerId, ignoreCase = true)) throw unavailable
            // The peer cannot rekey: the session stays decrypt-only. Keep the
            // bubble visible with a clear warning instead of silently retrying
            // an init the peer cannot accept.
            current = current.copy(
                messages = current.messages.map { message ->
                    if (message.id == messageId) {
                        message.copy(status = MessageStatus.FAILED)
                    } else {
                        message
                    }
                },
            )
            error = null
            notice = unavailable.message ?: SESSION_READ_ONLY_WARNING
            persistLocked()
            publishLocked()
            throw unavailable
        } catch (failure: Exception) {
            inFlightEnvelopeId?.let { inFlightEnvelopeIds -= it }
            if (!current.serverIdHex.equals(sendServerId, ignoreCase = true)) throw failure
            val queued = current.pendingSends.any { it.messageId == messageId } &&
                isQueueableSendFailure(failure)
            current = current.copy(
                messages = current.messages.map { message ->
                    if (message.id == messageId) {
                        message.copy(status = messageStatusAfterSendFailure(queued))
                    } else {
                        message
                    }
                },
            )
            persistLocked()
            if (queued) {
                error = null
                notice = "Message queued. It will send when the connection returns."
            } else {
                error = displayError(failure)
            }
            publishLocked()
            if (!queued) throw failure
        }
    }

    private suspend fun sendDirectReactionLocked(
        chatIdHex: String,
        targetRef: String,
        emoji: String,
        selfId: LocalIdentity,
    ) {
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        if (current.pendingReactions.size >= MAX_PENDING_REACTIONS) {
            throw IllegalStateException(
                "Too many reactions are waiting to send. Try again in a moment.",
            )
        }
        ensureAuthLocked(client, selfId)
        val currentSession = sessions[chatIdHex]
            ?: establishSessionLocked(client, selfId, chatIdHex)
        val body = encodeReactionMessage(targetRef, emoji)
        val (session, prepared) = try {
            prepareWithRekeyLocked(client, selfId, chatIdHex, currentSession, body)
        } finally {
            body.wipe()
        }
        val envelope = prepared.envelope
        val advancedState = prepared.nextState
        val pending = PendingReaction(
            id = UUID.randomUUID().toString(),
            chatIdHex = chatIdHex,
            targetRef = targetRef,
            emoji = emoji,
            kind = "direct",
            envelopeId = secureRandomBytes(16).toHex(),
            envelope = envelope.toBase64Url(),
            createdAt = nowMs(),
        )
        current = current.copy(
            sessions = upsertSessionStateLocked(chatIdHex, session, advancedState),
            pendingReactions = current.pendingReactions + pending,
        )
        // Persist the advanced ratchet and ciphertext before the network call.
        persistLocked()
        advancedState.wipe()
        publishLocked()
        try {
            client.sendEnvelope(pending.envelopeId, chatIdHex, envelope, current.token)
            current = current.copy(
                pendingReactions = current.pendingReactions.filterNot { it.id == pending.id },
            )
            connected = true
            syncError = null
            error = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unavailable: RekeyUnavailableException) {
            // The session is decrypt-only; a reaction can never be encrypted
            // until the peer updates, so do not queue it forever.
            current = current.copy(
                pendingReactions = current.pendingReactions.filterNot { it.id == pending.id },
            )
            error = null
            notice = unavailable.message ?: SESSION_READ_ONLY_WARNING
            if (BuildConfig.DEBUG) Log.w(TAG, "Direct reaction dropped: peer cannot rekey", unavailable)
        } catch (failure: ApiException) {
            if (isPermanentControlFailure(failure)) {
                current = current.copy(
                    pendingReactions = current.pendingReactions.filterNot { it.id == pending.id },
                )
                persistLocked()
                publishLocked()
                throw failure
            }
            // Keep the exact envelope queued. Polling retries it after reconnect.
            notice = "Reaction queued. It will send when the connection returns."
            if (BuildConfig.DEBUG) Log.w(TAG, "Direct reaction queued", failure)
        } catch (failure: Exception) {
            // Keep the exact envelope queued. Polling retries it after reconnect.
            notice = "Reaction queued. It will send when the connection returns."
            if (BuildConfig.DEBUG) Log.w(TAG, "Direct reaction queued", failure)
        } finally {
            envelope.wipe()
        }
        persistLocked()
        publishLocked()
    }

    private suspend fun sendGroupReactionLocked(
        group: StoredGroup,
        targetRef: String,
        emoji: String,
    ) {
        requireGroupConsistencyLocked(group.groupIdHex)
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val handle = mls ?: throw IllegalStateException("MLS state is unavailable.")
        if (!group.mlsEnabled) {
            throw IllegalStateException(
                "This group is still setting up encryption. Try again in a moment.",
            )
        }
        if (current.pendingReactions.size >= MAX_PENDING_REACTIONS) {
            throw IllegalStateException(
                "Too many reactions are waiting to send. Try again in a moment.",
            )
        }
        ensureAuthLocked(client, id)
        if (current.pendingMlsSends.any { it.groupIdHex == group.groupIdHex }) {
            throw IllegalStateException(
                "A group key update is still sending. Try again in a moment.",
            )
        }
        handle.selectGroup(group.groupIdHex.hexToBytes())
        val body = encodeReactionMessage(targetRef, emoji)
        val ciphertext = try {
            handle.createMessage(id, body)
        } finally {
            body.wipe()
        }
        val epoch = handle.epoch().toLong()
        val pending = PendingReaction(
            id = UUID.randomUUID().toString(),
            chatIdHex = group.groupIdHex,
            targetRef = targetRef,
            emoji = emoji,
            kind = "mls",
            ciphertext = ciphertext.toBase64Url(),
            epoch = epoch,
            messageId = secureRandomBytes(16).toHex(),
            createdAt = nowMs(),
        )
        current = current.copy(
            pendingReactions = current.pendingReactions + pending,
            mlsState = captureMlsStateLocked(),
            groups = current.groups.map {
                if (it.groupIdHex == group.groupIdHex) {
                    it.copy(mlsEpoch = epoch)
                } else {
                    it
                }
            },
        )
        // The MLS ratchet advance and ciphertext are durable before the send.
        persistLocked()
        publishLocked()
        try {
            val result = client.sendGroupMlsMessage(
                groupIdHex = group.groupIdHex,
                ciphertext = ciphertext,
                epoch = epoch,
                kind = "application",
                messageId = pending.messageId,
                token = current.token,
            )
            current = current.copy(
                pendingReactions = current.pendingReactions.filterNot { it.id == pending.id },
                groups = current.groups.map {
                    if (it.groupIdHex == group.groupIdHex) {
                        it.copy(mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                    } else {
                        it
                    }
                },
            )
            error = null
            persistLocked()
            publishLocked()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ApiException) {
            if (isPermanentControlFailure(failure)) {
                current = current.copy(
                    pendingReactions = current.pendingReactions.filterNot { it.id == pending.id },
                )
                persistLocked()
                publishLocked()
                throw failure
            }
            notice = "Reaction queued. It will send when the connection returns."
            if (BuildConfig.DEBUG) Log.w(TAG, "Group reaction queued", failure)
            persistLocked()
            publishLocked()
        } catch (failure: Exception) {
            notice = "Reaction queued. It will send when the connection returns."
            if (BuildConfig.DEBUG) Log.w(TAG, "Group reaction queued", failure)
            persistLocked()
            publishLocked()
        } finally {
            ciphertext.wipe()
        }
    }

    private suspend fun sendDirectEditLocked(
        chatIdHex: String,
        targetRef: String,
        text: String,
        selfId: LocalIdentity,
    ) {
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        if (current.pendingEdits.size >= MAX_PENDING_EDITS) {
            throw IllegalStateException(
                "Too many edits are waiting to send. Try again in a moment.",
            )
        }
        ensureAuthLocked(client, selfId)
        val currentSession = sessions[chatIdHex]
            ?: establishSessionLocked(client, selfId, chatIdHex)
        val body = encodeEditMessage(targetRef, text)
        val (session, prepared) = try {
            prepareWithRekeyLocked(client, selfId, chatIdHex, currentSession, body)
        } finally {
            body.wipe()
        }
        val envelope = prepared.envelope
        val advancedState = prepared.nextState
        val pending = PendingEdit(
            id = UUID.randomUUID().toString(),
            chatIdHex = chatIdHex,
            targetRef = targetRef,
            text = text,
            kind = "direct",
            envelopeId = secureRandomBytes(16).toHex(),
            envelope = envelope.toBase64Url(),
            createdAt = nowMs(),
        )
        current = current.copy(
            sessions = upsertSessionStateLocked(chatIdHex, session, advancedState),
            pendingEdits = current.pendingEdits + pending,
        )
        // Persist the advanced ratchet and ciphertext before the network call.
        persistLocked()
        advancedState.wipe()
        publishLocked()
        try {
            client.sendEnvelope(pending.envelopeId, chatIdHex, envelope, current.token)
            current = current.copy(
                pendingEdits = current.pendingEdits.filterNot { it.id == pending.id },
            )
            connected = true
            syncError = null
            error = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unavailable: RekeyUnavailableException) {
            // The session is decrypt-only; an edit can never be encrypted
            // until the peer updates, so do not queue it forever.
            current = current.copy(
                pendingEdits = current.pendingEdits.filterNot { it.id == pending.id },
            )
            error = null
            notice = unavailable.message ?: SESSION_READ_ONLY_WARNING
            if (BuildConfig.DEBUG) Log.w(TAG, "Direct edit dropped: peer cannot rekey", unavailable)
        } catch (failure: ApiException) {
            if (isPermanentControlFailure(failure)) {
                current = current.copy(
                    pendingEdits = current.pendingEdits.filterNot { it.id == pending.id },
                )
                persistLocked()
                publishLocked()
                throw failure
            }
            // Keep the exact envelope queued. Polling retries it after reconnect.
            notice = "Edit queued. It will send when the connection returns."
            if (BuildConfig.DEBUG) Log.w(TAG, "Direct edit queued", failure)
        } catch (failure: Exception) {
            // Keep the exact envelope queued. Polling retries it after reconnect.
            notice = "Edit queued. It will send when the connection returns."
            if (BuildConfig.DEBUG) Log.w(TAG, "Direct edit queued", failure)
        } finally {
            envelope.wipe()
        }
        persistLocked()
        publishLocked()
    }

    private suspend fun sendGroupEditLocked(
        group: StoredGroup,
        targetRef: String,
        text: String,
    ) {
        requireGroupConsistencyLocked(group.groupIdHex)
        val client = api ?: throw IllegalStateException("Connect to a server first.")
        val id = identity ?: throw IllegalStateException("Create your identity first.")
        val handle = mls ?: throw IllegalStateException("MLS state is unavailable.")
        if (!group.mlsEnabled) {
            throw IllegalStateException(
                "This group is still setting up encryption. Try again in a moment.",
            )
        }
        if (current.pendingEdits.size >= MAX_PENDING_EDITS) {
            throw IllegalStateException(
                "Too many edits are waiting to send. Try again in a moment.",
            )
        }
        ensureAuthLocked(client, id)
        if (current.pendingMlsSends.any { it.groupIdHex == group.groupIdHex }) {
            throw IllegalStateException(
                "A group key update is still sending. Try again in a moment.",
            )
        }
        handle.selectGroup(group.groupIdHex.hexToBytes())
        val body = encodeEditMessage(targetRef, text)
        val ciphertext = try {
            handle.createMessage(id, body)
        } finally {
            body.wipe()
        }
        val epoch = handle.epoch().toLong()
        val pending = PendingEdit(
            id = UUID.randomUUID().toString(),
            chatIdHex = group.groupIdHex,
            targetRef = targetRef,
            text = text,
            kind = "mls",
            ciphertext = ciphertext.toBase64Url(),
            epoch = epoch,
            messageId = secureRandomBytes(16).toHex(),
            createdAt = nowMs(),
        )
        current = current.copy(
            pendingEdits = current.pendingEdits + pending,
            mlsState = captureMlsStateLocked(),
            groups = current.groups.map {
                if (it.groupIdHex == group.groupIdHex) {
                    it.copy(mlsEpoch = epoch)
                } else {
                    it
                }
            },
        )
        // The MLS ratchet advance and ciphertext are durable before the send.
        persistLocked()
        publishLocked()
        try {
            val result = client.sendGroupMlsMessage(
                groupIdHex = group.groupIdHex,
                ciphertext = ciphertext,
                epoch = epoch,
                kind = "application",
                messageId = pending.messageId,
                token = current.token,
            )
            current = current.copy(
                pendingEdits = current.pendingEdits.filterNot { it.id == pending.id },
                groups = current.groups.map {
                    if (it.groupIdHex == group.groupIdHex) {
                        it.copy(mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                    } else {
                        it
                    }
                },
            )
            error = null
            persistLocked()
            publishLocked()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ApiException) {
            if (isPermanentControlFailure(failure)) {
                current = current.copy(
                    pendingEdits = current.pendingEdits.filterNot { it.id == pending.id },
                )
                persistLocked()
                publishLocked()
                throw failure
            }
            notice = "Edit queued. It will send when the connection returns."
            if (BuildConfig.DEBUG) Log.w(TAG, "Group edit queued", failure)
            persistLocked()
            publishLocked()
        } catch (failure: Exception) {
            notice = "Edit queued. It will send when the connection returns."
            if (BuildConfig.DEBUG) Log.w(TAG, "Group edit queued", failure)
            persistLocked()
            publishLocked()
        } finally {
            ciphertext.wipe()
        }
    }

    private fun isPermanentControlFailure(failure: ApiException): Boolean =
        failure.status in 400..499 &&
            failure.status !in setOf(408, 409, 425, 429)

    private fun updateAttachmentStateLocked(
        messageId: String,
        state: String,
        progress: Int = -1,
    ) {
        current = current.copy(
            messages = current.messages.map {
                if (it.id == messageId) {
                    it.copy(
                        attachment = it.attachment?.copy(
                            downloadState = state,
                            progress = progress,
                        ),
                    )
                } else {
                    it
                }
            },
        )
        persistLocked()
        publishLocked()
    }

    /** Updates in-flight progress without rewriting the encrypted state file. */
    private fun updateAttachmentProgressLocked(messageId: String, progress: Int) {
        val message = current.messages.firstOrNull { it.id == messageId } ?: return
        if (message.attachment?.progress == progress) return
        current = current.copy(
            messages = current.messages.map {
                if (it.id == messageId) {
                    it.copy(attachment = it.attachment?.copy(progress = progress))
                } else {
                    it
                }
            },
        )
        publishLocked()
    }

    /**
     * Resolves display metadata and a size before any encryption starts.
     *
     * `OpenableColumns.SIZE` is usually present. When a provider does not know
     * the size, the stream is read once to count bytes (no plaintext is written
     * to disk), then reopened for encryption so every chunk's AAD still carries
     * the exact plaintext size.
     */
    private fun prepareAttachmentSource(uri: Uri): AttachmentSource {
        val resolver = appContext.contentResolver
        var displayName: String? = null
        var declaredSize: Long? = null
        resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) displayName = cursor.getString(nameIndex)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    declaredSize = cursor.getLong(sizeIndex)
                }
            }
        }
        val mime = resolver.getType(uri)?.takeIf { it.isNotBlank() }
            ?: "application/octet-stream"
        val fileName = displayName?.trim()?.take(120)?.takeIf { it.isNotEmpty() }
        val sourceKey = uri.toString()

        val size = declaredSize?.takeIf { it > 0 } ?: countAttachmentBytes(uri)
        if (size > MAX_ATTACHMENT_BYTES) {
            throw IllegalArgumentException(attachmentTooLargeMessage())
        }
        if (size <= 0) {
            throw IllegalArgumentException("That file is empty.")
        }
        return UriAttachmentSource(
            resolver = resolver,
            uri = uri,
            sourceKey = sourceKey,
            size = size,
            mime = mime,
            fileName = fileName,
        )
    }

    private fun countAttachmentBytes(uri: Uri): Long {
        val input = appContext.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("That file could not be opened.")
        var total = 0L
        input.use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_ATTACHMENT_BYTES) {
                    throw IllegalArgumentException(attachmentTooLargeMessage())
                }
            }
            buffer.fill(0)
        }
        return total
    }

    private fun attachmentTooLargeMessage(): String =
        "Attachments are limited to ${MAX_ATTACHMENT_BYTES / (1024 * 1024)} MiB."

    private fun ensureNotBlocked(peerIdHex: String) {
        if (peerIdHex in current.blockedPeerIds) {
            throw IllegalStateException("Unblock this contact before sending messages.")
        }
    }

    /**
     * Rejects a mutation whose caller rendered it for another server. This is
     * always called while holding [mutex], so a server switch cannot happen
     * between the check and the write.
     */
    private fun requireServerScopeLocked(expectedServerId: String?, message: String) {
        serverScopeRejection(expectedServerId, current.serverIdHex, message)?.let {
            throw IllegalStateException(it)
        }
    }

    private suspend fun sendMessageLocked(
        peerIdHex: String,
        text: String,
        ttlMsOverride: Long? = null,
        burnMsOverride: Long? = null,
        reply: ReplyTo? = null,
    ) {
        val body = text.trim()
        require(body.isNotEmpty()) { "Write a message first." }
        require(body.length <= MAX_MESSAGE_CHARS) { "Messages are limited to $MAX_MESSAGE_CHARS characters." }
        require(body.toByteArray(Charsets.UTF_8).size <= MAX_MESSAGE_BYTES) {
            "That message is too long."
        }
        val ttlMs = ttlMsOverride ?: disappearingMsFor(peerIdHex)
        val burnMs = burnMsOverride ?: burnMsFor(peerIdHex)
        val normalizedReply = normalizeReply(reply)
        val plaintext = encodeTextMessage(
            body,
            ttlMs.takeIf { it > 0 }?.toULong(),
            burnMs.takeIf { it > 0 }?.toULong(),
            normalizedReply?.senderIdHex,
            normalizedReply?.preview,
        )
        try {
            withBusyLocked {
                sendPreparedBodyLocked(
                    peerIdHex = peerIdHex,
                    bodyBytes = plaintext,
                    kind = "text",
                    attachment = null,
                    text = body,
                    displayName = null,
                    ttlMsOverride = ttlMs,
                    burnMsOverride = burnMs,
                    reply = normalizedReply,
                )
            }
        } finally {
            plaintext.wipe()
        }
    }

    private data class AvatarRefs(
        val id: String,
        val hash: String,
        val path: String,
    )

    private suspend fun resolveAvatarLocked(
        client: SynaApi,
        ownerIdHex: String,
        avatarId: ByteArray?,
        avatarHash: ByteArray?,
        existing: Contact?,
    ): AvatarRefs {
        if (avatarId == null || avatarHash == null) {
            return AvatarRefs("", "", "")
        }
        if (avatarId.size != 16 || avatarHash.size != 32) {
            return AvatarRefs("", "", "")
        }
        val id = avatarId.toHex()
        val hash = avatarHash.toHex()
        if (existing?.avatarId == id && existing.avatarHash == hash && existing.hasCurrentAvatar()) {
            return AvatarRefs(id, hash, existing.avatarPath)
        }
        return try {
            val path = fetchAvatarBytesLocked(client, ownerIdHex, id, hash)
            AvatarRefs(id, hash, path)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (BuildConfig.DEBUG) Log.w(TAG, "Avatar fetch failed for $ownerIdHex", failure)
            val keepPath = if (existing?.avatarHash == hash) existing.avatarPath else ""
            AvatarRefs(id, hash, keepPath)
        }
    }

    private suspend fun resolveGroupAvatarLocked(
        client: SynaApi,
        info: GroupInfo,
        existing: StoredGroup?,
    ): String {
        val id = info.avatarIdHex.orEmpty()
        val hash = info.avatarHashHex.orEmpty()
        if (id.isBlank() || hash.isBlank()) return ""
        if (id.length != 32 || hash.length != 64) return ""
        if (existing != null && existing.avatarId == id && existing.avatarHash == hash &&
            existing.hasCurrentAvatar()
        ) {
            return existing.avatarPath
        }
        return try {
            fetchGroupAvatarBytesLocked(client, info.groupIdHex, id, hash)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (BuildConfig.DEBUG) Log.w(TAG, "Group avatar fetch failed for ${info.groupIdHex}", failure)
            if (existing?.avatarHash == hash) existing.avatarPath else ""
        }
    }

    private suspend fun fetchGroupAvatarBytesLocked(
        client: SynaApi,
        groupIdHex: String,
        avatarIdHex: String,
        avatarHashHex: String,
        token: String = current.token,
    ): String {
        val cached = avatarFile(avatarHashHex)
        if (cached.isFile) {
            val cachedBytes = withContext(Dispatchers.IO) { cached.readBytes() }
            try {
                if (sha256Hex(cachedBytes) == avatarHashHex.lowercase()) {
                    return cached.absolutePath
                }
            } finally {
                cachedBytes.wipe()
            }
        }
        val bytes = client.fetchGroupAvatar(groupIdHex, avatarIdHex, token)
        try {
            require(sha256Hex(bytes) == avatarHashHex.lowercase()) {
                "The group avatar does not match the signed hash."
            }
            return cacheAvatarBytes(avatarHashHex, bytes)
        } finally {
            bytes.wipe()
        }
    }

    private suspend fun fetchAvatarBytesLocked(
        client: SynaApi,
        ownerIdHex: String,
        avatarIdHex: String,
        avatarHashHex: String,
        token: String = current.token,
    ): String {
        val cached = avatarFile(avatarHashHex)
        if (cached.isFile) {
            val cachedBytes = withContext(Dispatchers.IO) { cached.readBytes() }
            try {
                if (sha256Hex(cachedBytes) == avatarHashHex.lowercase()) {
                    return cached.absolutePath
                }
            } finally {
                cachedBytes.wipe()
            }
        }
        val bytes = client.fetchAvatar(ownerIdHex, avatarIdHex, token)
        try {
            require(sha256Hex(bytes) == avatarHashHex.lowercase()) {
                "The avatar does not match the signed hash."
            }
            return cacheAvatarBytes(avatarHashHex, bytes)
        } finally {
            bytes.wipe()
        }
    }

    private fun Contact.hasCurrentAvatar(): Boolean =
        avatarPath.isNotBlank() &&
            File(avatarPath).let { it.isFile && it.name == avatarHash }

    private fun StoredGroup.hasCurrentAvatar(): Boolean =
        avatarPath.isNotBlank() &&
            File(avatarPath).let { it.isFile && it.name == avatarHash }

    /**
     * Repairs one missing avatar without holding [mutex] while the relay
     * responds.
     *
     * Avatar repair can otherwise hold the state mutex across one 35-second
     * request per missing contact and group, which blocks sends and read
     * receipts on a slow relay. The returned path is applied only after the
     * caller re-checks that the active scope and the avatar reference are
     * unchanged; an avatar update or server switch during the fetch discards
     * the old file path.
     */
    private suspend fun fetchRepairAvatarOffStateLock(
        client: SynaApi,
        ownerIdHex: String,
        avatarIdHex: String,
        avatarHashHex: String,
        group: Boolean,
    ): String? {
        val identityId = identity?.synaIdHex().orEmpty()
        val serverId = current.serverIdHex
        val token = current.token
        val mayReleaseStateLock = pollFetchScopeIsCurrent(
            expectedServerId = serverId,
            expectedIdentityId = identityId,
            expectedApi = client,
            currentServerId = current.serverIdHex,
            currentIdentityId = identityId,
            currentApi = api,
            activeServerId = current.activeServerId,
            backgroundSyncing = backgroundSyncing,
        )
        if (!mayReleaseStateLock) {
            return if (group) {
                fetchGroupAvatarBytesLocked(
                    client,
                    ownerIdHex,
                    avatarIdHex,
                    avatarHashHex,
                    token,
                )
            } else {
                fetchAvatarBytesLocked(
                    client,
                    ownerIdHex,
                    avatarIdHex,
                    avatarHashHex,
                    token,
                )
            }
        }
        mutex.unlock()
        val path = try {
            if (group) {
                fetchGroupAvatarBytesLocked(
                    client,
                    ownerIdHex,
                    avatarIdHex,
                    avatarHashHex,
                    token,
                )
            } else {
                fetchAvatarBytesLocked(
                    client,
                    ownerIdHex,
                    avatarIdHex,
                    avatarHashHex,
                    token,
                )
            }
        } finally {
            withContext(NonCancellable) {
                mutex.lock()
                // A local wipe can run while this fetch has the mutex
                // released. If the downloaded hash is no longer referenced by
                // any saved server, remove the file so a reset cannot leave an
                // orphaned avatar behind.
                if (!isAvatarHashReferencedLocked(avatarHashHex)) {
                    runCatching { avatarFile(avatarHashHex).delete() }
                }
            }
        }
        return path.takeIf {
            pollFetchScopeIsCurrent(
                expectedServerId = serverId,
                expectedIdentityId = identityId,
                expectedApi = client,
                currentServerId = current.serverIdHex,
                currentIdentityId = identity?.synaIdHex().orEmpty(),
                currentApi = api,
                activeServerId = current.activeServerId,
                backgroundSyncing = backgroundSyncing,
            )
        }
    }

    /** True when any saved server still references this content-addressed avatar. */
    private fun isAvatarHashReferencedLocked(avatarHashHex: String): Boolean =
        avatarHashIsReferenced(current, avatarHashHex)

    private suspend fun repairMissingAvatarsLocked(client: SynaApi) {
        var changed = false
        for (contact in current.contacts.toList()) {
            if (contact.avatarId.isBlank() || contact.avatarHash.isBlank()) continue
            if (contact.hasCurrentAvatar()) continue
            val path = try {
                fetchRepairAvatarOffStateLock(
                    client,
                    contact.synaIdHex,
                    contact.avatarId,
                    contact.avatarHash,
                    group = false,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "Avatar repair failed", failure)
                }
                continue
            } ?: continue
            if (current.contacts.none {
                    it.synaIdHex == contact.synaIdHex &&
                        it.avatarId == contact.avatarId &&
                        it.avatarHash == contact.avatarHash
                }
            ) {
                continue
            }
            current = current.copy(
                contacts = current.contacts.map {
                    if (it.synaIdHex == contact.synaIdHex) it.copy(avatarPath = path) else it
                },
            )
            changed = true
        }
        for (group in current.groups.toList()) {
            if (group.avatarId.isBlank() || group.avatarHash.isBlank()) continue
            if (group.hasCurrentAvatar()) continue
            val path = try {
                fetchRepairAvatarOffStateLock(
                    client,
                    group.groupIdHex,
                    group.avatarId,
                    group.avatarHash,
                    group = true,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "Group avatar repair failed", failure)
                }
                continue
            } ?: continue
            if (current.groups.none {
                    it.groupIdHex == group.groupIdHex &&
                        it.avatarId == group.avatarId &&
                        it.avatarHash == group.avatarHash
                }
            ) {
                continue
            }
            current = current.copy(
                groups = current.groups.map {
                    if (it.groupIdHex == group.groupIdHex) it.copy(avatarPath = path) else it
                },
            )
            changed = true
        }
        if (changed) {
            persistLocked()
            publishLocked()
        }
        val referenced = buildSet {
            current.identity?.avatarHash?.takeIf { it.isNotBlank() }?.let(::add)
            current.contacts.forEach { contact ->
                if (contact.avatarHash.isNotBlank()) add(contact.avatarHash)
            }
            current.groups.forEach { group ->
                if (group.avatarHash.isNotBlank()) add(group.avatarHash)
            }
            current.serverAvatarHash.takeIf { it.isNotBlank() }?.let(::add)
        }
        avatarsDirectory.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".tmp") || file.name !in referenced)) {
                file.delete()
            }
        }
    }

    private fun cacheAvatarBytes(avatarHashHex: String, bytes: ByteArray): String {
        val hash = avatarHashHex.lowercase()
        require(hash.length == 64 && hash.all { it.isDigit() || it in 'a'..'f' }) {
            "Invalid avatar hash."
        }
        val file = avatarFile(hash)
        if (file.isFile && file.length() == bytes.size.toLong()) {
            val existing = file.readBytes()
            try {
                if (sha256Hex(existing) == hash) return file.absolutePath
            } finally {
                existing.wipe()
            }
        }
        val temporary = File(avatarsDirectory, "$hash.tmp")
        temporary.writeBytes(bytes)
        if (!temporary.renameTo(file)) {
            temporary.delete()
            val existing = file.takeIf { it.isFile }
            if (existing != null) {
                val existingBytes = existing.readBytes()
                try {
                    if (sha256Hex(existingBytes) == hash) return existing.absolutePath
                } finally {
                    existingBytes.wipe()
                }
            }
            throw IllegalStateException("The avatar could not be cached.")
        }
        return file.absolutePath
    }

    private fun avatarFile(hashHex: String): File =
        File(avatarsDirectory, hashHex.lowercase())

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun prepareAvatarImage(uri: Uri): ByteArray {
        val source = ImageDecoder.createSource(appContext.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val largest = maxOf(info.size.width, info.size.height)
            if (largest > 1024) {
                val scale = 1024.0 / largest
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
        }
        require(bitmap.width > 0 && bitmap.height > 0) { "That image is empty." }
        val target = 512
        val canvasBitmap = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = true
        }

        // Fill the square with a dimmed, edge-to-edge copy so portrait and
        // landscape photos keep their complete frame instead of being cropped.
        val coverScale = max(target.toFloat() / bitmap.width, target.toFloat() / bitmap.height)
        val coverWidth = (bitmap.width * coverScale).roundToInt()
        val coverHeight = (bitmap.height * coverScale).roundToInt()
        val coverLeft = (target - coverWidth) / 2
        val coverTop = (target - coverHeight) / 2
        canvas.drawBitmap(
            bitmap,
            null,
            Rect(coverLeft, coverTop, coverLeft + coverWidth, coverTop + coverHeight),
            paint,
        )
        canvas.drawColor(Color.argb(120, 0, 0, 0))

        val fitScale = min(target.toFloat() / bitmap.width, target.toFloat() / bitmap.height)
        val fitWidth = (bitmap.width * fitScale).roundToInt().coerceAtLeast(1)
        val fitHeight = (bitmap.height * fitScale).roundToInt().coerceAtLeast(1)
        val fitLeft = (target - fitWidth) / 2
        val fitTop = (target - fitHeight) / 2
        canvas.drawBitmap(
            bitmap,
            null,
            Rect(fitLeft, fitTop, fitLeft + fitWidth, fitTop + fitHeight),
            paint,
        )

        val output = ByteArrayOutputStream()
        require(canvasBitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)) {
            "That image could not be encoded."
        }
        val bytes = output.toByteArray()
        require(bytes.size <= MAX_AVATAR_BYTES) { "Avatar images must be smaller than 2 MiB." }
        return bytes
    }

    private suspend fun sendProfileUpdatesLocked(id: LocalIdentity) {
        val client = api ?: return
        val targets = current.pendingProfilePeers
            .filter { peer ->
                current.contactFor(peer)?.let { contact ->
                    !contact.hidden && peer !in current.blockedPeerIds
                } == true
            }
            .distinct()
        if (targets != current.pendingProfilePeers) {
            // Drop peers that are no longer contacts; keep the rest queued.
            current = current.copy(pendingProfilePeers = targets)
            persistLocked()
        }
        if (targets.isEmpty()) return
        ensureAuthLocked(client, id)
        val v1Body = encodeProfileUpdate(id.identityDoc())
        // A peer that already showed a composite document must not receive a
        // v1 profile update: its sticky policy would reject it as a downgrade.
        val v2Body = runCatching { encodeProfileUpdate(id.identityDocV2()) }.getOrNull()
        try {
            val prepared = mutableListOf<Triple<String, ByteArray, RatchetSession>>()
            for (peerId in targets) {
                var session = sessions[peerId] ?: continue
                val body = if (current.contactFor(peerId)?.pqSignatures == true) {
                    v2Body ?: v1Body
                } else {
                    v1Body
                }
                val envelope = try {
                    session.encrypt(body, nowMs().toULong())
                } catch (rekey: FfiException.RekeyRequired) {
                    session = try {
                        rekeySessionLocked(client, id, peerId, session)
                    } catch (unavailable: RekeyUnavailableException) {
                        notice = unavailable.message ?: SESSION_READ_ONLY_WARNING
                        continue
                    }
                    session.encrypt(body, nowMs().toULong())
                } catch (_: Exception) {
                    continue
                }
                prepared += Triple(peerId, envelope, session)
            }
            // Peers without a session, or whose session cannot encrypt right
            // now, stay queued for a later sync.
            if (prepared.isEmpty()) return
            var sessionRecords = current.sessions
            for ((peerId, _, session) in prepared) {
                sessionRecords = upsertSessionRecord(sessionRecords, peerId, session)
            }
            // Keep the peer queued until the exact envelope is accepted, so a
            // process death or offline reconnect cannot silently drop a profile
            // change. A retry re-encrypts from the persisted advanced state.
            current = current.copy(sessions = sessionRecords)
            persistLocked()
            val delivered = mutableSetOf<String>()
            val dropped = mutableSetOf<String>()
            for ((peerId, envelope, _) in prepared) {
                try {
                    client.sendEnvelope(
                        secureRandomBytes(16).toHex(),
                        peerId,
                        envelope,
                        current.token,
                    )
                    delivered += peerId
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: ApiException) {
                    if (failure.status in setOf(400, 403, 404, 409, 410, 413, 422)) {
                        dropped += peerId
                    }
                } catch (_: Exception) {
                    // Offline/5xx/429: keep the peer queued for a later sync.
                }
            }
            if (delivered.isNotEmpty() || dropped.isNotEmpty()) {
                current = current.copy(
                    pendingProfilePeers = current.pendingProfilePeers
                        .filterNot { it in delivered || it in dropped },
                )
                if (dropped.isNotEmpty()) {
                    syncError = "Some profile updates were dropped for unavailable contacts."
                }
                persistLocked()
                publishLocked()
            }
        } finally {
            v1Body.wipe()
            v2Body?.wipe()
        }
    }

    private suspend fun establishSessionLocked(
        client: SynaApi,
        id: LocalIdentity,
        peerIdHex: String,
    ): RatchetSession {
        val bundle = client.fetchBundle(peerIdHex, current.token)
        try {
            val peer = verifyPeerPrekeyBundle(bundle, current.serverIdHex, nowMs().toULong())
            val avatar = resolveAvatarLocked(
                client,
                peer.synaIdHex,
                peer.avatarId,
                peer.avatarHash,
                current.contactFor(peer.synaIdHex),
            )
            upsertContactLocked(
                peer.synaIdHex,
                peer.displayName,
                peer.synaIdHuman,
                peer.signingPublic.toBase64Url(),
                avatar.id,
                avatar.hash,
                avatar.path,
                peer.profileVersion.toLong(),
                pqSignatures = peer.pqSignatures,
                identityDocument = peer.identityDocument,
            )
            persistLocked()
            publishLocked()
            requireContactTrusted(peer.synaIdHex)
            // MET-13: the relay advertisement is the negotiation signal for a
            // new session. Once this device established v2 with this relay, a
            // relay that stops offering the capability fails closed instead of
            // silently downgrading to v1.
            val headerDecision = chooseHeaderConfidentiality(
                relayOffers = relayOffersHeaderConfidentiality,
                previouslyUpgraded = current.serverHeaderConfidentiality,
            )
            if (headerDecision.refuseLegacy) {
                throw IllegalStateException(HEADER_CONFIDENTIALITY_DOWNGRADE_WARNING)
            }
            val initiation = when {
                headerDecision.useV2 -> initiateSessionV2(
                    id,
                    bundle,
                    current.serverIdHex,
                    nowMs().toULong(),
                    peerCapabilitiesForSession(
                        bundleIsV2 = peer.pqSignatures,
                        headerConfidential = true,
                        rekey = false,
                    ),
                    0u,
                )
                peer.pqSignatures -> initiatePqxdhSession(
                    id,
                    bundle,
                    current.serverIdHex,
                    nowMs().toULong(),
                )
                else -> initiateSession(id, bundle, current.serverIdHex, nowMs().toULong())
            }
            try {
                val envelopeId = secureRandomBytes(16).toHex()
                client.sendEnvelope(envelopeId, peerIdHex, initiation.envelope(), current.token)
            } catch (failure: Exception) {
                runCatching { initiation.session().close() }
                throw failure
            }
            val session = initiation.session()
            if (BuildConfig.DEBUG) Log.d(TAG, "Sent init to $peerIdHex")
            sessions[peerIdHex]?.close()
            sessions[peerIdHex] = session
            current = current.copy(
                sessions = upsertSessionLocked(peerIdHex, session),
                serverHeaderConfidentiality = current.serverHeaderConfidentiality ||
                    headerDecision.useV2,
                serverPqxdh = current.serverPqxdh || peer.pqSignatures,
            )
            persistLocked()
            publishLocked()
            return session
        } finally {
            bundle.wipe()
        }
    }

    /**
     * Replaces a bounded session with a fresh explicit rekey (PQ-07).
     *
     * The caller has already seen [`FfiException.RekeyRequired`] from
     * `prepareEncrypt*`. This fetches the peer's bundle, sends a marked
     * SESSION_INIT, persists the new session before exposing it, and tears down
     * and zeroizes the old one. The new session has a new session ID; the old
     * one is no longer used for new traffic.
     *
     * A peer that cannot rekey (no `session-rekey` capability, or a suite-2
     * downgrade) raises [RekeyUnavailableException]; the caller must warn and
     * leave the session decrypt-only instead of retrying.
     */
    private suspend fun rekeySessionLocked(
        client: SynaApi,
        id: LocalIdentity,
        peerIdHex: String,
        existing: RatchetSession,
    ): RatchetSession {
        val bundle = client.fetchBundle(peerIdHex, current.token)
        try {
            val peer = verifyPeerPrekeyBundle(bundle, current.serverIdHex, nowMs().toULong())
            val existingContact = current.contactFor(peer.synaIdHex)
            val avatar = resolveAvatarLocked(
                client,
                peer.synaIdHex,
                peer.avatarId,
                peer.avatarHash,
                existingContact,
            )
            upsertContactLocked(
                peer.synaIdHex,
                peer.displayName,
                peer.synaIdHuman,
                peer.signingPublic.toBase64Url(),
                avatar.id,
                avatar.hash,
                avatar.path,
                peer.profileVersion.toLong(),
                pqSignatures = peer.pqSignatures,
                identityDocument = peer.identityDocument,
            )
            persistLocked()
            publishLocked()
            requireContactTrusted(peer.synaIdHex)
            val existingState = existing.stateBytes()
            val existingIsV2 = existing.headerConfidentiality()
            val capabilities = peerCapabilitiesForSession(
                bundleIsV2 = peer.pqSignatures,
                headerConfidential = existingIsV2,
                rekey = true,
            )
            val initiation = try {
                if (existingIsV2) {
                    initiateRekeySessionV2(
                        id,
                        bundle,
                        current.serverIdHex,
                        nowMs().toULong(),
                        capabilities,
                        existingState,
                        0u,
                    )
                } else {
                    initiateRekeySession(
                        id,
                        bundle,
                        current.serverIdHex,
                        nowMs().toULong(),
                        capabilities,
                        existingState,
                    )
                }
            } catch (failure: FfiException) {
                when (failure) {
                    is FfiException.RekeyNotNegotiated,
                    is FfiException.DowngradeRejected,
                    is FfiException.RekeyMarkerMissing,
                    is FfiException.HeaderConfidentialityNotNegotiated,
                    is FfiException.EnvelopeVersionMismatch,
                    -> throw RekeyUnavailableException(cause = failure)
                    else -> throw failure
                }
            } finally {
                existingState.wipe()
            }
            try {
                client.sendEnvelope(
                    secureRandomBytes(16).toHex(),
                    peerIdHex,
                    initiation.envelope(),
                    current.token,
                )
            } catch (failure: Exception) {
                runCatching { initiation.session().close() }
                throw failure
            }
            val session = initiation.session()
            if (BuildConfig.DEBUG) Log.d(TAG, "Rekeyed session with $peerIdHex")
            sessions[peerIdHex]?.close()
            sessions[peerIdHex] = session
            current = current.copy(sessions = upsertSessionLocked(peerIdHex, session))
            persistLocked()
            notice = SESSION_REKEY_NOTICE
            error = null
            publishLocked()
            return session
        } finally {
            bundle.wipe()
        }
    }

    /**
     * Encrypts a payload, rekeying once when the session is over its bound.
     *
     * The first attempt that returns [`FfiException.RekeyRequired`] left the
     * session state unchanged, so the payload can be encrypted again with the
     * fresh session. The caller persists `prepared.nextState` before sending
     * either envelope.
     */
    private suspend fun prepareWithRekeyLocked(
        client: SynaApi,
        id: LocalIdentity,
        peerIdHex: String,
        session: RatchetSession,
        payload: ByteArray,
    ): Pair<RatchetSession, PreparedEnvelopeFfi> = try {
        session to session.prepareEncrypt(payload, nowMs().toULong())
    } catch (rekey: FfiException.RekeyRequired) {
        val fresh = rekeySessionLocked(client, id, peerIdHex, session)
        fresh to fresh.prepareEncrypt(payload, nowMs().toULong())
    }

    private suspend fun ensureAuthLocked(
        client: SynaApi,
        id: LocalIdentity,
        force: Boolean = false,
    ) {
        if (!force &&
            current.serverIdHex in verifiedServerIds &&
            current.token.isNotBlank() &&
            current.tokenExpiresAt > nowMs() + TOKEN_REFRESH_WINDOW_MS
        ) {
            identityVerifiedThisProcess = true
            syncPushRegistrationLocked()
            return
        }
        val info = try {
            client.serverInfo()
        } catch (failure: TlsPinMismatchException) {
            handlePinMismatchLocked(failure)
            throw failure
        }
        val tlsFingerprint = verifyServerInfoLocked(client, current.serverUrl, info)
        relayOffersHeaderConfidentiality =
            relayAdvertisesHeaderConfidentiality(info.capabilities)
        relayOffersPqxdh = relayAdvertisesPqxdh(info.capabilities)
        relayOffersPqSignatures = relayAdvertisesPqSignatures(info.capabilities)
        val (authInfo, auth) = authenticatePreferredLocked(
            client = client,
            id = id,
            baseUrl = current.serverUrl,
            info = info,
            pinnedFingerprint = tlsFingerprint.ifBlank { current.tlsFingerprintHex },
        )
        val previousTlsPin = current.tlsFingerprintHex
        val recordedTlsPin = tlsFingerprint.ifBlank { current.tlsFingerprintHex }
        current = current.copy(
            token = auth.token,
            tokenExpiresAt = auth.expiresAt,
            serverIdHex = authInfo.serverId,
            serverFingerprintHex = authInfo.fingerprint,
            tlsFingerprintHex = recordedTlsPin,
            tlsPinSource = tlsPinSourceAfterRecording(
                previousFingerprint = previousTlsPin,
                newFingerprint = recordedTlsPin,
                previousSource = current.tlsPinSource,
                recordedSource = TlsPinSource.FIRST_USE,
            ),
        )
        identityVerifiedThisProcess = true
        verifiedServerIds += authInfo.serverId
        // Fresh authentication is the recovery point after an offline period,
        // a ban/unban, or a relay reset that may have removed the endpoint.
        pushRegistrationMemo.invalidate()
        persistLocked()
        syncPushRegistrationLocked()
        // A role transfer keeps this token valid, so refresh the relay role on
        // every fresh authentication without adding a polling loop.
        runCatching { refreshServerRoleLocked(client) }
    }

    /**
     * Binds auth to the pinned TLS certificate on the OkHttp fallback path.
     *
     * This is not an RFC 9266 exporter. The Rust transport is the default
     * whenever the relay advertises `tls-exporter`; this value is used only for
     * relays that do not, and when a Rust connection fails. HTTP development
     * uses zero bytes.
     */
    private fun exporterFor(baseUrl: String, tlsFingerprintHex: String): ByteArray =
        if (baseUrl.startsWith("https://") && tlsFingerprintHex.length == 64) {
            tlsFingerprintHex.hexToBytes()
        } else {
            ByteArray(32)
        }

    private fun verifyServerInfoLocked(
        client: SynaApi,
        baseUrl: String,
        info: ServerInfoDto,
        allowServerChange: Boolean = false,
        clientChallengeHex: String? = null,
    ): String = verifyServerInfoWithFingerprintLocked(
        baseUrl = baseUrl,
        info = info,
        actualFingerprint = client.certificateFingerprint,
        allowServerChange = allowServerChange,
        clientChallengeHex = clientChallengeHex,
    )

    /**
     * Verifies a signed hello against an already-known certificate fingerprint.
     *
     * The Rust transport does not expose OkHttp's last-handshake certificate,
     * because it rejected any certificate that did not equal the stored pin
     * before writing a request. Passing that pin here keeps the same signed-
     * hello and server-identity checks as the OkHttp path.
     */
    private fun verifyServerInfoWithFingerprintLocked(
        baseUrl: String,
        info: ServerInfoDto,
        actualFingerprint: String?,
        allowServerChange: Boolean = false,
        clientChallengeHex: String? = null,
    ): String {
        if (!allowServerChange &&
            current.serverIdHex.isNotBlank() &&
            !current.serverIdHex.equals(info.serverId, ignoreCase = true)
        ) {
            throw IllegalStateException(
                "The server identity changed. Refusing to reconnect to a different Syna server.",
            )
        }
        if (!allowServerChange &&
            current.serverFingerprintHex.isNotBlank() &&
            !current.serverFingerprintHex.equals(info.fingerprint, ignoreCase = true)
        ) {
            throw IllegalStateException("The server identity fingerprint changed.")
        }
        if (!baseUrl.startsWith("https://")) return ""
        val actual = actualFingerprint
            ?: throw IllegalStateException("The TLS handshake did not provide a certificate.")
        val advertised = info.tlsFingerprint
            ?: throw IllegalStateException("The server did not advertise a TLS fingerprint.")
        if (!actual.equals(advertised, ignoreCase = true)) {
            throw IllegalStateException("The server's TLS fingerprint does not match its signed hello.")
        }
        val signature = info.helloSig
            ?: throw IllegalStateException("The server did not sign its hello.")
        if (clientChallengeHex != null &&
            !serverHelloChallengeEchoMatches(clientChallengeHex, info.challenge)
        ) {
            throw IllegalStateException(
                "The server's signed challenge does not match this address check.",
            )
        }
        val serverPublicKey = info.serverPub.hexToBytes()
        // A challenge-bound verifier rejects a hello that was signed without
        // this exact client challenge, including a replayed legacy hello or a
        // response signed for another probe. A negotiated v2 hello verifies both
        // signatures.
        verifyRelayHello(
            info = info,
            actualFingerprint = actual,
            signature = signature.hexToBytes(),
            clientChallengeHex = clientChallengeHex,
        )
        // The signature only proves that whoever holds this Ed25519 key signed
        // the fields. Derive the identity from the key as well, so a new key
        // cannot impersonate a pinned server by copying its stored IDs.
        requireServerIdentityBinding(
            serverPublicKey = serverPublicKey,
            declaredServerId = info.serverId,
            declaredFingerprint = info.fingerprint,
            storedServerId = current.serverIdHex,
            storedFingerprint = current.serverFingerprintHex,
            allowServerChange = allowServerChange,
        )
        return actual
    }

    /**
     * Probes a server whose certificate no longer matches the pin.
     *
     * The probe uses a separate client with unknown-certificate trust and no
     * token, then verifies the signed hello against the server identity already
     * stored on this device. Only a verified, same-identity result becomes a
     * reviewable rotation; every failure stays fail-closed.
     */
    private suspend fun handlePinMismatchLocked(
        failure: TlsPinMismatchException,
    ): Boolean {
        if (backgroundSyncing) return false
        if (current.serverIdHex.isBlank() || current.serverUrl.isBlank()) return false
        if (!failure.baseUrl.trimEnd('/')
                .equals(current.serverUrl.trimEnd('/'), ignoreCase = true)
        ) {
            return false
        }
        if (pinRotation != null) return true
        if (pinRotationDismissed) return false
        val request = try {
            probePinRotationLocked(
                baseUrl = current.serverUrl,
                expectedObservedFingerprint = failure.observedFingerprint,
                observedHost = failure.host,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (probeFailure: Exception) {
            Log.w(TAG, "TLS certificate rotation probe failed: ${probeFailure.javaClass.simpleName}")
            connected = false
            syncError = "The changed server certificate could not be verified: " +
                displayError(probeFailure)
            publishLocked()
            return false
        }
        pinRotation = request
        connected = false
        syncError = if (request.identityMatches) {
            "The server certificate changed. Review the new fingerprint before trusting it."
        } else {
            "The server certificate now belongs to a different Syna server identity. " +
                "Refusing to connect."
        }
        publishLocked()
        return true
    }

    private suspend fun probePinRotationLocked(
        baseUrl: String,
        expectedObservedFingerprint: String?,
        observedHost: String,
    ): PinRotationRequest {
        require(baseUrl.startsWith("https://")) {
            "A certificate rotation check requires an https server URL."
        }
        val probe = SynaApi(
            baseUrl = baseUrl,
            pinnedTlsFingerprint = null,
            allowUnknownCertificate = true,
        ).probeServerHello()
        val observed = normalizeTlsFingerprint(probe.certificateFingerprint)
            ?: throw IllegalStateException("The server did not present a readable certificate.")
        val expected = expectedObservedFingerprint?.let { value ->
            normalizeTlsFingerprint(value)
                ?: throw IllegalStateException(
                    "The observed certificate fingerprint was not valid.",
                )
        }
        if (expected != null && observed != expected) {
            throw IllegalStateException(
                "The server certificate changed again during verification.",
            )
        }
        val info = probe.info
        val advertised = normalizeTlsFingerprint(info.tlsFingerprint)
            ?: throw IllegalStateException(
                "The server did not advertise a valid TLS fingerprint.",
            )
        if (observed != advertised) {
            throw IllegalStateException(
                "The server's TLS fingerprint does not match its signed hello.",
            )
        }
        val signature = info.helloSig
            ?: throw IllegalStateException("The server did not sign its hello.")
        val serverPublicKey = info.serverPub.hexToBytes()
        verifyRelayHello(
            info = info,
            actualFingerprint = observed,
            signature = signature.hexToBytes(),
            clientChallengeHex = null,
            trackSticky = false,
        )
        // A probe has no trusted TLS pin yet, so the hello's self-declared
        // server_id is not enough. Derive the ID and fingerprint from the signed
        // public key and bind them to the identity saved on this device.
        val derivedServerId = serverIdFromPublicKey(serverPublicKey)
            ?: throw IllegalStateException("The server public key is not a valid Ed25519 key.")
        val derivedFingerprint = serverFingerprintFromPublicKey(serverPublicKey)
            ?: throw IllegalStateException("The server public key is not a valid Ed25519 key.")
        if (!derivedServerId.equals(info.serverId, ignoreCase = true) ||
            !derivedFingerprint.equals(info.fingerprint, ignoreCase = true)
        ) {
            throw IllegalStateException(
                "The server's signed identity fields do not match its public key.",
            )
        }
        val oldPin = normalizeTlsFingerprint(current.tlsFingerprintHex)
            ?: expected
            ?: throw IllegalStateException("There is no saved certificate pin to rotate.")
        val verdict = tlsPinRotationVerdict(
            storedServerId = current.serverIdHex,
            observedServerId = derivedServerId,
            helloVerified = true,
            pinnedFingerprint = oldPin,
            observedFingerprint = observed,
        )
        val identityMatches = verdict == TlsPinRotationVerdict.REVIEW_SAME_SERVER &&
            current.serverFingerprintHex.isNotBlank() &&
            current.serverFingerprintHex.equals(derivedFingerprint, ignoreCase = true)
        return PinRotationRequest(
            oldTlsFingerprint = oldPin,
            newTlsFingerprint = observed,
            serverId = current.serverIdHex,
            observedServerId = derivedServerId,
            serverName = current.serverName.ifBlank { serverDisplayName(baseUrl) },
            host = observedHost,
            baseUrl = baseUrl,
            identityMatches = identityMatches,
        )
    }

    /**
     * Runs the auth exchange on the stack selected by [chooseAuthTransport].
     *
     * The Rust path is the default whenever the relay advertises
     * `tls-exporter`; it re-fetches `GET /v1/server` on its own connection so
     * the exporter context is the same nonce the exporter covers. A relay that
     * does not advertise the capability keeps the legacy fingerprint binding.
     * Any Rust failure falls back to that unchanged OkHttp path with a visible,
     * non-fatal warning, because a relay that cannot serve the pinned Rust
     * connection must not lock the user out (ADR 0005 rollback). A
     * cancellation is never swallowed.
     */
    private suspend fun authenticatePreferredLocked(
        client: SynaApi,
        id: LocalIdentity,
        baseUrl: String,
        info: ServerInfoDto,
        pinnedFingerprint: String,
        allowServerChange: Boolean = false,
    ): Pair<ServerInfoDto, AuthResponseDto> {
        val pin = pinnedFingerprint.ifBlank { current.tlsFingerprintHex }
        val decision = chooseAuthTransport(
            isHttps = baseUrl.startsWith("https://"),
            pinnedFingerprint = pin,
            relayCapabilities = info.capabilities,
            debugOverride = rustTransportDebugOverride,
        )
        if (!decision.usesRustTransport) {
            return info to authenticateWith(client, id, info, exporterFor(baseUrl, pin))
        }
        return try {
            authenticateWithRust(
                client = client,
                baseUrl = baseUrl,
                id = id,
                pinnedFingerprint = pin,
                allowServerChange = allowServerChange,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(
                TAG,
                "Rust auth transport failed (${decision.reason}); falling back to OkHttp: " +
                    failure.javaClass.simpleName,
            )
            notice = "The relay could not bind authentication to the TLS channel; " +
                "using the certificate-pinned fallback."
            publishLocked()
            info to authenticateWith(client, id, info, exporterFor(baseUrl, pin))
        }
    }

    /**
     * Performs `GET /v1/server` and `POST /v1/auth` on one pinned Rust TLS
     * connection and signs the transcript with that connection's RFC 9266
     * exporter.
     */
    private suspend fun authenticateWithRust(
        client: SynaApi,
        baseUrl: String,
        id: LocalIdentity,
        pinnedFingerprint: String,
        allowServerChange: Boolean,
    ): Pair<ServerInfoDto, AuthResponseDto> = withContext(Dispatchers.IO) {
        val url = baseUrl.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("The Rust transport needs a valid server address.")
        val pinHex = normalizeTlsFingerprint(pinnedFingerprint)
            ?: throw IllegalStateException("The Rust transport needs a pinned TLS fingerprint.")
        val pin = pinHex.hexToBytes()
        val transport = try {
            RustTransport.connect(url.host, url.port.toUShort(), pin)
        } catch (failure: FfiException) {
            throw IOException("The Rust TLS transport could not connect.", failure)
        }
        transport.use {
            val serverResponse = transport.getWithCapabilities(
                "/v1/server",
                CLIENT_CAPABILITIES,
            )
            val info = client.decodeServerInfoBody(
                client.decodeRustTransportBody(serverResponse.status.toInt(), serverResponse.body),
            )
            verifyServerInfoWithFingerprintLocked(
                baseUrl = baseUrl,
                info = info,
                actualFingerprint = pinHex,
                allowServerChange = allowServerChange,
            )
            val serverNonce = info.nonce.hexToBytes()
            val exporter = transport.exporter(serverNonce)
            check(exporter.size == 32) { "The Rust transport returned a malformed exporter." }
            check(!exporter.contentEquals(pin) && exporter.any { it != 0.toByte() }) {
                "The Rust transport returned the certificate fingerprint instead of an exporter."
            }
            val clientNonce = secureRandomBytes(32)
            val signature = id.signAuth(info.serverId, serverNonce, clientNonce, exporter)
            val body = client.encodeAuthRequest(
                synaIdHex = id.synaIdHex(),
                nonceSHex = info.nonce,
                nonceCHex = clientNonce.toHex(),
                tlsExporterHex = exporter.toHex(),
                signatureHex = signature.toHex(),
            )
            val authResponse = transport.postJson("/v1/auth", body.toByteArray(Charsets.UTF_8))
            val auth = client.decodeAuthResponseBody(
                client.decodeRustTransportBody(authResponse.status.toInt(), authResponse.body),
            )
            info to auth
        }
    }

    private suspend fun authenticateWith(
        client: SynaApi,
        id: LocalIdentity,
        info: ServerInfoDto,
        exporter: ByteArray,
    ): AuthResponseDto {
        val serverNonce = info.nonce.hexToBytes()
        val clientNonce = secureRandomBytes(32)
        val signature = id.signAuth(info.serverId, serverNonce, clientNonce, exporter)
        return client.authenticate(
            id.synaIdHex(),
            info.nonce,
            clientNonce.toHex(),
            exporter.toHex(),
            signature.toHex(),
        )
    }

    /** Whether this relay can publish and serve PQXDH material. */
    private fun relaySupportsPqxdh(): Boolean =
        (relayOffersPqxdh || current.serverPqxdh) &&
            (relayOffersPqSignatures || current.serverPqSignatures)

    /**
     * Ensures the relay has prekey material that covers this device.
     *
     * A v1-only relay keeps the byte-for-byte v1 path. A relay that advertised
     * `pqxdh` gets a v2 bundle with a signed ML-KEM-768 prekey and a PQ
     * one-time prekey batch; the PQ pool is refilled below the relay's
     * replenishment threshold, and the signed prekeys rotate on the 7-day
     * schedule. A pending upload is always retried with the exact same bytes
     * and secrets, so a crash or lost response can never reuse an id.
     */
    private suspend fun ensurePrekeysLocked(client: SynaApi, id: LocalIdentity) {
        // A pending refresh is retried with the exact same material. Generating
        // a new SPK here would risk reusing an id the relay may already have.
        if (current.pendingPrekeys != null) {
            completePendingPrekeyRefreshLocked(client, id)
            return
        }
        val prekeys = current.prekeys ?: return
        val now = nowMs()
        val pqSupported = relaySupportsPqxdh()
        if (pqSupported && prekeys.bundleV2.isNotBlank() && !prekeys.pqBatchUploaded) {
            // Admission carried only the inline PQ-OPK. Send the rest of the
            // batch with a prekey update using the same bundle and ids.
            current = current.stagePendingPrekeyRefresh(prekeys.copy(pqBatchUploaded = true))
            persistLocked()
            completePendingPrekeyRefreshLocked(client, id)
            return
        }
        val plan = if (pqSupported && prekeys.bundleV2.isBlank()) {
            // The relay just negotiated PQXDH. Publish v2 material even when
            // the v1 prekeys are still fresh; the old classical OPK (if any)
            // stays in the relay pool and its secret/public are preserved.
            PrekeyRefreshPlan(
                kind = PrekeyRefreshKind.FULL,
                rotateSignedPrekey = true,
                pqOneTimePrekeyBatch = PQ_OPK_BATCH_SIZE,
            )
        } else {
            planPrekeyRefresh(
                nowMs = now,
                createdAtMs = prekeys.createdAt,
                expiresAtMs = prekeys.expiresAt,
                hasOneTimePrekey = if (pqSupported) {
                    prekeys.pqOneTimePrekeys.isNotEmpty()
                } else {
                    prekeys.oneTimePrekeySecret != null
                },
                pqSupported = pqSupported,
                unusedPqOneTimePrekeys = prekeys.pqOneTimePrekeys.size,
            )
        }
        if (!plan.needed) return
        val stored = when (plan.kind) {
            PrekeyRefreshKind.PQ_REFILL -> {
                // A PQ refill keeps the signed prekeys and identity document;
                // only the pooled PQ one-time prekeys are replaced.
                if (prekeys.bundleV2.isBlank()) return
                refillPqOneTimePrekeysToStored(id, prekeys, plan.pqOneTimePrekeyBatch)
            }
            PrekeyRefreshKind.FULL -> {
                val signedPrekeyId = current.nextPrekeyId
                if (pqSupported) {
                    val material = id.createPrekeysV2(
                        current.serverIdHex,
                        signedPrekeyId.toUInt(),
                        (signedPrekeyId + 1).toUInt(),
                        current.nextPqPrekeyId.toUInt(),
                        pqOpkId(current.nextPqPrekeyId + 1).toUInt(),
                        plan.pqOneTimePrekeyBatch.toUInt(),
                        now.toULong(),
                        PREKEY_TTL_MS.toULong(),
                    )
                    // An upgrade keeps the already-pooled classical OPK and
                    // every unused PQ-OPK secret; the relay evicts oldest ids
                    // beyond its 200-key cap, so keep the newest 200.
                    val storedV2 = materialV2ToStored(material, now)
                    val merged = (prekeys.pqOneTimePrekeys + storedV2.pqOneTimePrekeys)
                        .distinctBy { it.id }
                        .sortedByDescending { it.id }
                        .take(PQ_OPK_MAX_STORED)
                        .sortedBy { it.id }
                    storedV2.copy(
                        oneTimePrekeyId = prekeys.oneTimePrekeyId,
                        oneTimePrekeySecret = prekeys.oneTimePrekeySecret,
                        oneTimePrekeyPublic = prekeys.oneTimePrekeyPublic,
                        pqOneTimePrekeys = merged,
                    )
                } else {
                    val material = id.createPrekeys(
                        current.serverIdHex,
                        signedPrekeyId.toUInt(),
                        (signedPrekeyId + 1).toUInt(),
                        now.toULong(),
                        PREKEY_TTL_MS.toULong(),
                    )
                    materialToStored(material, now).also { material.bundle.wipe() }
                }
            }
            PrekeyRefreshKind.NONE -> return
        }
        // Persist the staged material and the advanced ids before the network
        // call. A crash after the relay accepts but before the local commit
        // retries this exact bundle on startup.
        current = current.stagePendingPrekeyRefresh(stored)
        persistLocked()
        completePendingPrekeyRefreshLocked(client, id)
    }

    /**
     * Uploads the staged prekey material and promotes it on success.
     *
     * On failure [PersistedState.pendingPrekeys] stays populated, so the next
     * poll retries the same SPK/OPK/PQ-OPK generation.
     */
    private suspend fun completePendingPrekeyRefreshLocked(
        client: SynaApi,
        id: LocalIdentity,
    ) {
        val pending = current.pendingPrekeys ?: return
        val useV2 = pending.bundleV2.isNotBlank()
        val encoded = if (useV2) pending.bundleV2 else pending.bundle
        val bundle = encoded.base64UrlBytes()
        try {
            // A refresh always includes a fresh OPK (classical or PQ), so this
            // is a prekey update and the explicit OPK-clear flag stays false.
            uploadPrekeysLocked(
                client = client,
                id = id,
                bundle = bundle,
                updateKind = "prekey",
                clearOneTimePrekey = false,
                useV2 = useV2,
                pqOneTimePrekeys = if (useV2) {
                    pending.pqOneTimePrekeys.map { it.public }
                } else {
                    emptyList()
                },
            )
        } finally {
            bundle.wipe()
        }
        current = current.commitPendingPrekeyRefresh().let { state ->
            if (useV2) {
                state.copy(prekeys = state.prekeys?.copy(pqBatchUploaded = true))
            } else {
                state
            }
        }
        persistLocked()
    }

    /**
     * Uploads a bundle with a fresh server nonce and an identity signature.
     *
     * A v2 bundle also carries the ML-DSA-65 update-transcript signature and
     * the additive PQ one-time prekey batch. A replayed or expired nonce is
     * retried once with a new `GET /v1/server` challenge. Other failures bubble
     * up so the caller's poll backoff applies.
     */
    @Suppress("LongParameterList")
    private suspend fun uploadPrekeysLocked(
        client: SynaApi,
        id: LocalIdentity,
        bundle: ByteArray,
        updateKind: String,
        clearOneTimePrekey: Boolean,
        useV2: Boolean = false,
        pqOneTimePrekeys: List<String> = emptyList(),
    ) {
        var retriedNonce = false
        while (true) {
            val info = client.serverInfo()
            verifyServerInfoLocked(client, current.serverUrl, info)
            val nonce = info.nonce.hexToBytes()
            val digest = bundle.sha256Bytes()
            try {
                if (useV2) {
                    val signature = id.signPrekeyUpdateV2(
                        info.serverId,
                        nonce,
                        updateKind,
                        digest,
                        clearOneTimePrekey,
                    )
                    try {
                        client.uploadPrekeys(
                            bundle = bundle,
                            token = current.token,
                            nonceHex = info.nonce,
                            signatureHex = signature.ed25519.toHex(),
                            updateKind = updateKind,
                            clearOneTimePrekey = clearOneTimePrekey,
                            pqSignatureHex = signature.pq.toHex(),
                            pqOneTimePrekeys = pqOneTimePrekeys.takeIf { it.isNotEmpty() },
                        )
                    } finally {
                        signature.ed25519.wipe()
                        signature.pq.wipe()
                    }
                } else {
                    val signature = try {
                        id.signPrekeyUpdate(
                            info.serverId,
                            nonce,
                            updateKind,
                            digest,
                            clearOneTimePrekey,
                        )
                    } finally {
                        // The signature bytes are handed to the request as hex.
                    }
                    try {
                        client.uploadPrekeys(
                            bundle = bundle,
                            token = current.token,
                            nonceHex = info.nonce,
                            signatureHex = signature.toHex(),
                            updateKind = updateKind,
                            clearOneTimePrekey = clearOneTimePrekey,
                        )
                    } finally {
                        signature.wipe()
                    }
                }
                return
            } catch (failure: ApiException) {
                if (failure.code != "invalid_nonce" || retriedNonce) throw failure
                retriedNonce = true
            } finally {
                nonce.wipe()
                digest.wipe()
            }
        }
    }

    /**
     * Builds an upload-ready v2 bundle from a fresh PQ one-time prekey batch.
     *
     * The signed prekeys and composite identity document are reused, so the
     * relay's SPK/PQSPK generation does not move; only the additive PQ pool
     * grows. The new secrets are merged into the active list so an initiation
     * that claims any of them can still be accepted.
     */
    private fun refillPqOneTimePrekeysToStored(
        id: LocalIdentity,
        prekeys: StoredPrekeys,
        count: Int,
    ): StoredPrekeys {
        val bundle = prekeys.bundleV2.base64UrlBytes()
        try {
            val refill = id.refillPqOneTimePrekeys(
                bundle,
                current.serverIdHex,
                pqOpkId(current.nextPqPrekeyId).toUInt(),
                count.toUInt(),
            )
            return try {
                prekeys.copy(
                    bundleV2 = refill.bundle.toBase64Url(),
                    pqOneTimePrekeys = (prekeys.pqOneTimePrekeys + refill.pqOneTimePrekeys.map {
                        StoredPqOneTimePrekey(
                            id = it.id.toLong(),
                            secret = it.secret.toBase64Url(),
                            public = it.public.toBase64Url(),
                        )
                    }).distinctBy { it.id },
                )
            } finally {
                refill.bundle.wipe()
                refill.pqOneTimePrekeys.forEach {
                    it.secret.wipe()
                    it.public.wipe()
                }
            }
        } finally {
            bundle.wipe()
        }
    }
    private fun startPollingLocked() {
        if (!(foreground || serviceActive || pushWakeActive) ||
            !current.onboardingComplete ||
            api == null
        ) {
            return
        }
        startBackgroundSyncLocked()
        if (identityVerifiedThisProcess) startEventStreamLocked()
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive) {
                var retryAfterMs = 0L
                try {
                    mutex.withLock { pollOnceLocked() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Polling failed: ${failure.javaClass.simpleName}")
                    retryAfterMs = (failure as? ApiException)?.retryAfterMs ?: 0L
                    mutex.withLock {
                        connected = false
                        if (failure is TlsPinMismatchException) {
                            handlePinMismatchLocked(failure)
                        }
                        syncError = displayError(failure)
                        if (failure is ApiException && failure.status == 401) {
                            current = current.copy(token = "", tokenExpiresAt = 0)
                            persistLocked()
                        }
                        publishLocked()
                    }
                }
                val baseDelay = when {
                    !connected -> RETRY_INTERVAL_MS
                    foreground -> POLL_INTERVAL_MS
                    else -> BACKGROUND_POLL_INTERVAL_MS
                }
                // Honor a relay 429 Retry-After without ever polling faster
                // than the normal cadence.
                delay(maxOf(baseDelay, retryAfterMs))
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
        backgroundSyncJob?.cancel()
        backgroundSyncJob = null
        stopEventStream()
    }

    private fun startBackgroundSyncLocked() {
        val hasBackgroundServer = current.serverStates.values.any {
            it.backgroundSync && it.serverIdHex.isNotBlank() && it.serverIdHex != current.serverIdHex
        }
        if (!hasBackgroundServer || backgroundSyncJob?.isActive == true) return
        backgroundSyncJob = scope.launch {
            delay(BACKGROUND_SERVER_SYNC_DELAY_MS)
            while (isActive) {
                try {
                    mutex.withLock { syncInactiveServersLocked() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Background server sync failed: ${failure.javaClass.simpleName}")
                }
                delay(BACKGROUND_SERVER_SYNC_INTERVAL_MS)
            }
        }
    }

    /**
     * Fetches and decrypts mailboxes for inactive servers that opted into
     * background delivery. The active server stays the only source for the UI;
     * each inactive server is loaded, polled, and saved back as an isolated
     * snapshot while the active UI snapshot is temporarily suppressed.
     */
    private suspend fun syncInactiveServersLocked() {
        if (backgroundSyncing) return
        val activeId = current.serverIdHex
        val activeSnapshot = current.toServerState()
        val targets = current.serverStates.values.filter {
            it.backgroundSync && it.serverIdHex.isNotBlank() && it.serverIdHex != activeId
        }
        if (targets.isEmpty()) return

        val savedConnected = connected
        val savedSyncError = syncError
        val savedTypingPeers = typingPeers.toMap()
        val savedFailedAttempts = failedEnvelopeAttempts.toMap()
        val savedLastGroupSync = lastGroupSync
        val savedLastServerProfileSync = lastServerProfileSync
        val savedLastAvatarRepair = lastAvatarRepair
        val savedIdentityVerified = identityVerifiedThisProcess

        backgroundSyncing = true
        try {
            current = current.copy(serverStates = current.serverStates + (activeId to activeSnapshot))
            sessions.values.forEach { runCatching { it.close() } }
            sessions.clear()
            api = null
            for (target in targets) {
                val latest = current.serverStates[target.serverIdHex] ?: continue
                sessions.values.forEach { runCatching { it.close() } }
                sessions.clear()
                api = null
                current = current.withServerState(latest)
                reloadMlsHandleLocked()
                restoreSessionsLocked()
                api = SynaApi(
                    current.serverUrl,
                    pinnedTlsFingerprint = current.tlsFingerprintHex.takeIf { it.isNotBlank() },
                    allowUnknownCertificate = current.tlsFingerprintHex.isBlank(),
                )
                lastGroupSync = 0
                lastServerProfileSync = 0
                lastAvatarRepair = 0
                typingPeers.clear()
                failedEnvelopeAttempts.clear()
                try {
                    pollOnceLocked()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (BuildConfig.DEBUG) {
                        Log.w(
                            TAG,
                            "Background sync failed: ${failure.javaClass.simpleName}",
                        )
                    }
                }
                val updated = current.toServerState()
                current = current.copy(
                    serverStates = current.serverStates + (target.serverIdHex to updated),
                )
            }
        } finally {
            // Clear the guard before restoration. Any MLS import or API
            // reconstruction below can throw, and leaving this true would
            // suppress every later publish and background sweep.
            backgroundSyncing = false
            sessions.values.forEach { runCatching { it.close() } }
            sessions.clear()
            api = null
            typingPeers.clear()
            typingPeers.putAll(savedTypingPeers)
            failedEnvelopeAttempts.clear()
            failedEnvelopeAttempts.putAll(savedFailedAttempts)
            lastGroupSync = savedLastGroupSync
            lastServerProfileSync = savedLastServerProfileSync
            lastAvatarRepair = savedLastAvatarRepair
            identityVerifiedThisProcess = savedIdentityVerified
            // Restore the active snapshot before any fallible reload so a
            // failure cannot leave the UI pointed at the inactive server.
            val restored = current.serverStates[activeId] ?: activeSnapshot
            current = current
                .copy(activeServerId = activeId)
                .withServerState(restored)
            try {
                reloadMlsHandleLocked()
                restoreSessionsLocked()
                api = SynaApi(
                    current.serverUrl,
                    pinnedTlsFingerprint = current.tlsFingerprintHex.takeIf { it.isNotBlank() },
                    allowUnknownCertificate = current.tlsFingerprintHex.isBlank(),
                )
                connected = savedConnected
                syncError = savedSyncError
            } catch (failure: Exception) {
                Log.w(
                    TAG,
                    "Could not restore the active server after background sync: " +
                        failure.javaClass.simpleName,
                )
                connected = false
                syncError = displayError(failure)
            } finally {
                persistLocked()
                publishLocked()
                if (foreground || serviceActive) startEventStreamLocked()
            }
        }
    }

    private fun startEventStreamLocked() {
        if (backgroundSyncing ||
            !identityVerifiedThisProcess ||
            eventJob?.isActive == true ||
            api == null ||
            current.token.isBlank()
        ) {
            return
        }
        eventJob = scope.launch {
            while (isActive) {
                if (backgroundSyncing) {
                    delay(500)
                    continue
                }
                val client = api
                val token = current.token
                if (client == null || token.isBlank()) {
                    delay(5_000)
                    continue
                }
                val closed = CompletableDeferred<Unit>()
                val listener = object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (isEventStreamWake(text)) {
                            scope.launch {
                                mutex.withLock {
                                    runCatching { pollOnceLocked() }
                                }
                            }
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        closed.complete(Unit)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                        closed.complete(Unit)
                    }
                }
                val socket = runCatching { client.openEventSocket(token, listener) }.getOrNull()
                if (socket == null) {
                    delay(5_000)
                    continue
                }
                eventSocket = socket
                closed.await()
                eventSocket = null
                if (isActive) delay(5_000)
            }
        }
    }

    private fun stopEventStream() {
        eventJob?.cancel()
        eventJob = null
        eventSocket?.cancel()
        eventSocket = null
    }

    private suspend fun pollOnceLocked() {
        val client = api ?: return
        val id = identity ?: return
        if (!current.onboardingComplete) return
        purgeExpiredMessagesLocked()
        ensureAuthLocked(client, id)
        runCatching { ensureMlsKeyPackagesLocked(client, id) }
            .onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "MLS KeyPackage upload failed", it) }
        flushPendingSendsLocked(client)
        flushPendingMlsSendsLocked(client)
        flushPendingReactionsLocked(client)
        flushPendingEditsLocked(client)
        retryPendingReceiptsLocked(client)
        if (current.pendingProfilePeers.isNotEmpty()) {
            runCatching { sendProfileUpdatesLocked(id) }
                .onFailure { syncError = "Profile update will retry: ${displayError(it)}" }
        }
        startEventStreamLocked()
        if (nowMs() - lastServerProfileSync >= GROUP_SYNC_INTERVAL_MS) {
            lastServerProfileSync = nowMs()
            runCatching { refreshServerProfileLocked(client) }
                .onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "Server profile refresh failed", it) }
            // Reuse the profile interval so a newly promoted member becomes
            // owner in the UI without aggressive polling.
            runCatching { refreshServerRoleLocked(client) }
                .onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "Server role refresh failed", it) }
            // Recovery for an endpoint the relay may have dropped while the
            // process stayed alive. This is claimed once per app/server
            // session and only runs when the memo has no live registration.
            runCatching { refreshPushRegistrationLocked() }
                .onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "Push refresh failed", it) }
        }
        ensurePrekeysLocked(client, id)
        val nowForMls = nowMs()
        if (nowForMls - lastMlsPoll >= MLS_POLL_INTERVAL_MS) {
            lastMlsPoll = nowForMls
            for (group in current.groups.filter { !it.left && (it.mlsEnabled || !it.mlsChecked) }.toList()) {
                runCatching { syncMlsMessagesLocked(client, id, group.groupIdHex) }
                    .onFailure {
                        if (BuildConfig.DEBUG) {
                            Log.w(TAG, "MLS poll failed", it)
                        }
                    }
            }
        }
        if (current.profileSyncPending) {
            runCatching { syncProfileLocked(client, id) }
                .onFailure { syncError = "Profile sync will retry: ${displayError(it)}" }
        }
        if (nowMs() - lastAvatarRepair >= AVATAR_REPAIR_INTERVAL_MS) {
            lastAvatarRepair = nowMs()
            runCatching { repairMissingAvatarsLocked(client) }
                .onFailure { if (BuildConfig.DEBUG) Log.w(TAG, "Avatar repair failed", it) }
        }
        runCatching { syncGroupsLocked(client, id) }
            .onFailure { syncError = displayError(it) }
        val pollServerId = current.serverIdHex
        var maxSeq = current.lastProcessedSeq
        var protocolError: String? = null
        var envelopePages = 0
        var pollScopeCurrent = true
        poll@ while (true) {
            val batchStartSeq = maxSeq
            // A mailbox read does not mutate local state. Release the state
            // mutex while waiting on the relay so a slow response cannot queue
            // sends, receipts, and server switches behind the 35-second call
            // timeout. The helper keeps the mutex for inactive-server sweeps,
            // where `current` is temporarily another server, and returns null
            // if the active scope changed during the request.
            val batch = fetchEnvelopesOffStateLock(
                client = client,
                id = id,
                serverId = pollServerId,
                afterSeq = maxSeq,
            ) ?: run {
                pollScopeCurrent = false
                break@poll
            }
            if (batch.isEmpty()) break
            // Another poll may have advanced the mailbox while the mutex was
            // released; skip rows that are already committed.
            maxSeq = maxOf(maxSeq, current.lastProcessedSeq)
            if (BuildConfig.DEBUG) Log.d(TAG, "Fetched ${batch.size} envelopes after $maxSeq")
            for (fetched in batch) {
                if (fetched.seq <= maxSeq) continue
                val envelope = fetched.envelope.base64UrlBytes()
                var processed = false
                try {
                    // MET-13: detect the outer layout first. A v2 envelope has
                    // no plaintext routing header; it is opened with the local
                    // identity before dispatch.
                    val envelopeIsV2 = isEnvelopeV2(envelope)
                    val info = if (envelopeIsV2) {
                        inspectEnvelopeV2(id, envelope)
                    } else {
                        inspectEnvelope(envelope)
                    }
                    if (info.recipientIdHex == id.synaIdHex() && info.senderIdHex != id.synaIdHex()) {
                        val existing = sessions[info.senderIdHex]
                        val downgrade = existing != null &&
                            envelopeVersionDowngradeDetected(
                                existing.headerConfidentiality(),
                                envelopeIsV2,
                            )
                        if (downgrade) {
                            // Never reinterpret v1 bytes for a v2 session. The
                            // row is consumed with a visible warning instead of
                            // retried forever.
                            error = null
                            notice = HEADER_CONFIDENTIALITY_DOWNGRADE_WARNING
                            publishLocked()
                        } else {
                            when {
                                info.groupIdHex != null ->
                                    processGroupRatchetLocked(client, id, envelope, info)
                                info.senderIdHex in current.blockedPeerIds ->
                                    processBlockedDirectLocked(client, id, envelope, info)
                                info.kind == "init" -> processInitLocked(client, id, envelope, info)
                                info.kind == "ratchet" ->
                                    processRatchetLocked(client, id, envelope, info)
                                info.kind == "receipt" -> processReceiptLocked(id, envelope, info)
                                info.kind == "typing" -> processTypingLocked(id, envelope, info)
                                else -> Unit
                            }
                        }
                    }
                    processed = true
                    failedEnvelopeAttempts.remove(fetched.seq)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(
                        TAG,
                        "Could not process envelope seq=${fetched.seq}: " +
                            failure.javaClass.simpleName,
                    )
                    val attempts = (failedEnvelopeAttempts[fetched.seq] ?: 0) + 1
                    failedEnvelopeAttempts[fetched.seq] = attempts
                    if (attempts < MAX_ENVELOPE_ATTEMPTS) {
                        protocolError = "${displayError(failure)} Retrying."
                        break@poll
                    }
                    Log.w(TAG, "Skipping envelope seq=${fetched.seq} after $attempts attempts")
                    protocolError = "${displayError(failure)} A message was skipped."
                    failedEnvelopeAttempts.remove(fetched.seq)
                    processed = true
                } finally {
                    envelope.wipe()
                }
                if (processed) {
                    maxSeq = fetched.seq
                    current = current.copy(lastProcessedSeq = maxSeq)
                    persistLocked()
                }
            }
            envelopePages += 1
            // A short page is not end-of-stream: the relay's 4 MiB byte
            // budget can return fewer rows than requested while more remain.
            if (!envelopeFetchHasMore(batch.size, maxSeq > batchStartSeq) ||
                envelopePages >= MAX_ENVELOPE_PAGES_PER_POLL
            ) {
                break
            }
        }
        if (!pollScopeCurrent) return
        if (maxSeq > current.lastAckedSeq) {
            if (BuildConfig.DEBUG) Log.d(TAG, "Acknowledging mailbox through $maxSeq")
            client.ack(id.synaIdHex(), maxSeq, current.token)
            current = current.copy(lastAckedSeq = maxSeq)
            persistLocked()
        }
        connected = true
        syncError = protocolError
        publishLocked()
    }

    /**
     * Fetches one mailbox page without holding [mutex] when this poll belongs
     * to the visible active server.
     *
     * The caller holds [mutex] and [current] is the active server. Releasing it
     * lets local writes and server switches run during a slow relay response.
     * An inactive-server sweep keeps the mutex because [current] is switched to
     * the inactive server and must never become visible to local operations.
     *
     * Returns null when the poll scope changed while the request was in flight,
     * so the caller discards the page instead of merging it into another
     * server's state. This is only a transport read: no security decision,
     * token, or protocol state is relaxed.
     */
    private suspend fun fetchEnvelopesOffStateLock(
        client: SynaApi,
        id: LocalIdentity,
        serverId: String,
        afterSeq: Long,
    ): List<FetchedEnvelopeDto>? {
        val mailboxId = id.synaIdHex()
        val token = current.token
        val mayReleaseStateLock = pollFetchScopeIsCurrent(
            expectedServerId = serverId,
            expectedIdentityId = mailboxId,
            expectedApi = client,
            currentServerId = current.serverIdHex,
            currentIdentityId = identity?.synaIdHex().orEmpty(),
            currentApi = api,
            activeServerId = current.activeServerId,
            backgroundSyncing = backgroundSyncing,
        )
        if (!mayReleaseStateLock) {
            return client.fetchEnvelopes(mailboxId, afterSeq, token, FETCH_BATCH)
        }
        mutex.unlock()
        val result = try {
            Result.success(
                client.fetchEnvelopes(mailboxId, afterSeq, token, FETCH_BATCH),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        } finally {
            // Re-lock even when the polling job is cancelled. The enclosing
            // mutex.withLock must always see a locked mutex in its finally, or
            // it could release a lock now owned by another coroutine.
            withContext(NonCancellable) { mutex.lock() }
        }
        val scopeIsCurrent = pollFetchScopeIsCurrent(
            expectedServerId = serverId,
            expectedIdentityId = mailboxId,
            expectedApi = client,
            currentServerId = current.serverIdHex,
            currentIdentityId = identity?.synaIdHex().orEmpty(),
            currentApi = api,
            activeServerId = current.activeServerId,
            backgroundSyncing = backgroundSyncing,
        )
        if (!scopeIsCurrent) {
            // The request used an API instance that a server switch, reconnect,
            // or reviewed certificate re-pin has since replaced. Its failure
            // belongs to the old scope: never clear the new token, reopen a pin
            // review, or merge the page.
            if (BuildConfig.DEBUG) {
                result.exceptionOrNull()?.let {
                    Log.d(TAG, "Discarded stale poll failure: ${it.javaClass.simpleName}")
                }
            }
            return null
        }
        return result.getOrThrow()
    }

    private suspend fun processBlockedDirectLocked(
        client: SynaApi,
        id: LocalIdentity,
        envelope: ByteArray,
        info: com.syna.core.EnvelopeInfo,
    ) {
        when (info.kind) {
            "init" -> processInitLocked(client, id, envelope, info, blocked = true)
            "ratchet" -> {
                val session = sessions[info.senderIdHex]
                    ?: throw IllegalStateException("No active session for this blocked sender.")
                val plaintext = if (info.headerConfidential) {
                    session.decryptV2(id, envelope)
                } else {
                    session.decrypt(envelope)
                }
                plaintext.wipe()
                current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
                persistLocked()
            }
            "receipt" -> processReceiptLocked(id, envelope, info)
            "typing" -> {
                val session = sessions[info.senderIdHex] ?: return
                val plaintext = runCatching {
                    if (info.headerConfidential) {
                        session.decryptV2(id, envelope)
                    } else {
                        session.decrypt(envelope)
                    }
                }.getOrNull() ?: return
                plaintext.wipe()
                current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
                persistLocked()
            }
            else -> Unit
        }
    }

    private suspend fun processInitLocked(
        client: SynaApi,
        id: LocalIdentity,
        envelope: ByteArray,
        info: com.syna.core.EnvelopeInfo,
        blocked: Boolean = false,
    ) {
        val prekeys = current.prekeys ?: throw IllegalStateException("Local prekeys are missing.")
        if (info.rekey) {
            acceptRekeyInitLocked(client, id, envelope, info, prekeys, blocked)
            return
        }
        val bundleBytes = activePrekeyBundleBytes(prekeys)
        val signedSecret = prekeys.signedPrekeySecret.base64UrlBytes()
        val oneTimeSecret = if (info.usesOneTimePrekey) {
            prekeys.oneTimePrekeySecret?.base64UrlBytes()
                ?: throw IllegalStateException("The one-time prekey for this invitation was already used.")
        } else {
            null
        }
        val bundleIsV2 = info.suite.toInt() == SESSION_SUITE_HYBRID
        val pqPrekeyId = info.pqPrekeyId?.toLong()
        val usesPqOpk = pqPrekeyId != null && isPqOneTimePrekeyId(pqPrekeyId)
        val pqSignedSecret = if (bundleIsV2) {
            prekeys.pqSignedPrekeySecret.base64UrlBytes()
        } else {
            null
        }
        val oneTimePublic = if (info.usesOneTimePrekey) {
            prekeys.oneTimePrekeyPublic.takeIf { it.isNotBlank() }?.base64UrlBytes()
        } else {
            null
        }
        val pqOneTimePublic = if (usesPqOpk) {
            prekeys.pqOneTimePrekeys.firstOrNull { it.id == pqPrekeyId }?.public
                ?.takeIf { it.isNotBlank() }
                ?.base64UrlBytes()
        } else {
            null
        }
        val pqOneTimeSecret = if (usesPqOpk) {
            prekeys.pqOneTimePrekeys.firstOrNull { it.id == pqPrekeyId }?.secret?.base64UrlBytes()
                ?: throw IllegalStateException(
                    "The PQ one-time prekey for this invitation was already used.",
                )
        } else {
            null
        }
        if (BuildConfig.DEBUG) {
            Log.d(
                TAG,
                "Accepting init from ${info.senderIdHex} " +
                    "(opk=${info.usesOneTimePrekey}, pqxdh=$bundleIsV2, pqOpk=$usesPqOpk)",
            )
        }
        val existingSession = sessions[info.senderIdHex]
        if (existingSession != null &&
            !initReplacementAllowed(existingSession.headerConfidentiality(), info.headerConfidential)
        ) {
            error = null
            notice = HEADER_CONFIDENTIALITY_DOWNGRADE_WARNING
            publishLocked()
            return
        }
        val existingState = existingSession?.stateBytes()
        try {
            val session = try {
                if (info.headerConfidential) {
                    acceptSessionV2(
                        id,
                        bundleBytes,
                        current.serverIdHex,
                        signedSecret,
                        oneTimeSecret,
                        oneTimePublic,
                        pqSignedSecret,
                        pqOneTimeSecret,
                        pqOneTimePublic,
                        envelope,
                        nowMs().toULong(),
                        existingState,
                        peerCapabilitiesForSession(
                            bundleIsV2 = bundleIsV2,
                            headerConfidential = true,
                            rekey = false,
                        ),
                    )
                } else {
                    acceptSession(
                        id,
                        bundleBytes,
                        current.serverIdHex,
                        signedSecret,
                        oneTimeSecret,
                        oneTimePublic,
                        pqSignedSecret,
                        pqOneTimeSecret,
                        pqOneTimePublic,
                        envelope,
                        nowMs().toULong(),
                        existingState,
                    )
                }
            } finally {
                existingState?.wipe()
            }
            sessions[info.senderIdHex]?.close()
            sessions[info.senderIdHex] = session
            if (info.headerConfidential) {
                current = current.copy(serverHeaderConfidentiality = true)
            }
            if (bundleIsV2) {
                current = current.copy(serverPqxdh = true)
            }
            if (!blocked) {
                val existingContact = current.contactFor(info.senderIdHex)
                val avatar = resolveAvatarLocked(
                    client,
                    info.senderIdHex,
                    info.senderAvatarId,
                    info.senderAvatarHash,
                    existingContact,
                )
                upsertContactLocked(
                    info.senderIdHex,
                    info.senderDisplayName ?: existingContact?.displayName ?: "Syna user",
                    runCatching { synaIdHuman(info.senderIdHex) }.getOrDefault(info.senderIdHex),
                    info.senderSigningPublic?.toBase64Url(),
                    avatar.id,
                    avatar.hash,
                    avatar.path,
                    info.senderProfileVersion?.toLong() ?: existingContact?.profileVersion ?: 0,
                    visible = true,
                )
            }
            var updated = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
            if (info.usesOneTimePrekey) {
                updated = updated.copy(
                    prekeys = updated.prekeys?.copy(
                        oneTimePrekeyId = null,
                        oneTimePrekeySecret = null,
                        oneTimePrekeyPublic = "",
                    ),
                )
            }
            if (usesPqOpk) {
                updated = updated.copy(
                    prekeys = updated.prekeys?.let { material ->
                        material.copy(
                            pqOneTimePrekeys = material.pqOneTimePrekeys
                                .filterNot { it.id == pqPrekeyId },
                        )
                    },
                )
            }
            current = updated
            persistLocked()
            publishLocked()
            if (BuildConfig.DEBUG) Log.d(TAG, "Accepted init from ${info.senderIdHex}")
            if (info.usesOneTimePrekey || usesPqOpk) {
                try {
                    ensurePrekeysLocked(client, id)
                } catch (failure: Exception) {
                    syncError = "New prekeys could not be uploaded: ${displayError(failure)}"
                }
            }
        } finally {
            bundleBytes.wipe()
            signedSecret.wipe()
            oneTimeSecret?.wipe()
            oneTimePublic?.wipe()
            pqSignedSecret?.wipe()
            pqOneTimeSecret?.wipe()
            pqOneTimePublic?.wipe()
        }
    }

    /**
     * Accepts an explicit rekey SESSION_INIT (PQ-07).
     *
     * The marker is authenticated by the envelope AAD and the core accept path
     * validates it together with the `session-rekey` capability. A suite-2
     * session is never downgraded to classic. A duplicate init (same session
     * ID, or a replayed/stale init) is idempotent and ignored; the old session
     * is torn down and zeroized only after the new one is accepted.
     */
    private suspend fun acceptRekeyInitLocked(
        client: SynaApi,
        id: LocalIdentity,
        envelope: ByteArray,
        info: com.syna.core.EnvelopeInfo,
        prekeys: StoredPrekeys,
        blocked: Boolean,
    ) {
        val peerIdHex = info.senderIdHex
        val existing = sessions[peerIdHex]
        if (existing == null) {
            // A rekey marker is not a fresh init: without the session it
            // replaces there is nothing to authenticate it against.
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "Ignored rekey init without an existing session from $peerIdHex")
            }
            return
        }
        val decision = rekeyAcceptDecision(
            isRekey = info.rekey,
            peerSupportsRekey = peerSupportsSessionRekey(SESSION_REKEY_CAPABILITY),
            existingSuite = existing.suite().toInt(),
            initSuite = info.suite.toInt(),
            existingSessionIdHex = existing.sessionIdHex(),
            incomingSessionIdHex = info.sessionIdHex,
        )
        when (decision) {
            RekeyAcceptDecision.ACCEPT -> Unit
            RekeyAcceptDecision.IGNORE_DUPLICATE,
            RekeyAcceptDecision.NOT_A_REKEY,
            -> return
            RekeyAcceptDecision.REJECT_NOT_NEGOTIATED,
            RekeyAcceptDecision.REJECT_DOWNGRADE,
            -> {
                error = null
                notice = SESSION_READ_ONLY_WARNING
                publishLocked()
                return
            }
        }
        if (!initReplacementAllowed(existing.headerConfidentiality(), info.headerConfidential)) {
            error = null
            notice = HEADER_CONFIDENTIALITY_DOWNGRADE_WARNING
            publishLocked()
            return
        }
        val bundleBytes = activePrekeyBundleBytes(prekeys)
        val bundleIsV2 = info.suite.toInt() == SESSION_SUITE_HYBRID
        val signedSecret = prekeys.signedPrekeySecret.base64UrlBytes()
        val oneTimeSecret = if (info.usesOneTimePrekey) {
            prekeys.oneTimePrekeySecret?.base64UrlBytes()
                ?: throw IllegalStateException(
                    "The one-time prekey for this session refresh was already used.",
                )
        } else {
            null
        }
        val pqPrekeyId = info.pqPrekeyId?.toLong()
        val usesPqOpk = pqPrekeyId != null && isPqOneTimePrekeyId(pqPrekeyId)
        val pqSignedSecret = if (bundleIsV2) {
            prekeys.pqSignedPrekeySecret.base64UrlBytes()
        } else {
            null
        }
        val oneTimePublic = if (info.usesOneTimePrekey) {
            prekeys.oneTimePrekeyPublic.takeIf { it.isNotBlank() }?.base64UrlBytes()
        } else {
            null
        }
        val pqOneTimePublic = if (usesPqOpk) {
            prekeys.pqOneTimePrekeys.firstOrNull { it.id == pqPrekeyId }?.public
                ?.takeIf { it.isNotBlank() }
                ?.base64UrlBytes()
        } else {
            null
        }
        val pqOneTimeSecret = if (usesPqOpk) {
            prekeys.pqOneTimePrekeys.firstOrNull { it.id == pqPrekeyId }?.secret?.base64UrlBytes()
                ?: throw IllegalStateException(
                    "The PQ one-time prekey for this session refresh was already used.",
                )
        } else {
            null
        }
        val capabilities = peerCapabilitiesForSession(
            bundleIsV2 = bundleIsV2,
            headerConfidential = info.headerConfidential,
            rekey = true,
        )
        val existingState = existing.stateBytes()
        try {
            val session = try {
                if (info.headerConfidential) {
                    acceptRekeySessionV2(
                        id,
                        bundleBytes,
                        current.serverIdHex,
                        signedSecret,
                        oneTimeSecret,
                        oneTimePublic,
                        pqSignedSecret,
                        pqOneTimeSecret,
                        pqOneTimePublic,
                        envelope,
                        nowMs().toULong(),
                        existingState,
                        capabilities,
                    )
                } else {
                    acceptRekeySession(
                        id,
                        bundleBytes,
                        current.serverIdHex,
                        signedSecret,
                        oneTimeSecret,
                        oneTimePublic,
                        pqSignedSecret,
                        pqOneTimeSecret,
                        pqOneTimePublic,
                        envelope,
                        nowMs().toULong(),
                        existingState,
                        capabilities,
                    )
                }
            } finally {
                existingState.wipe()
                signedSecret.wipe()
                oneTimeSecret?.wipe()
                oneTimePublic?.wipe()
                pqSignedSecret?.wipe()
                pqOneTimeSecret?.wipe()
                pqOneTimePublic?.wipe()
            }
            existing.close()
            sessions[peerIdHex] = session
            if (info.headerConfidential) {
                current = current.copy(serverHeaderConfidentiality = true)
            }
            if (bundleIsV2) {
                current = current.copy(serverPqxdh = true)
            }
            if (!blocked) {
                val existingContact = current.contactFor(peerIdHex)
                val avatar = resolveAvatarLocked(
                    client,
                    peerIdHex,
                    info.senderAvatarId,
                    info.senderAvatarHash,
                    existingContact,
                )
                upsertContactLocked(
                    peerIdHex,
                    info.senderDisplayName ?: existingContact?.displayName ?: "Syna user",
                    runCatching { synaIdHuman(peerIdHex) }.getOrDefault(peerIdHex),
                    info.senderSigningPublic?.toBase64Url(),
                    avatar.id,
                    avatar.hash,
                    avatar.path,
                    info.senderProfileVersion?.toLong() ?: existingContact?.profileVersion ?: 0,
                    visible = true,
                )
            }
            var updated = current.copy(sessions = upsertSessionLocked(peerIdHex, session))
            if (info.usesOneTimePrekey) {
                updated = updated.copy(
                    prekeys = updated.prekeys?.copy(
                        oneTimePrekeyId = null,
                        oneTimePrekeySecret = null,
                        oneTimePrekeyPublic = "",
                    ),
                )
            }
            if (usesPqOpk) {
                updated = updated.copy(
                    prekeys = updated.prekeys?.let { material ->
                        material.copy(
                            pqOneTimePrekeys = material.pqOneTimePrekeys
                                .filterNot { it.id == pqPrekeyId },
                        )
                    },
                )
            }
            current = updated
            persistLocked()
            notice = SESSION_REKEY_NOTICE
            error = null
            publishLocked()
            if (BuildConfig.DEBUG) Log.d(TAG, "Accepted rekey init from $peerIdHex")
            if (info.usesOneTimePrekey || usesPqOpk) {
                try {
                    ensurePrekeysLocked(client, id)
                } catch (failure: Exception) {
                    syncError = "New prekeys could not be uploaded: ${displayError(failure)}"
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: FfiException) {
            when (failure) {
                is FfiException.InitReplay,
                is FfiException.StaleInit,
                -> {
                    // A duplicate or older rekey init is idempotent: the active
                    // session already reflects it, or a newer one does.
                    if (BuildConfig.DEBUG) {
                        Log.d(TAG, "Ignored duplicate rekey init from $peerIdHex")
                    }
                }
                is FfiException.DowngradeRejected,
                is FfiException.RekeyNotNegotiated,
                is FfiException.RekeyMarkerMissing,
                -> {
                    error = null
                    notice = SESSION_READ_ONLY_WARNING
                    publishLocked()
                }
                else -> throw failure
            }
        } finally {
            signedSecret.wipe()
            oneTimeSecret?.wipe()
        }
    }

    /**
     * Applies a received reaction to a known, unexpired local message. Returns
     * false when the target is unknown or the reaction is invalid, in which case
     * the control body is silently ignored.
     */
    private fun applyIncomingReactionLocked(
        chatIdHex: String,
        senderIdHex: String,
        targetRef: String,
        emoji: String,
    ): Boolean {
        if (!isValidReactionTarget(targetRef) || !isValidReactionEmoji(emoji)) return false
        val message = current.messages.firstOrNull {
            it.peerIdHex == chatIdHex && it.reactionTargetRef() == targetRef
        } ?: return false
        if (message.isExpired()) return false
        val existing = current.reactionsByMessage[targetRef].orEmpty()
        val updated = toggleReactionForSender(existing, senderIdHex, emoji)
        current = current.copy(
            reactionsByMessage = if (updated.isEmpty()) {
                current.reactionsByMessage - targetRef
            } else {
                current.reactionsByMessage + (targetRef to updated)
            },
        )
        return true
    }

    /**
     * Applies a received edit to a known, unexpired text message authored by the
     * editing sender. Returns false when the target is unknown, expired, not a
     * text message, or not owned by the sender, in which case the control body
     * is silently ignored. Editing never appends a row or changes read state.
     */
    private fun applyIncomingEditLocked(
        chatIdHex: String,
        senderIdHex: String,
        targetRef: String,
        newText: String,
    ): Boolean {
        if (!isValidReactionTarget(targetRef) || !isValidEditText(newText)) return false
        val message = current.messages.firstOrNull {
            it.peerIdHex == chatIdHex && it.reactionTargetRef() == targetRef
        } ?: return false
        if (message.isExpired() || message.kind != "text" || message.attachment != null) {
            return false
        }
        val authoredBySender = if (message.groupIdHex != null) {
            message.senderIdHex?.equals(senderIdHex, ignoreCase = true) == true
        } else {
            !message.outgoing
        }
        if (!authoredBySender) return false
        val editedAt = nowMs()
        current = current.copy(
            messages = current.messages.map {
                if (it.id == message.id) it.copy(text = newText, editedAt = editedAt) else it
            },
        )
        return true
    }

    private suspend fun processRatchetLocked(
        client: SynaApi,
        id: LocalIdentity,
        envelope: ByteArray,
        info: com.syna.core.EnvelopeInfo,
    ) {
        val session = sessions[info.senderIdHex]
            ?: throw IllegalStateException("No active session for this sender.")
        if (BuildConfig.DEBUG) Log.d(TAG, "Decrypting ratchet from ${info.senderIdHex} id=${info.messageIdHex}")
        val plaintext = if (info.headerConfidential) {
            session.decryptV2(id, envelope)
        } else {
            session.decrypt(envelope)
        }
        val decoded = runCatching {
            decodeMessageBodyForSender(plaintext, info.senderIdHex)
        }.getOrNull()
        if (decoded == null) {
            // A canonical body that this build cannot validate (for example a
            // newer control kind or an unknown reaction emoji) is dropped as a
            // control message instead of being shown as legacy raw text.
            if (runCatching { messageBodyKind(plaintext) }.getOrNull() != null) {
                plaintext.wipe()
                current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
                persistLocked()
                publishLocked()
                return
            }
        }
        if (decoded != null && decoded.kind == "reaction") {
            applyIncomingReactionLocked(
                chatIdHex = info.senderIdHex,
                senderIdHex = info.senderIdHex,
                targetRef = decoded.reactionTarget.orEmpty(),
                emoji = decoded.reactionEmoji.orEmpty(),
            )
            plaintext.wipe()
            current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
            persistLocked()
            publishLocked()
            return
        }
        if (decoded != null && decoded.kind == "edit") {
            applyIncomingEditLocked(
                chatIdHex = info.senderIdHex,
                senderIdHex = info.senderIdHex,
                targetRef = decoded.editTarget.orEmpty(),
                newText = decoded.editText.orEmpty(),
            )
            plaintext.wipe()
            current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
            persistLocked()
            publishLocked()
            return
        }
        if (current.contactFor(info.senderIdHex)?.hidden == true) {
            current = current.copy(
                contacts = current.contacts.map {
                    if (it.synaIdHex == info.senderIdHex) it.copy(hidden = false) else it
                },
            )
        }
        val text: String
        val kind: String
        val attachment: MessageAttachment?
        val replySenderIdHex: String?
        val replyPreview: String?
        if (decoded != null && decoded.kind == "profile") {
            val doc = decoded.profileDoc
                ?: throw IllegalStateException("Profile update missing identity document.")
            val peer = verifyPeerIdentityDoc(doc)
            if (peer.synaIdHex != info.senderIdHex) {
                throw IllegalStateException("Profile update sender mismatch.")
            }
            val existingContact = current.contactFor(peer.synaIdHex)
            val version = peer.profileVersion.toLong()
            if (existingContact != null && version < existingContact.profileVersion) {
                if (BuildConfig.DEBUG) {
                    Log.w(
                        TAG,
                        "Ignoring rolled-back profile v$version " +
                            "(have v${existingContact.profileVersion})",
                    )
                }
                current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
                persistLocked()
                publishLocked()
                return
            }
            val avatar = resolveAvatarLocked(
                client,
                peer.synaIdHex,
                peer.avatarId,
                peer.avatarHash,
                existingContact,
            )
            upsertContactLocked(
                peer.synaIdHex,
                peer.displayName,
                peer.synaIdHuman,
                peer.signingPublic.toBase64Url(),
                avatar.id,
                avatar.hash,
                avatar.path,
                version,
                pqSignatures = peer.pqSignatures,
                visible = true,
            )
            current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
            persistLocked()
            publishLocked()
            return
        }
        if (decoded != null) {
            text = decoded.text.orEmpty()
            kind = decoded.kind
            replySenderIdHex = decoded.replySenderIdHex
            replyPreview = decoded.replyPreview
            attachment = decoded.attachment?.let { body ->
                MessageAttachment(
                    blobId = body.blobId.toHex(),
                    key = body.key.toBase64Url(),
                    noncePrefix = body.noncePrefix.toBase64Url(),
                    plaintextSize = body.plaintextSize.toLong(),
                    ciphertextSize = body.ciphertextSize.toLong(),
                    sha256 = body.plaintextSha256.toHex(),
                    mime = body.mime,
                    fileName = body.fileName,
                    durationMs = body.durationMs?.toLong(),
                    downloadState = "pending",
                )
            }
        } else {
            text = decodeText(plaintext)
            kind = "text"
            attachment = null
            replySenderIdHex = null
            replyPreview = null
        }
        plaintext.wipe()
        require(text.length <= MAX_MESSAGE_CHARS) { "Incoming message is too long." }
        if (current.messages.none { it.id == info.messageIdHex }) {
            val receivedAt = nowMs()
            val burnMs = decoded?.burnAfterReadMs?.toLong() ?: 0
            val openedNow = foreground && !backgroundSyncing && activeChatPeer == info.senderIdHex
            val message = ChatMessage(
                id = info.messageIdHex,
                peerIdHex = info.senderIdHex,
                outgoing = false,
                text = text,
                timestamp = receivedAt,
                status = MessageStatus.RECEIVED,
                read = openedNow,
                kind = kind,
                attachment = attachment,
                protocolId = info.messageIdHex,
                // Burn starts only when the bubble is actually visible; TTL
                // still starts at send.
                expiresAt = decoded?.expiresInMs?.toLong()
                    ?.takeIf { it > 0 }
                    ?.let { receivedAt + it } ?: 0,
                burnAfterReadMs = burnMs,
                replyToSenderIdHex = replySenderIdHex,
                replyToPreview = replyPreview,
            )
            current = current.copy(
                messages = appendMessageLocked(message),
                sessions = upsertSessionLocked(info.senderIdHex, session),
            )
            persistLocked()
            publishLocked()
            if (BuildConfig.DEBUG) Log.d(TAG, "Stored incoming message from ${info.senderIdHex}")
        } else {
            current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
            persistLocked()
        }
    }

    private suspend fun syncGroupsLocked(
        client: SynaApi,
        id: LocalIdentity,
        force: Boolean = false,
    ) {
        val now = nowMs()
        if (!force && now - lastGroupSync < GROUP_SYNC_INTERVAL_MS) return
        val summaries = client.listGroups(current.token)
        val remoteIds = summaries.map { it.groupId }.toSet()
        val removed = current.groups.filterNot { it.groupIdHex in remoteIds || it.left }
        if (removed.isNotEmpty()) {
            val removedIds = removed.map { it.groupIdHex }.toSet()
            current = current.copy(
                groups = current.groups.filter { it.groupIdHex in remoteIds || it.left },
                groupEventsByGroup = current.groupEventsByGroup - removedIds,
                pendingMlsSends = current.pendingMlsSends.filterNot {
                    it.groupIdHex in removedIds
                },
            )
            groupEventFailures.keys.removeAll { key ->
                key.substringBefore(':') in removedIds
            }
            for (group in removed.filter { it.mlsEnabled }) {
                runCatching {
                    val gid = group.groupIdHex.hexToBytes()
                    try {
                        mls?.forgetGroup(gid)
                    } finally {
                        gid.wipe()
                    }
                }
            }
            persistMlsStateLocked()
            publishLocked()
        }
        for (summary in summaries) {
            val existing = current.groupFor(summary.groupId)
            if (BuildConfig.DEBUG) {
                Log.d(
                    TAG,
                    "Group ${summary.groupId} remote rev=${summary.revision} local rev=${existing?.revision}",
                )
            }
            if (!force && existing != null && existing.revision >= summary.revision) continue
            val response = client.getGroup(summary.groupId, current.token)
            if (BuildConfig.DEBUG) {
                Log.d(
                    TAG,
                    "Group ${summary.groupId} state event=${response.event != null} actor=${response.eventActor}",
                )
            }
            val stateBytes = response.state.base64UrlBytes()
            try {
                val info = try {
                    verifyGroupStateForSyncLocked(client, stateBytes)
                } catch (ownerFailure: Exception) {
                    if (BuildConfig.DEBUG) {
                        Log.d(TAG, "Owner verify failed: ${displayError(ownerFailure)}", ownerFailure)
                    }
                    val eventBytes = response.event?.base64UrlBytes() ?: throw ownerFailure
                    val actorHex = response.eventActor ?: throw ownerFailure
                    try {
                        val actorPublic = response.eventActorPublic
                            ?.takeIf { it.length == 64 }
                            ?.let { runCatching { it.hexToBytes() }.getOrNull() }
                            ?: current.contactFor(actorHex)?.signingPublic
                                ?.takeIf { it.isNotBlank() }
                                ?.let { runCatching { it.base64UrlBytes() }.getOrNull() }
                            ?: runCatching {
                                val bundle = client.fetchBundle(actorHex, current.token)
                                try {
                                    verifyPeerPrekeyBundle(
                                        bundle,
                                        current.serverIdHex,
                                        nowMs().toULong(),
                                    ).signingPublic
                                } finally {
                                    bundle.wipe()
                                }
                            }.getOrNull()
                            ?: throw ownerFailure
                        try {
                            val actorKey = actorPublic.takeIf { it.size == 32 }
                                ?: throw ownerFailure
                            if (existing == null) {
                                // New-group bootstrap requires the complete
                                // create-to-current signed event chain and an
                                // authenticated owner from the full invite
                                // link. Admin-signed first-sync state is not
                                // accepted.
                                verifyGroupBootstrapChainLocked(
                                    client = client,
                                    groupIdHex = summary.groupId,
                                    stateBytes = stateBytes,
                                )
                            } else {
                                val previous = existing.state.base64UrlBytes()
                                try {
                                    var leaveInfo: GroupInfo? = null
                                    try {
                                        leaveInfo = verifyGroupLeaveUpdate(
                                            previousState = previous,
                                            state = stateBytes,
                                            event = eventBytes,
                                            actorPublic = actorKey,
                                        )
                                    } catch (failure: Exception) {
                                        if (failure is CancellationException) throw failure
                                    }
                                    var adminInfo: GroupInfo? = null
                                    if (leaveInfo == null) {
                                        try {
                                            adminInfo = verifyGroupAdminUpdate(
                                                previousState = previous,
                                                state = stateBytes,
                                                event = eventBytes,
                                                adminPublic = actorKey,
                                            )
                                        } catch (failure: Exception) {
                                            if (failure is CancellationException) throw failure
                                        }
                                    }
                                    leaveInfo ?: adminInfo ?: verifyGroupTransferUpdate(
                                        previousState = previous,
                                        state = stateBytes,
                                        event = eventBytes,
                                        previousOwnerPublic = actorKey,
                                    )
                                } finally {
                                    previous.wipe()
                                }
                            }
                        } finally {
                            actorPublic.wipe()
                        }
                    } finally {
                        eventBytes.wipe()
                    }
                }
                val effectiveInfo = info
                val effectiveState = stateBytes
                val avatarPath = resolveGroupAvatarLocked(
                    client,
                    effectiveInfo,
                    current.groupFor(effectiveInfo.groupIdHex),
                )
                upsertGroupLocked(effectiveInfo, effectiveState, avatarPath)
                applyGroupConsistencyLocked(
                    groupIdHex = summary.groupId,
                    advertised = summary.latestEventHash,
                    servedEvent = response.event,
                )
                maybeSendPeerCheckpointLocked(
                    client = client,
                    identity = id,
                    groupIdHex = effectiveInfo.groupIdHex,
                )
                if (effectiveInfo.ownerIdHex.equals(id.synaIdHex())) {
                    runCatching { reconcileMlsMembershipLocked(client, id, effectiveInfo.groupIdHex) }
                        .onFailure {
                            if (BuildConfig.DEBUG) {
                                Log.w(TAG, "MLS membership reconcile failed", it)
                            }
                        }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A relay-supplied state that does not verify is never written.
                // Keep the last locally verified state and tell the user; an
                // owner can run the explicit verified-repair action when the
                // transition was a legitimate leave/ownership transfer.
                if (failure is IllegalStateException || failure is FfiException) {
                    error = "A group's membership could not be verified. " +
                        "Syna kept its last verified state; nothing was changed."
                    syncError = error
                    publishLocked()
                }
                if (BuildConfig.DEBUG) {
                    Log.w(
                        TAG,
                        "Group state verification failed: ${failure.javaClass.simpleName}",
                    )
                }
            } finally {
                stateBytes.wipe()
            }
        }
        for (summary in summaries) {
            if (current.groupFor(summary.groupId)?.left != false) continue
            runCatching { syncGroupEventHistoryLocked(client, summary.groupId) }
                .onFailure {
                    // History is metadata; a relay or parse failure must never
                    // break group chat or invent placeholder events.
                    if (BuildConfig.DEBUG) {
                        Log.w(TAG, "Group event history sync failed", it)
                    }
                }
        }
        for (group in current.groups.toList()) {
            if (group.left) continue
            runCatching {
                syncMlsMessagesLocked(
                    client,
                    id,
                    group.groupIdHex,
                    releaseStateLock = false,
                )
            }
                .onFailure {
                    if (BuildConfig.DEBUG) {
                        Log.w(TAG, "MLS sync failed", it)
                    }
                }
        }
        lastGroupSync = now
    }

    /**
     * User-triggered, fully verified repair after a legitimate ownership
     * transfer or a member leave.
     *
     * The relay is never trusted on its own: the locally stored preceding state
     * must verify under its owner key, the returned event must prove
     * `successor == previous + leave/transfer`, and the local identity must be
     * the successor's owner. Only then are the already-verified membership
     * bytes re-signed with an owner no-op event. If any check fails the method
     * throws and local state is unchanged.
     */
    suspend fun repairOwnedGroupFromVerifiedTransition(groupIdHex: String): String =
        mutex.withLock {
            val id = identity ?: throw IllegalStateException("Create your identity first.")
            val client = api ?: throw IllegalStateException("Connect to a server first.")
            val existing = current.groupFor(groupIdHex)
                ?: throw IllegalStateException("Unknown group.")
            if (!existing.ownerIdHex.equals(id.synaIdHex(), ignoreCase = true)) {
                throw IllegalStateException(
                    "Only the current group owner can repair this membership state.",
                )
            }
            val response = client.getGroup(groupIdHex, current.token)
            val previous = existing.state.base64UrlBytes()
            val stateBytes = response.state.base64UrlBytes()
            val eventHex = response.event
                ?: runCatching { previous.wipe() }.let {
                    stateBytes.wipe()
                    throw IllegalStateException(
                        "The relay did not provide a signed ownership change to verify.",
                    )
                }
            val eventBytes = eventHex.base64UrlBytes()
            val actorHex = response.eventActor
                ?: runCatching {
                    previous.wipe()
                    stateBytes.wipe()
                    eventBytes.wipe()
                }.let {
                    throw IllegalStateException(
                        "The relay did not authenticate the ownership change.",
                    )
                }
            val actorPublic = try {
                response.eventActorPublic
                    ?.takeIf { it.length == 64 }
                    ?.let { runCatching { it.hexToBytes() }.getOrNull() }
                    ?: current.contactFor(actorHex)?.signingPublic
                        ?.takeIf { it.isNotBlank() }
                        ?.let { runCatching { it.base64UrlBytes() }.getOrNull() }
                    ?: runCatching {
                        val bundle = client.fetchBundle(actorHex, current.token)
                        try {
                            verifyPeerPrekeyBundle(
                                bundle,
                                current.serverIdHex,
                                nowMs().toULong(),
                            ).signingPublic
                        } finally {
                            bundle.wipe()
                        }
                    }.getOrNull()
                    ?: throw IllegalStateException("The ownership change signer is unknown.")
            } catch (failure: Exception) {
                previous.wipe()
                stateBytes.wipe()
                eventBytes.wipe()
                throw failure
            }
            val localPublic = id.signingPublic()
            try {
                val verified = try {
                    verifyGroupLeaveUpdate(
                        previousState = previous,
                        state = stateBytes,
                        event = eventBytes,
                        actorPublic = actorPublic,
                    )
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    verifyGroupTransferUpdate(
                        previousState = previous,
                        state = stateBytes,
                        event = eventBytes,
                        previousOwnerPublic = actorPublic,
                    )
                }
                if (!verified.ownerIdHex.equals(id.synaIdHex(), ignoreCase = true)) {
                    throw IllegalStateException(
                        "The verified transition does not leave this identity as owner.",
                    )
                }
                val candidates = listOf(localPublic, actorPublic)
                    .distinctBy { it.toHex() }
                var repaired: com.syna.core.GroupUpdate? = null
                var lastFailure: Exception? = null
                for (previousOwnerPublic in candidates) {
                    val attempt = runCatching {
                        repairOwnedGroupState(
                            id,
                            previous,
                            stateBytes,
                            eventBytes,
                            previousOwnerPublic,
                            actorPublic,
                            nowMs().toULong(),
                        )
                    }
                    val update = attempt.getOrNull()
                    if (update != null) {
                        repaired = update
                        break
                    }
                    lastFailure = attempt.exceptionOrNull() as? Exception
                }
                val update = repaired ?: throw IllegalStateException(
                    "The ownership transition could not be verified. Nothing was changed.",
                    lastFailure,
                )
                try {
                    client.updateGroup(groupIdHex, update.state, update.event, current.token)
                    upsertGroupLocked(update.info, update.state)
                    error = null
                    syncError = null
                    notice = "Group membership was re-verified and re-signed by you."
                    persistLocked()
                    publishLocked()
                } finally {
                    update.state.wipe()
                    update.event.wipe()
                }
                return@withLock "Group state repaired from a verified transition."
            } finally {
                previous.wipe()
                stateBytes.wipe()
                eventBytes.wipe()
                actorPublic.wipe()
                localPublic.wipe()
            }
        }

    /**
     * Fetches the complete signed membership-event history from the
     * owner-signed `create` event and verifies the whole chain against the
     * locally trusted current signed state before storing any metadata.
     *
     * Per-event decoding remains a fast path for building the display model,
     * but no event is persisted or rendered unless the create-to-current chain
     * passed the core verifier. History that fails chain verification is
     * removed instead of being shown. A relay/network failure never breaks
     * group messages or clears an already verified history.
     */
    private suspend fun syncGroupEventHistoryLocked(
        client: SynaApi,
        groupIdHex: String,
    ) {
        val group = current.groupFor(groupIdHex) ?: return
        if (group.left) return
        val chain = mutableListOf<GroupChainEventFfi>()
        val records = mutableListOf<GroupEventDto>()
        var after = 0L
        var latest = 0L
        var pages = 0
        try {
            while (pages < MAX_GROUP_EVENT_PAGES_PER_SYNC) {
                val page = client.fetchGroupEventHistory(
                    groupIdHex = groupIdHex,
                    afterSeq = after,
                    limit = GROUP_EVENT_PAGE_LIMIT,
                    token = current.token,
                )
                latest = maxOf(latest, page.latestEventSeq)
                if (page.events.isEmpty()) break
                var advanced = false
                for (dto in page.events.sortedBy { it.eventSeq }) {
                    if (dto.eventSeq <= after) continue
                    if (dto.eventSeq <= 0 || dto.eventSeq != after + 1) {
                        recordGroupEventFailure(
                            groupIdHex,
                            dto.eventSeq,
                            IllegalStateException("group event history is not contiguous"),
                        )
                        return
                    }
                    val eventBytes = try {
                        dto.event.base64UrlBytes()
                    } catch (failure: Exception) {
                        recordGroupEventFailure(groupIdHex, dto.eventSeq, failure)
                        return
                    }
                    val publicBytes = try {
                        dto.eventActorPublic.base64UrlBytes()
                    } catch (failure: Exception) {
                        eventBytes.wipe()
                        recordGroupEventFailure(groupIdHex, dto.eventSeq, failure)
                        return
                    }
                    chain += GroupChainEventFfi(
                        eventSeq = dto.eventSeq.toULong(),
                        event = eventBytes,
                        actorPublic = publicBytes,
                    )
                    records += dto
                    after = dto.eventSeq
                    advanced = true
                }
                pages += 1
                // A short page can still be followed by more events because
                // the relay enforces a byte budget per page.
                if (!groupEventPageHasMore(
                        fetched = page.events.size,
                        cursorAdvanced = advanced,
                        latestEventSeq = page.latestEventSeq,
                        afterSeq = after,
                    )
                ) {
                    break
                }
            }
            if (chain.isEmpty() || latest <= 0 || after < latest) {
                recordGroupEventFailure(
                    groupIdHex,
                    latest.coerceAtLeast(1),
                    IllegalStateException("group event history is incomplete"),
                )
                return
            }
            val stateBytes = group.state.base64UrlBytes()
            val chainInfo = try {
                verifyGroupEventChain(groupIdHex, chain, stateBytes)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                recordGroupEventFailure(groupIdHex, latest, failure)
                clearUnverifiedGroupEventHistoryLocked(groupIdHex)
                return
            } finally {
                stateBytes.wipe()
            }
            if (chainInfo.groupIdHex != groupIdHex ||
                chainInfo.epoch.toLong() != group.epoch ||
                chainInfo.revision.toLong() != group.revision ||
                chainInfo.membershipHashHex != group.membershipHashHex
            ) {
                recordGroupEventFailure(
                    groupIdHex,
                    latest,
                    IllegalStateException("event chain does not match the trusted group state"),
                )
                clearUnverifiedGroupEventHistoryLocked(groupIdHex)
                return
            }
            val verified = mutableListOf<GroupSystemEvent>()
            for ((index, dto) in records.withIndex()) {
                val entry = chain[index]
                try {
                    val info = decodeGroupEventInfo(
                        eventSeq = dto.eventSeq.toULong(),
                        createdAt = dto.createdAt.coerceAtLeast(0).toULong(),
                        event = entry.event,
                        groupIdHex = groupIdHex,
                        eventActor = dto.eventActor,
                        eventActorPublic = entry.actorPublic,
                    )
                    val mapped = groupSystemEventFromInfo(info)
                    if (mapped == null ||
                        info.groupIdHex != groupIdHex ||
                        info.eventSeq != dto.eventSeq.toULong()
                    ) {
                        recordGroupEventFailure(
                            groupIdHex,
                            dto.eventSeq,
                            IllegalStateException("event group or sequence mismatch"),
                        )
                        return
                    }
                    verified += mapped
                    groupEventFailures.remove("$groupIdHex:${dto.eventSeq}")
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    recordGroupEventFailure(groupIdHex, dto.eventSeq, failure)
                    return
                }
            }
            if (verified.isEmpty()) return
            // The full chain was verified from `create`, so replace the retained
            // list instead of merging with events stored by an older, weaker
            // verifier. This also removes a replayed event that an earlier build
            // may have accepted at a new sequence.
            val existing = current.groupEventsByGroup[groupIdHex].orEmpty()
            val chainVerified = mergeGroupSystemEvents(emptyList(), verified)
            if (chainVerified == existing) return
            current = current.copy(
                groupEventsByGroup = current.groupEventsByGroup + (groupIdHex to chainVerified),
            )
            persistLocked()
            publishLocked()
            if (BuildConfig.DEBUG) {
                Log.d(
                    TAG,
                    "Stored ${chainVerified.size} chain-verified group events for $groupIdHex",
                )
            }
        } finally {
            for (entry in chain) {
                entry.event.wipe()
                entry.actorPublic.wipe()
            }
        }
    }

    private fun clearUnverifiedGroupEventHistoryLocked(groupIdHex: String) {
        if (!current.groupEventsByGroup.containsKey(groupIdHex)) return
        current = current.copy(groupEventsByGroup = current.groupEventsByGroup - groupIdHex)
        groupEventFailures.keys.removeAll { key -> key.substringBefore(':') == groupIdHex }
        persistLocked()
        publishLocked()
        if (BuildConfig.DEBUG) {
            Log.w(TAG, "Cleared chain-unverified group event history for $groupIdHex")
        }
    }

    private fun recordGroupEventFailure(
        groupIdHex: String,
        eventSeq: Long,
        failure: Throwable,
    ) {
        val key = "$groupIdHex:$eventSeq"
        val attempts = (groupEventFailures[key] ?: 0) + 1
        groupEventFailures[key] = attempts
        if (BuildConfig.DEBUG) {
            Log.w(
                TAG,
                "Group event $eventSeq rejected ($attempts): ${failure.javaClass.simpleName}",
            )
        }
        if (attempts == GROUP_EVENT_FAILURE_ALERT_THRESHOLD) {
            error = "Some group activity could not be verified and was skipped."
            publishLocked()
        }
    }

    private suspend fun reconcileMlsMembershipLocked(
        client: SynaApi,
        id: LocalIdentity,
        groupIdHex: String,
    ) {
        val group = current.groupFor(groupIdHex) ?: return
        if (!group.mlsEnabled || group.left || group.ownerIdHex != id.synaIdHex()) return
        val handle = mls ?: return
        handle.selectGroup(groupIdHex.hexToBytes())
        val signedMembers = group.members.map { it.synaIdHex }.toSet()
        val mlsMembers = handle.members().map { it.toHex() }.toSet()
        val stale = mlsMembers - signedMembers - id.synaIdHex()
        if (stale.isEmpty()) return
        val commit = handle.removeMembers(id, stale.map { it.hexToBytes() })
        try {
            val epoch = handle.epoch().toLong()
            val result = client.sendGroupMlsMessage(
                groupIdHex = groupIdHex,
                ciphertext = commit.commit,
                epoch = epoch,
                kind = "commit",
                messageId = secureRandomBytes(16).toHex(),
                token = current.token,
            )
            current = current.copy(
                groups = current.groups.map {
                    if (it.groupIdHex == groupIdHex) {
                        it.copy(mlsEpoch = epoch, mlsLastSeq = maxOf(it.mlsLastSeq, result.seq))
                    } else {
                        it
                    }
                },
            )
            persistMlsStateLocked()
        } finally {
            commit.commit.wipe()
        }
    }

    private suspend fun syncMlsMessagesLocked(
        client: SynaApi,
        id: LocalIdentity,
        groupIdHex: String,
        /**
         * True only from the top-level active poll. The group-summary sync
         * calls this while it is already merging a multi-group response and
         * must keep the state mutex for the whole operation.
         */
        releaseStateLock: Boolean = true,
    ) {
        val group = current.groupFor(groupIdHex) ?: return
        val messages = fetchMlsMessagesForSync(
            client = client,
            groupIdHex = groupIdHex,
            afterSeq = group.mlsLastSeq,
            releaseStateLock = releaseStateLock,
        ) ?: return
        applyMlsMessagesLocked(client, id, groupIdHex, messages)
    }

    /**
     * Reads one group's MLS page, optionally without holding [mutex].
     *
     * The response is processed against the then-current group state under the
     * mutex. If the server, identity, or API instance changed while the request
     * was in flight, the page is dropped instead of being decrypted against
     * another server's MLS handle.
     */
    private suspend fun fetchMlsMessagesForSync(
        client: SynaApi,
        groupIdHex: String,
        afterSeq: Long,
        releaseStateLock: Boolean,
    ): List<GroupMessageDto>? {
        val identityId = identity?.synaIdHex().orEmpty()
        val serverId = current.serverIdHex
        val mayReleaseStateLock = releaseStateLock && pollFetchScopeIsCurrent(
            expectedServerId = serverId,
            expectedIdentityId = identityId,
            expectedApi = client,
            currentServerId = current.serverIdHex,
            currentIdentityId = identityId,
            currentApi = api,
            activeServerId = current.activeServerId,
            backgroundSyncing = backgroundSyncing,
        )
        if (!mayReleaseStateLock) {
            return client.fetchGroupMlsMessages(
                groupIdHex = groupIdHex,
                afterSeq = afterSeq,
                token = current.token,
            )
        }
        val token = current.token
        mutex.unlock()
        val messages = try {
            client.fetchGroupMlsMessages(
                groupIdHex = groupIdHex,
                afterSeq = afterSeq,
                token = token,
            )
        } finally {
            withContext(NonCancellable) { mutex.lock() }
        }
        return messages.takeIf {
            pollFetchScopeIsCurrent(
                expectedServerId = serverId,
                expectedIdentityId = identityId,
                expectedApi = client,
                currentServerId = current.serverIdHex,
                currentIdentityId = identity?.synaIdHex().orEmpty(),
                currentApi = api,
                activeServerId = current.activeServerId,
                backgroundSyncing = backgroundSyncing,
            )
        }
    }

    private suspend fun applyMlsMessagesLocked(
        client: SynaApi,
        id: LocalIdentity,
        groupIdHex: String,
        messages: List<GroupMessageDto>,
    ) {
        val group = current.groupFor(groupIdHex) ?: return
        val handle = mls ?: return
        if (messages.isEmpty()) {
            if (!group.mlsChecked) {
                current = current.copy(
                    groups = current.groups.map {
                        if (it.groupIdHex == groupIdHex) it.copy(mlsChecked = true) else it
                    },
                )
                persistLocked()
            }
            return
        }
        var lastSeq = group.mlsLastSeq
        var mlsEnabled = group.mlsEnabled
        var epoch = group.mlsEpoch
        var changed = false
        if (!mlsEnabled) {
            val welcome = messages.lastOrNull {
                it.kind == "welcome" && it.recipientId == id.synaIdHex()
            } ?: return
            val welcomeBytes = welcome.ciphertext.base64UrlBytes()
            try {
                val gid = groupIdHex.hexToBytes()
                if (handle.groups().any { it.contentEquals(gid) }) {
                    handle.forgetGroup(gid)
                }
                handle.joinFromWelcome(id, welcomeBytes, groupIdHex.hexToBytes())
                mlsEnabled = true
                epoch = handle.epoch().toLong()
                lastSeq = welcome.seq
                changed = true
            } finally {
                welcomeBytes.wipe()
            }
        }
        // Commit effects are checked against the verified signed owner,
        // admins, and roster. The relay only labels messages; MLS credentials
        // and the signed membership policy are enforced in Rust.
        val policyOwner = group.ownerIdHex.hexToBytes()
        val policyAdmins = group.members
            .filter { GroupPermissions.normalizeRole(it.role) == GroupPermissions.ADMIN }
            .map { it.synaIdHex.hexToBytes() }
        val policyMembers = (listOf(group.ownerIdHex) + group.members.map { it.synaIdHex })
            .distinctBy { it.lowercase() }
            .map { it.hexToBytes() }
        for (message in messages.sortedBy { it.seq }.filter { it.seq > lastSeq }) {
            val bytes = message.ciphertext.base64UrlBytes()
            try {
                when (message.kind) {
                    "welcome" -> Unit
                    "application" -> {
                        if (!mlsEnabled) {
                            lastSeq = message.seq
                            continue
                        }
                        val processed = handle.processMessageForGroupWithPolicy(
                            groupIdHex.hexToBytes(),
                            bytes,
                            policyOwner,
                            policyAdmins,
                            policyMembers,
                        )
                        val plaintext = processed.application
                        if (plaintext != null) {
                            val mlsSender = processed.sender?.toHex()
                                ?: throw IllegalStateException(
                                    "MLS application message has no member sender.",
                                )
                            if (!isMlsSenderInSignedRoster(
                                    senderIdHex = mlsSender,
                                    ownerIdHex = group.ownerIdHex,
                                    members = group.members,
                                )
                            ) {
                                throw IllegalStateException(
                                    "MLS application sender is not in the signed group membership.",
                                )
                            }
                            try {
                                val decoded = runCatching {
                                    decodeMessageBodyForSender(plaintext, mlsSender)
                                }.getOrNull()
                                if (decoded == null &&
                                    runCatching { messageBodyKind(plaintext) }.getOrNull() == null
                                ) {
                                    throw IllegalStateException(
                                        "Unsupported group message body.",
                                    )
                                }
                                if (decoded?.kind == "checkpoint") {
                                    applyPeerCheckpointLocked(
                                        client = client,
                                        groupIdHex = groupIdHex,
                                        senderIdHex = mlsSender,
                                        plaintext = plaintext,
                                    )
                                } else if (decoded?.kind == "reaction") {
                                    if (applyIncomingReactionLocked(
                                            chatIdHex = groupIdHex,
                                            senderIdHex = mlsSender,
                                            targetRef = decoded.reactionTarget.orEmpty(),
                                            emoji = decoded.reactionEmoji.orEmpty(),
                                        )
                                    ) {
                                        changed = true
                                    }
                                } else if (decoded?.kind == "edit") {
                                    if (applyIncomingEditLocked(
                                            chatIdHex = groupIdHex,
                                            senderIdHex = mlsSender,
                                            targetRef = decoded.editTarget.orEmpty(),
                                            newText = decoded.editText.orEmpty(),
                                        )
                                    ) {
                                        changed = true
                                    }
                                } else if (decoded != null && decoded.kind != "profile") {
                                    val text = decoded.text.orEmpty()
                                    val attachment = decoded.attachment?.let { body ->
                                        MessageAttachment(
                                            blobId = body.blobId.toHex(),
                                            key = body.key.toBase64Url(),
                                            noncePrefix = body.noncePrefix.toBase64Url(),
                                            plaintextSize = body.plaintextSize.toLong(),
                                            ciphertextSize = body.ciphertextSize.toLong(),
                                            sha256 = body.plaintextSha256.toHex(),
                                            mime = body.mime,
                                            fileName = body.fileName,
                                            durationMs = body.durationMs?.toLong(),
                                            downloadState = "pending",
                                        )
                                    }
                                    val burnMs = decoded.burnAfterReadMs?.toLong()
                                        ?.takeIf { it > 0 } ?: 0
                                    val receivedAt = nowMs()
                                    val msgId = "mls:$groupIdHex:${message.seq}"
                                    if (current.messages.none { it.id == msgId }) {
                                        val incoming = ChatMessage(
                                            id = msgId,
                                            peerIdHex = groupIdHex,
                                            outgoing = false,
                                            text = text,
                                            timestamp = receivedAt,
                                            status = MessageStatus.RECEIVED,
                                            read = !backgroundSyncing && activeChatPeer == groupIdHex,
                                            kind = decoded.kind,
                                            attachment = attachment,
                                            groupIdHex = groupIdHex,
                                            senderIdHex = mlsSender,
                                            serverSeq = message.seq,
                                            expiresAt = decoded.expiresInMs?.toLong()
                                                ?.takeIf { it > 0 }
                                                ?.let { receivedAt + it } ?: 0,
                                            burnAfterReadMs = burnMs,
                                            replyToSenderIdHex = decoded.replySenderIdHex,
                                            replyToPreview = decoded.replyPreview,
                                        )
                                        current = current.copy(
                                            messages = appendMessageLocked(incoming),
                                        )
                                        changed = true
                                    }
                                }
                            } finally {
                                plaintext.wipe()
                            }
                        }
                        if (processed.epochAdvanced) {
                            epoch = handle.epoch().toLong()
                            changed = true
                        }
                    }
                    else -> {
                        if (mlsEnabled) {
                            val processed = handle.processMessageForGroupWithPolicy(
                                groupIdHex.hexToBytes(),
                                bytes,
                                policyOwner,
                                policyAdmins,
                                policyMembers,
                            )
                            if (processed.epochAdvanced) {
                                epoch = handle.epoch().toLong()
                                changed = true
                            }
                        }
                    }
                }
                mlsMessageFailures.remove("$groupIdHex:${message.seq}")
                lastSeq = message.seq
            } catch (failure: Exception) {
                val key = "$groupIdHex:${message.seq}"
                val attempts = (mlsMessageFailures[key] ?: 0) + 1
                mlsMessageFailures[key] = attempts
                if (BuildConfig.DEBUG) {
                    Log.w(
                        TAG,
                        "MLS message ${message.seq} rejected ($attempts): " +
                            failure.javaClass.simpleName,
                    )
                }
                if (attempts >= 3) {
                    // Do not let one poison message wedge the whole group's
                    // message stream forever. The owner can re-add/resync.
                    lastSeq = message.seq
                    mlsMessageFailures.remove(key)
                    error = "A group message could not be processed and was skipped."
                    changed = true
                    continue
                }
                break
            } finally {
                bytes.wipe()
            }
        }
        policyAdmins.forEach { it.wipe() }
        policyMembers.forEach { it.wipe() }
        policyOwner.wipe()
        current = current.copy(
            groups = current.groups.map {
                if (it.groupIdHex == groupIdHex) {
                    it.copy(
                        mlsEnabled = mlsEnabled,
                        mlsEpoch = epoch,
                        mlsLastSeq = lastSeq,
                        mlsChecked = true,
                    )
                } else {
                    it
                }
            },
            mlsState = captureMlsStateLocked(),
        )
        persistLocked()
        if (changed) publishLocked()
    }

    /**
     * Accepts a new group only after verifying the complete signed event chain
     * from the owner-signed `create` event to the relay's current state.
     *
     * The expected owner comes from a full invite link and its signing key is
     * authenticated through a verified prekey bundle. A bare invite code has no
     * authenticated owner, so bootstrap fails closed until the user opens a
     * full link. Relay-pruned or incomplete history also fails closed.
     */
    private suspend fun verifyGroupBootstrapChainLocked(
        client: SynaApi,
        groupIdHex: String,
        stateBytes: ByteArray,
    ): GroupInfo {
        val expectedOwnerId = current.trustedGroupOwnerIds.entries
            .firstOrNull { it.key.equals(groupIdHex, ignoreCase = true) }
            ?.value
            ?: throw IllegalStateException(
                "Group owner is not authenticated. Open the full invite link before " +
                    "accepting this group.",
            )
        val ownerBundle = client.fetchBundle(expectedOwnerId, current.token)
        val ownerPeer = try {
            verifyPeerPrekeyBundle(ownerBundle, current.serverIdHex, nowMs().toULong())
        } finally {
            ownerBundle.wipe()
        }
        if (!ownerPeer.synaIdHex.equals(expectedOwnerId, ignoreCase = true)) {
            ownerPeer.signingPublic.wipe()
            throw IllegalStateException("Group owner identity does not match the invite.")
        }
        val ownerPublic = ownerPeer.signingPublic
        if (ownerPublic.size != 32) {
            ownerPublic.wipe()
            throw IllegalStateException("Group owner signing key is invalid.")
        }
        val events = mutableListOf<GroupChainEventFfi>()
        var after = 0L
        var latest = 0L
        var pages = 0
        try {
            while (pages < MAX_GROUP_EVENT_PAGES_PER_SYNC) {
                val page = client.fetchGroupEventHistory(
                    groupIdHex = groupIdHex,
                    afterSeq = after,
                    limit = GROUP_EVENT_PAGE_LIMIT,
                    token = current.token,
                )
                latest = page.latestEventSeq
                if (page.events.isEmpty()) break
                for (dto in page.events.sortedBy { it.eventSeq }) {
                    if (dto.eventSeq <= after) continue
                    if (dto.eventSeq != after + 1) {
                        throw IllegalStateException("Group event history is not contiguous.")
                    }
                    val eventBytes = dto.event.base64UrlBytes()
                    val actorBytes = try {
                        dto.eventActorPublic.base64UrlBytes()
                    } catch (failure: Exception) {
                        eventBytes.wipe()
                        throw failure
                    }
                    events += GroupChainEventFfi(
                        eventSeq = dto.eventSeq.toULong(),
                        event = eventBytes,
                        actorPublic = actorBytes,
                    )
                    after = dto.eventSeq
                }
                pages += 1
                if (after >= latest) break
            }
            if (events.isEmpty() || latest <= 0 || after < latest) {
                throw IllegalStateException("Group event history is incomplete.")
            }
            val info = verifyGroupBootstrapChain(
                groupIdHex = groupIdHex,
                expectedOwnerIdHex = expectedOwnerId,
                expectedOwnerPublic = ownerPublic,
                events = events,
                state = stateBytes,
            )
            upsertContactLocked(
                ownerPeer.synaIdHex,
                ownerPeer.displayName,
                ownerPeer.synaIdHuman,
                ownerPeer.signingPublic.toBase64Url(),
                pqSignatures = ownerPeer.pqSignatures,
                identityDocument = ownerPeer.identityDocument,
            )
            persistLocked()
            return info
        } finally {
            events.forEach {
                it.event.wipe()
                it.actorPublic.wipe()
            }
            ownerPublic.wipe()
        }
    }

    private suspend fun verifyGroupStateForSyncLocked(
        client: SynaApi,
        stateBytes: ByteArray,
    ): GroupInfo {
        runCatching { verifyGroupStateAgainstKnownKeys(stateBytes) }.getOrNull()?.let { return it }
        val ownerId = groupStateOwnerId(stateBytes)
        val bundle = client.fetchBundle(ownerId, current.token)
        return try {
            val peer = verifyPeerPrekeyBundle(bundle, current.serverIdHex, nowMs().toULong())
            val info = verifyGroupState(stateBytes, peer.signingPublic)
            upsertContactLocked(
                peer.synaIdHex,
                peer.displayName,
                peer.synaIdHuman,
                peer.signingPublic.toBase64Url(),
                pqSignatures = peer.pqSignatures,
                identityDocument = peer.identityDocument,
            )
            persistLocked()
            info
        } finally {
            bundle.wipe()
        }
    }

    private fun verifyGroupStateAgainstKnownKeys(stateBytes: ByteArray): GroupInfo {
        val candidates = buildList {
            identity?.let { add(it.signingPublic()) }
            current.contacts.filter { it.signingPublic.isNotBlank() }.forEach {
                runCatching { it.signingPublic.base64UrlBytes() }.getOrNull()?.let(::add)
            }
        }
        for (candidate in candidates) {
            val info = runCatching {
                verifyGroupState(stateBytes, candidate)
            }.getOrNull()
            if (info != null) return info
        }
        throw IllegalStateException(
            "Group membership could not be verified. The owner key is not in Contacts.",
        )
    }

    private fun upsertGroupLocked(
        info: GroupInfo,
        state: ByteArray,
        avatarPath: String? = null,
    ) {
        if (current.trustedGroupOwnerIds.containsKey(info.groupIdHex)) {
            current = current.copy(
                trustedGroupOwnerIds = current.trustedGroupOwnerIds - info.groupIdHex,
            )
        }
        val members = info.members.map {
            GroupMemberRecord(it.synaIdHex, it.role, it.joinedAt.toLong())
        }
        val encodedState = state.toBase64Url()
        val existing = current.groupFor(info.groupIdHex)
        if (existing != null &&
            info.revision.toLong() <= existing.revision &&
            encodedState != existing.state
        ) {
            return
        }
        val selfId = identity?.synaIdHex()
        if (members.isEmpty()) {
            // A sole owner's self-leave produces the terminal zero-member state.
            // Keep the conversation as read-only history with no owner/members.
            current = current.copy(
                groups = current.groups.map {
                    if (it.groupIdHex == info.groupIdHex) {
                        it.copy(
                            epoch = info.epoch.toLong(),
                            revision = info.revision.toLong(),
                            membershipHashHex = info.membershipHashHex,
                            ownerIdHex = "",
                            members = emptyList(),
                            state = encodedState,
                            updatedAt = info.updatedAt.toLong(),
                            left = true,
                        )
                    } else {
                        it
                    }
                },
            )
            return
        }
        if (selfId != null && members.none { it.synaIdHex == selfId }) {
            // Keep the conversation as read-only history instead of silently
            // deleting it when the owner removes this identity.
            current = current.copy(
                groups = current.groups.map {
                    if (it.groupIdHex == info.groupIdHex) {
                        it.copy(members = emptyList(), left = true, updatedAt = nowMs())
                    } else {
                        it
                    }
                },
            )
            notice = "You were removed from ${existing?.name ?: info.name}."
            return
        }
        val avatarId = info.avatarIdHex.orEmpty()
        val avatarHash = info.avatarHashHex.orEmpty()
        val resolvedAvatarPath = when {
            avatarHash.isBlank() -> ""
            existing != null && existing.avatarHash == avatarHash &&
                existing.avatarPath.isNotBlank() && File(existing.avatarPath).isFile ->
                existing.avatarPath
            else -> avatarPath.orEmpty()
        }
        val group = StoredGroup(
            groupIdHex = info.groupIdHex,
            name = info.name,
            epoch = info.epoch.toLong(),
            revision = info.revision.toLong(),
            membershipHashHex = info.membershipHashHex,
            ownerIdHex = info.ownerIdHex.orEmpty(),
            members = members,
            state = encodedState,
            updatedAt = info.updatedAt.toLong(),
            avatarId = avatarId,
            avatarHash = avatarHash,
            avatarPath = resolvedAvatarPath,
            left = false,
            mlsEnabled = existing?.mlsEnabled ?: false,
            mlsEpoch = existing?.mlsEpoch ?: 0,
            mlsLastSeq = existing?.mlsLastSeq ?: 0,
            mlsChecked = existing?.mlsChecked ?: false,
        )
        current = current.copy(
            groups = (current.groups.filterNot { it.groupIdHex == group.groupIdHex } + group)
                .sortedBy { it.name.lowercase() },
        )
    }

    private suspend fun processGroupRatchetLocked(
        client: SynaApi,
        id: LocalIdentity,
        envelope: ByteArray,
        info: com.syna.core.EnvelopeInfo,
    ) {
        val groupId = info.groupIdHex
            ?: throw IllegalStateException("Missing group routing information.")
        var group = current.groupFor(groupId)
        if (group == null) {
            syncGroupsLocked(client, id, force = true)
            group = current.groupFor(groupId)
                ?: throw IllegalStateException("Group is not in the local mirror.")
        }
        if (group.membershipHashHex != info.membershipHashHex) {
            syncGroupsLocked(client, id, force = true)
            group = current.groupFor(groupId)
                ?: throw IllegalStateException("Group is not in the local mirror.")
            if (group.membershipHashHex != info.membershipHashHex) {
                throw IllegalStateException("Group membership changed; refusing the message.")
            }
        }
        if (info.groupEpoch != group.epoch.toULong()) {
            throw IllegalStateException("Group epoch changed; refusing the message.")
        }
        if (!group.hasMember(info.senderIdHex)) {
            throw IllegalStateException("Group sender is not a current member.")
        }
        val session = sessions[info.senderIdHex]
            ?: throw IllegalStateException("No active session for this group sender.")
        val plaintext = if (info.headerConfidential) {
            // A legacy pairwise group message from a peer whose 1:1 session is
            // v2 still carries its group fields inside the sealed header.
            session.decryptV2(id, envelope)
        } else {
            session.decrypt(envelope)
        }
        val decoded = runCatching {
            decodeMessageBodyForSender(plaintext, info.senderIdHex)
        }.getOrNull()
        if (decoded == null) {
            if (runCatching { messageBodyKind(plaintext) }.getOrNull() != null) {
                // A canonical body this build cannot interpret is a control
                // message; never surface its bytes as chat text.
                plaintext.wipe()
                current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
                persistLocked()
                publishLocked()
                return
            }
            throw IllegalStateException("Legacy raw text is not accepted in groups.")
        }
        if (decoded.kind == "reaction" || decoded.kind == "edit") {
            // Reactions target MLS sequence references; legacy pairwise groups
            // have no stable per-message sequence, so ignore the control body.
            plaintext.wipe()
            current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
            persistLocked()
            publishLocked()
            return
        }
        val text = decoded.text.orEmpty()
        val kind = decoded.kind
        if (decoded.burnAfterReadMs != null) {
            throw IllegalStateException("Burn-after-reading is not supported for legacy pairwise groups.")
        }
        val attachment = decoded.attachment?.let { body ->
            MessageAttachment(
                blobId = body.blobId.toHex(),
                key = body.key.toBase64Url(),
                noncePrefix = body.noncePrefix.toBase64Url(),
                plaintextSize = body.plaintextSize.toLong(),
                ciphertextSize = body.ciphertextSize.toLong(),
                sha256 = body.plaintextSha256.toHex(),
                mime = body.mime,
                fileName = body.fileName,
                durationMs = body.durationMs?.toLong(),
                downloadState = "pending",
            )
        }
        plaintext.wipe()
        if (current.messages.none { it.id == info.messageIdHex }) {
            val message = ChatMessage(
                id = info.messageIdHex,
                peerIdHex = groupId,
                outgoing = false,
                text = text,
                timestamp = nowMs(),
                status = MessageStatus.RECEIVED,
                read = !backgroundSyncing && activeChatPeer == groupId,
                kind = kind,
                attachment = attachment,
                groupIdHex = groupId,
                senderIdHex = info.senderIdHex,
                expiresAt = decoded.expiresInMs?.toLong()?.takeIf { it > 0 }
                    ?.let { nowMs() + it } ?: 0,
                replyToSenderIdHex = decoded.replySenderIdHex,
                replyToPreview = decoded.replyPreview,
            )
            current = current.copy(
                messages = appendMessageLocked(message),
                sessions = upsertSessionLocked(info.senderIdHex, session),
            )
            persistLocked()
            publishLocked()
        } else {
            current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
            persistLocked()
        }
    }

    private fun processTypingLocked(
        id: LocalIdentity,
        envelope: ByteArray,
        info: com.syna.core.EnvelopeInfo,
    ) {
        val session = sessions[info.senderIdHex] ?: return
        runCatching {
            if (info.headerConfidential) {
                session.decryptV2(id, envelope)
            } else {
                session.decrypt(envelope)
            }
        }.getOrNull() ?: return
        typingPeers[info.senderIdHex] = nowMs() + TYPING_VISIBLE_MS
        current = current.copy(sessions = upsertSessionLocked(info.senderIdHex, session))
        persistLocked()
        publishLocked()
        val peer = info.senderIdHex
        scope.launch {
            delay(TYPING_VISIBLE_MS + 200)
            mutex.withLock {
                val until = typingPeers[peer] ?: return@withLock
                if (until <= nowMs()) {
                    typingPeers.remove(peer)
                    publishLocked()
                }
            }
        }
    }

    private fun processReceiptLocked(
        id: LocalIdentity,
        envelope: ByteArray,
        info: com.syna.core.EnvelopeInfo,
    ) {
        val session = sessions[info.senderIdHex]
            ?: throw IllegalStateException("No active session for this receipt.")
        val ids = if (info.headerConfidential) {
            session.decryptReceiptV2(id, envelope)
        } else {
            session.decryptReceipt(envelope)
        }
            .map { it.toHex() }
            .toSet()
        if (ids.isNotEmpty()) {
            current = current.copy(
                messages = current.messages.map { message ->
                    if (message.outgoing &&
                        message.peerIdHex == info.senderIdHex &&
                        message.protocolId in ids &&
                        message.status != MessageStatus.FAILED &&
                        message.status != MessageStatus.CANCELLED
                    ) {
                        message.copy(
                            status = MessageStatus.SEEN,
                            expiresAt = if (message.burnAfterReadMs > 0 && message.expiresAt == 0L) {
                                nowMs() + message.burnAfterReadMs
                            } else {
                                message.expiresAt
                            },
                        )
                    } else {
                        message
                    }
                },
                sessions = upsertSessionLocked(info.senderIdHex, session),
            )
            persistLocked()
            publishLocked()
        }
    }

    private fun sessionRecord(
        peerIdHex: String,
        session: RatchetSession,
    ): SessionRecord {
        val bytes = session.stateBytes()
        return try {
            SessionRecord(
                peerIdHex = peerIdHex,
                sessionIdHex = session.sessionIdHex(),
                state = bytes.toBase64Url(),
                updatedAt = nowMs(),
                suite = session.suite().toInt(),
            )
        } finally {
            bytes.wipe()
        }
    }

    private fun upsertSessionRecord(
        records: List<SessionRecord>,
        peerIdHex: String,
        session: RatchetSession,
    ): List<SessionRecord> =
        records.filterNot { it.peerIdHex == peerIdHex } + sessionRecord(peerIdHex, session)

    /**
     * Stores an exact session snapshot returned by `prepareEncrypt` without
     * re-serializing the live session object.
     */
    private fun upsertSessionStateLocked(
        peerIdHex: String,
        session: RatchetSession,
        stateBytes: ByteArray,
    ): List<SessionRecord> {
        val record = SessionRecord(
            peerIdHex = peerIdHex,
            sessionIdHex = session.sessionIdHex(),
            state = stateBytes.toBase64Url(),
            updatedAt = nowMs(),
        )
        return current.sessions.filterNot { it.peerIdHex == peerIdHex } + record
    }

    private fun upsertSessionLocked(
        peerIdHex: String,
        session: RatchetSession,
    ): List<SessionRecord> = upsertSessionRecord(current.sessions, peerIdHex, session)

    /**
     * Verifies a peer's prekey bundle with PQ-04 dual signatures.
     *
     * Rust always verifies both signatures when the bundle is v2; this wrapper
     * adds the sticky per-peer check so a peer that already showed a composite
     * artifact can never silently fall back to v1.
     */
    private fun verifyPeerPrekeyBundle(
        bundle: ByteArray,
        serverIdHex: String,
        now: ULong,
    ): PeerInfo {
        val peer = verifyPrekeyBundleV2(bundle, serverIdHex, now, false)
        val previous = current.contactFor(peer.synaIdHex)?.pqSignatures == true
        if (pqDowngradeDetected(previous, peer.pqSignatures)) {
            throw IllegalStateException(
                "A peer that used PQ signatures sent a v1 prekey bundle.",
            )
        }
        return peer
    }

    /** Verifies a signed identity document with the sticky peer upgrade. */
    private fun verifyPeerIdentityDoc(document: ByteArray): PeerInfo {
        val peer = verifyIdentityDocV2(document, false)
        val previous = current.contactFor(peer.synaIdHex)?.pqSignatures == true
        if (pqDowngradeDetected(previous, peer.pqSignatures)) {
            throw IllegalStateException(
                "A peer that used PQ signatures sent a v1 identity document.",
            )
        }
        return peer
    }

    /**
     * Verifies the relay's own signed profile.
     *
     * Once this relay showed a v2 profile, a v1 one is refused. A preview of a
     * different server does not advance the active relay's sticky state.
     */
    private fun verifyRelayProfile(
        profileBytes: ByteArray,
        serverPub: ByteArray,
        trackSticky: Boolean = true,
        requirePq: Boolean = current.serverPqSignatures,
    ): ServerProfileInfo {
        val required = requirePq
        val info = verifyServerProfileV2(profileBytes, serverPub, required)
        if (trackSticky) {
            current = current.copy(
                serverPqSignatures = nextPqUpgraded(required, info.pqSignatures),
            )
        }
        return info
    }

    /**
     * Verifies the relay's signed hello, dual-signed when negotiated.
     *
     * Both signatures are checked whenever the relay sends ML-DSA-65 material;
     * a relay that advertised `pq-signatures` but answered with a v1 hello is a
     * downgrade. The Rust transport gets the same capability offer, so the
     * pinned fast path negotiates identically to OkHttp.
     */
    private fun verifyRelayHello(
        info: ServerInfoDto,
        actualFingerprint: String,
        signature: ByteArray,
        clientChallengeHex: String?,
        trackSticky: Boolean = true,
    ) {
        // The sticky flag is per relay: a different server identity starts in
        // compatibility mode, even while another server on this device is v2.
        val sameServer = current.serverIdHex.isNotBlank() &&
            current.serverIdHex.equals(info.serverId, ignoreCase = true)
        val decision = choosePqVerification(
            info.capabilities,
            previouslyUpgraded = sameServer && current.serverPqSignatures,
        )
        val upgraded = verifyRelayHelloCore(
            info = info,
            actualFingerprint = actualFingerprint,
            signature = signature,
            clientChallengeHex = clientChallengeHex,
            requirePqSignatures = decision.requirePqSignatures,
        )
        if (trackSticky && sameServer) {
            current = current.copy(
                serverPqSignatures = nextPqUpgraded(current.serverPqSignatures, upgraded),
            )
        }
    }

    /**
     * Refuses new traffic while a contact's pin is in a warning state and the
     * user has not compared the new safety number (PRO-06).
     */
    private fun requireContactTrusted(peerIdHex: String) {
        val contact = current.contactFor(peerIdHex) ?: return
        if (!contact.verified && contact.pinWarning.isNotBlank()) {
            throw IllegalStateException(
                "This contact's identity changed (${contact.pinWarning}). " +
                    "Compare the new safety number in Chat Info before continuing.",
            )
        }
    }

    private fun upsertContactLocked(
        peerIdHex: String,
        displayName: String,
        human: String,
        signingPublic: String? = null,
        avatarId: String = "",
        avatarHash: String = "",
        avatarPath: String = "",
        profileVersion: Long = 0,
        visible: Boolean? = null,
        pqSignatures: Boolean = false,
        identityDocument: ByteArray? = null,
    ) {
        val existing = current.contacts.firstOrNull { it.synaIdHex == peerIdHex }
        if (existing != null && profileVersion < existing.profileVersion) {
            if (visible == true && existing.hidden) {
                current = current.copy(
                    contacts = current.contacts.map {
                        if (it.synaIdHex == peerIdHex) it.copy(hidden = false) else it
                    },
                )
            }
            return
        }
        val hidden = visible?.let { !it } ?: existing?.hidden ?: false
        val newSigning = signingPublic?.takeIf { it.isNotBlank() }
        val pinnedDocument = existing?.pinnedIdentityDocument
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { it.base64UrlBytes() }.getOrNull() }
        val pinResult = identityDocument?.let { document ->
            runCatching {
                advanceIdentityPin(
                    pinnedDocument = pinnedDocument,
                    newDocument = document,
                    requirePqSignatures = existing?.pqSignatures == true || pqSignatures,
                )
            }.getOrNull()
        }
        val pinWarning = if (pinResult != null && !pinResult.accepted) {
            pinResult.outcome
        } else {
            existing?.pinWarning.orEmpty()
        }
        val nextPinnedDocument = when {
            pinResult?.accepted == true && identityDocument != null ->
                identityDocument.toBase64Url()
            else -> existing?.pinnedIdentityDocument.orEmpty()
        }
        val nextPendingDocument =
            if (pinResult != null && !pinResult.accepted && identityDocument != null) {
                identityDocument.toBase64Url()
            } else {
                existing?.pinPendingDocument.orEmpty()
            }
        val keyChanged = pinWarning.isNotBlank() || (
            newSigning != null &&
                existing?.signingPublic?.isNotBlank() == true &&
                existing.signingPublic != newSigning
            )
        val contact = if (existing == null) {
            Contact(
                synaIdHex = peerIdHex,
                synaIdHuman = human,
                displayName = displayName,
                addedAt = nowMs(),
                signingPublic = newSigning.orEmpty(),
                avatarId = avatarId,
                avatarHash = avatarHash,
                avatarPath = avatarPath,
                profileVersion = profileVersion,
                hidden = hidden,
                pqSignatures = pqSignatures,
                pinnedIdentityDocument = nextPinnedDocument,
                pinPendingDocument = nextPendingDocument,
                pinWarning = pinWarning,
            )
        } else {
            existing.copy(
                displayName = displayName,
                synaIdHuman = human,
                signingPublic = newSigning ?: existing.signingPublic,
                verified = if (keyChanged) false else existing.verified,
                keyChangedAt = if (keyChanged) nowMs() else existing.keyChangedAt,
                avatarId = avatarId,
                avatarHash = avatarHash,
                avatarPath = avatarPath,
                profileVersion = profileVersion,
                hidden = hidden,
                pqSignatures = existing.pqSignatures || pqSignatures,
                pinnedIdentityDocument = nextPinnedDocument,
                pinPendingDocument = nextPendingDocument,
                pinWarning = pinWarning,
            )
        }
        current = current.copy(
            contacts = (current.contacts.filterNot { it.synaIdHex == peerIdHex } + contact)
                .sortedBy { it.displayName.lowercase() },
        )
    }

    suspend fun setContactVerified(peerIdHex: String, verified: Boolean) = mutex.withLock {
        current = current.copy(
            contacts = current.contacts.map {
                if (it.synaIdHex != peerIdHex) {
                    it
                } else if (verified) {
                    // The user compared the new safety number: adopt the
                    // document that triggered the warning, then clear it.
                    val promoted = it.pinPendingDocument
                        .takeIf { pending -> pending.isNotBlank() }
                        ?: it.pinnedIdentityDocument
                    it.copy(
                        verified = true,
                        keyChangedAt = 0,
                        pinWarning = "",
                        pinnedIdentityDocument = promoted,
                        pinPendingDocument = "",
                    )
                } else {
                    it.copy(verified = false)
                }
            },
        )
        persistLocked()
        publishLocked()
    }

    /** The bundle bytes to use for this device: v2 when published, else v1. */
    private fun activePrekeyBundleBytes(prekeys: StoredPrekeys): ByteArray =
        (prekeys.bundleV2.ifBlank { prekeys.bundle }).base64UrlBytes()

    private fun materialToStored(material: com.syna.core.PreKeyMaterial, now: Long): StoredPrekeys {
        val signed = material.signedPrekeySecret
        val oneTime = material.oneTimePrekeySecret
        val oneTimePublic = material.oneTimePrekeyPublic
        val stored = StoredPrekeys(
            bundle = material.bundle.toBase64Url(),
            signedPrekeyId = material.signedPrekeyId.toLong(),
            signedPrekeySecret = signed.toBase64Url(),
            oneTimePrekeyId = material.oneTimePrekeyId?.toLong(),
            oneTimePrekeySecret = oneTime?.toBase64Url(),
            oneTimePrekeyPublic = oneTimePublic?.toBase64Url().orEmpty(),
            createdAt = now,
            expiresAt = now + PREKEY_TTL_MS,
        )
        signed.wipe()
        oneTime?.wipe()
        oneTimePublic?.wipe()
        return stored
    }

    /**
     * Converts freshly generated v2 material into the at-rest record.
     *
     * The v1 [StoredPrekeys.bundle] stays empty: a device that published v2 is
     * never silently served or re-uploaded as v1. Every secret buffer is wiped
     * after the base64url copies are made.
     */
    private fun materialV2ToStored(material: PreKeyMaterialV2, now: Long): StoredPrekeys {
        val signed = material.signedPrekeySecret
        val oneTime = material.oneTimePrekeySecret
        val oneTimePublic = material.oneTimePrekeyPublic
        val pqSigned = material.pqSignedPrekeySecret
        val stored = StoredPrekeys(
            bundle = "",
            signedPrekeyId = material.signedPrekeyId.toLong(),
            signedPrekeySecret = signed.toBase64Url(),
            oneTimePrekeyId = material.oneTimePrekeyId?.toLong(),
            oneTimePrekeySecret = oneTime?.toBase64Url(),
            oneTimePrekeyPublic = oneTimePublic?.toBase64Url().orEmpty(),
            createdAt = now,
            expiresAt = now + PREKEY_TTL_MS,
            bundleV2 = material.bundle.toBase64Url(),
            pqSignedPrekeyId = material.pqSignedPrekeyId.toLong(),
            pqSignedPrekeySecret = pqSigned.toBase64Url(),
            pqOneTimePrekeys = material.pqOneTimePrekeys.map {
                StoredPqOneTimePrekey(
                    id = it.id.toLong(),
                    secret = it.secret.toBase64Url(),
                    public = it.public.toBase64Url(),
                )
            },
        )
        material.bundle.wipe()
        signed.wipe()
        oneTime?.wipe()
        oneTimePublic?.wipe()
        pqSigned.wipe()
        material.pqOneTimePrekeys.forEach {
            it.secret.wipe()
            it.public.wipe()
        }
        return stored
    }

    private fun appendMessageLocked(message: ChatMessage): List<ChatMessage> =
        appendMessageLimited(
            messages = current.messages,
            message = message,
            pendingMessageIds = current.pendingSends.map { it.messageId }.toSet(),
            limit = MAX_MESSAGES,
        )

    /**
     * Drops a conversation draft as soon as the user sends text, an
     * attachment, or a voice message. A failed send still clears the
     * composer, matching the pre-draft behavior.
     */
    private fun clearDraftLocked(conversationId: String) {
        if (current.draftsByPeer[conversationId] == null) return
        current = current.copy(draftsByPeer = current.draftsByPeer - conversationId)
        persistLocked()
        publishLocked()
    }

    private suspend fun <T> withBusyLocked(
        label: String? = null,
        block: suspend () -> T,
    ): T {
        busy = true
        busyLabel = label
        publishLocked()
        return try {
            block()
        } finally {
            busy = false
            busyLabel = null
            publishLocked()
        }
    }

    private fun setBusyLabelLocked(label: String?) {
        busyLabel = label
        publishLocked()
    }

    /**
     * Drops reaction entries whose target message is no longer in local history
     * (deleted, cleared, expired, or evicted by the history cap).
     */
    private fun pruneReactionsLocked() {
        if (current.reactionsByMessage.isEmpty() && current.pendingReactions.isEmpty()) return
        val knownTargets = current.messages
            .asSequence()
            .mapNotNull { it.reactionTargetRef() }
            .toSet()
        val kept = current.reactionsByMessage.filterKeys { it in knownTargets }
        val keptPending = current.pendingReactions.filter { it.targetRef in knownTargets }
        if (kept.size != current.reactionsByMessage.size ||
            keptPending.size != current.pendingReactions.size
        ) {
            current = current.copy(
                reactionsByMessage = kept,
                pendingReactions = keptPending,
            )
        }
    }

    /**
     * Drops queued edits whose target was deleted, cleared, expired, evicted, or
     * belongs to another server's now-inactive state. Called on every persist,
     * so activating a different server prunes that server's stale queue too.
     */
    private fun prunePendingEditsLocked() {
        if (current.pendingEdits.isEmpty()) return
        val kept = prunePendingEdits(current.messages, current.pendingEdits)
        if (kept.size != current.pendingEdits.size) {
            current = current.copy(pendingEdits = kept)
        }
    }

    /**
     * Drops pinned ids whose message was deleted, cleared, expired, evicted by
     * the history cap, or is not a pinnable chat row. Called on every persist so
     * every removal path stays consistent without touching each call site.
     */
    private fun prunePinnedMessagesLocked() {
        if (current.pinnedMessageIdsByConversation.isEmpty()) return
        val pruned = current.prunePinnedMessages()
        if (pruned.pinnedMessageIdsByConversation != current.pinnedMessageIdsByConversation) {
            current = current.copy(
                pinnedMessageIdsByConversation = pruned.pinnedMessageIdsByConversation,
            )
        }
    }

    /**
     * Deletes a local encrypted attachment only when no other message or
     * resumable upload references it. A forwarded outgoing attachment shares
     * the sender's blob id, so deleting the original must not remove the copy
     * still used by the forwarded message.
     */
    private fun deleteLocalBlobIfUnreferencedLocked(
        blobId: String,
        serverId: String = current.serverIdHex,
        exceptMessageId: String? = null,
    ) {
        if (localBlobIsReferenced(current, blobId, serverId, exceptMessageId)) return
        localAttachments.delete(blobId, serverId)
    }

    private fun persistLocked() {
        pruneReactionsLocked()
        prunePinnedMessagesLocked()
        prunePendingEditsLocked()
        val activeMutes = current.mutedUntilByPeer.filterValues { it > nowMs() }
        if (activeMutes.size != current.mutedUntilByPeer.size) {
            current = current.copy(mutedUntilByPeer = activeMutes)
        }
        saveStateLocked(current)
    }

    /**
     * Persists [state] without touching the in-memory active state first.
     *
     * Address changes use this to stage the new address before swapping
     * `current`, `api`, or the polling loop. A failure leaves the old
     * connection and state untouched.
     */
    private fun saveStateLocked(state: PersistedState) {
        val serverId = state.serverIdHex
        val snapshots = when {
            serverId.isBlank() -> state.serverStates
            backgroundSyncing && !serverId.equals(state.activeServerId, ignoreCase = true) ->
                state.serverStates + (serverId to state.toServerState())
            serverId.equals(state.activeServerId, ignoreCase = true) ->
                state.serverStates.filterKeys {
                    !it.equals(state.activeServerId, ignoreCase = true) &&
                        !it.equals(serverId, ignoreCase = true)
                }
            else -> state.serverStates
        }
        try {
            store.save(if (snapshots === state.serverStates) state else state.copy(serverStates = snapshots))
            storeHealthy = true
        } catch (failure: Exception) {
            storeHealthy = false
            throw failure
        }
    }

    private fun publishLocked() {
        if (backgroundSyncing) return
        val phase = when {
            fatal != null -> Phase.FATAL
            current.identity == null || !current.onboardingComplete -> Phase.ONBOARDING
            else -> Phase.READY
        }
        localAttachments.setActiveServer(
            current.activeServerId.ifBlank { current.serverIdHex },
        )
        val identityObject = identity
        _snapshot.value = UiSnapshot(
            phase = phase,
            state = current,
            connected = connected,
            busy = busy,
            busyLabel = busyLabel,
            error = error,
            notice = notice,
            syncError = syncError,
            identityHex = identityObject?.synaIdHex().orEmpty(),
            identityHuman = identityObject?.synaIdHuman().orEmpty(),
            identityName = identityObject?.displayName() ?: current.identity?.displayName.orEmpty(),
            identitySigningPublic = identityObject?.signingPublic()?.toBase64Url().orEmpty(),
            identityAvatarPath = current.identity
                ?.avatarPath
                ?.takeIf { it.isNotBlank() && File(it).isFile }
                .orEmpty(),
            typingPeers = typingPeers.filterValues { it > nowMs() }.keys.toSet(),
            pinRotation = pinRotation,
            conversationPreviews = conversationPreviewCache
                .takeIf {
                    it.serverId == (current.serverIdHex.ifBlank { current.activeServerId })
                }
                ?.previews
                .orEmpty(),
        )
        scheduleConversationPreviewRefresh()
    }

    /**
     * Rebuilds the index-only chat-list previews off the mutex.
     *
     * The query reads blind-index columns and decrypts at most the newest row
     * per conversation. It is coalesced: a publish during the query keeps the
     * loop running until the previews match the latest message list, so a burst
     * of snapshots cannot leave a stale preview behind.
     */
    private fun scheduleConversationPreviewRefresh() {
        if (conversationPreviewRefreshRunning) return
        conversationPreviewRefreshRunning = true
        scope.launch {
            try {
                while (true) {
                    val started = _snapshot.value
                    val state = started.state
                    val serverId = state.serverIdHex.ifBlank { state.activeServerId }
                    val ids = buildSet {
                        state.visibleContacts().forEach { add(it.synaIdHex) }
                        state.groups.filterNot { it.left }.forEach { add(it.groupIdHex) }
                        state.messages.forEach { add(it.peerIdHex) }
                    }.filter { it.isNotBlank() }
                    val summaries = if (serverId.isBlank() || ids.isEmpty()) {
                        emptyList()
                    } else {
                        runCatching { store.conversationSummaries(serverId, ids) }
                            .getOrDefault(emptyList())
                    }
                    val previews = summaries.associateBy { it.conversationId }
                    conversationPreviewCache = ConversationPreviewCache(serverId, previews)
                    val latest = _snapshot.value
                    val latestServerId =
                        latest.state.serverIdHex.ifBlank { latest.state.activeServerId }
                    val settled = latestServerId == serverId &&
                        latest.state.messages === state.messages
                    if (settled) {
                        _snapshot.value = latest.copy(conversationPreviews = previews)
                        return@launch
                    }
                }
            } finally {
                conversationPreviewRefreshRunning = false
            }
        }
    }

    private fun publish() {
        publishLocked()
    }

    private fun displayError(failure: Throwable): String = when (failure) {
        is ApiException -> failure.displayMessage
        is TlsPinMismatchException ->
            "The server's TLS certificate changed. Review the new certificate " +
                "before reconnecting."
        is FfiException.HeaderConfidentialityNotNegotiated,
        is FfiException.EnvelopeVersionMismatch,
        -> HEADER_CONFIDENTIALITY_DOWNGRADE_WARNING
        is FfiException -> failure.message ?: "The secure core rejected that operation."
        is IllegalArgumentException -> failure.message ?: "Invalid input."
        is IllegalStateException -> failure.message ?: "Syna is not ready yet."
        else -> failure.message?.takeIf { it.isNotBlank() } ?: "Something went wrong."
    }

    private fun decodeText(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun nowMs(): Long = System.currentTimeMillis()

    private companion object {
        const val TAG = "SynaRepo"
        const val PREKEY_TTL_MS = 90L * 24 * 60 * 60 * 1000
        const val TOKEN_REFRESH_WINDOW_MS = 60L * 1000
        const val POLL_INTERVAL_MS = 2_500L
        const val BACKGROUND_POLL_INTERVAL_MS = 10_000L
        const val BACKGROUND_SERVER_SYNC_DELAY_MS = 15_000L
        const val BACKGROUND_SERVER_SYNC_INTERVAL_MS = 60_000L
        const val RETRY_INTERVAL_MS = 5_000L
        /** Bounded in-process sync window opened by a UnifiedPush wake. */
        const val PUSH_WAKE_WINDOW_MS = 30_000L
        const val FETCH_BATCH = 50
        const val MAX_ENVELOPE_PAGES_PER_POLL = 64
        const val MAX_ENVELOPE_ATTEMPTS = 3
        const val MAX_MESSAGES = 5_000
        const val MLS_KEY_PACKAGE_TARGET = 10
        const val MLS_KEY_PACKAGE_UPLOAD_INTERVAL_MS = 6L * 60 * 60 * 1000
        const val MLS_POLL_INTERVAL_MS = 2_500L
        const val MAX_ATTACHMENT_BYTES = 25 * 1024 * 1024
        const val PENDING_UPLOAD_TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val MAX_AVATAR_BYTES = 2 * 1024 * 1024
        const val MAX_VOICE_BYTES = 10 * 1024 * 1024
        const val TYPING_THROTTLE_MS = 2_000L
        const val TYPING_VISIBLE_MS = 4_000L
        const val GROUP_SYNC_INTERVAL_MS = 30_000L
        const val GROUP_EVENT_PAGE_LIMIT = 100
        const val MAX_GROUP_EVENT_PAGES_PER_SYNC = 20
        const val GROUP_EVENT_FAILURE_ALERT_THRESHOLD = 3
        const val AVATAR_REPAIR_INTERVAL_MS = 60_000L
        const val MAX_MESSAGE_CHARS = 8_000
        const val MAX_MESSAGE_BYTES = 16_000
    }
}

/**
 * True when another envelope page should be fetched after a non-empty batch.
 *
 * The relay may return fewer rows than `limit` when its per-page byte budget is
 * reached, so a short page means "keep going until the cursor stops advancing"
 * rather than "end of stream".
 */
internal fun envelopeFetchHasMore(fetched: Int, cursorAdvanced: Boolean): Boolean =
    fetched > 0 && cursorAdvanced

/**
 * True when a relay read started for the active server may still be merged
 * into the repository state after the fetch released the state mutex.
 *
 * A local operation can switch servers or start an inactive-server sweep while
 * a mailbox or MLS request is in flight. The fetched page then belongs to a
 * server that is no longer visible; merging it would mix server snapshots or
 * publish inactive-server data. Callers must discard the page when this is
 * false. The API instance is compared by identity because every switch,
 * reconnect, or background sweep rebuilds it.
 */
internal fun pollFetchScopeIsCurrent(
    expectedServerId: String,
    expectedIdentityId: String,
    expectedApi: Any?,
    currentServerId: String,
    currentIdentityId: String,
    currentApi: Any?,
    activeServerId: String,
    backgroundSyncing: Boolean,
): Boolean {
    if (backgroundSyncing) return false
    if (expectedServerId.isBlank() || expectedIdentityId.isBlank()) return false
    if (expectedApi == null || expectedApi !== currentApi) return false
    if (!expectedIdentityId.equals(currentIdentityId, ignoreCase = true)) return false
    if (!expectedServerId.equals(currentServerId, ignoreCase = true)) return false
    val active = activeServerId.ifBlank { currentServerId }
    return active.equals(expectedServerId, ignoreCase = true)
}

/**
 * True when the active state or any saved inactive server still references
 * [avatarHashHex].
 *
 * Avatars are content-addressed and shared across servers, so a file may stay
 * on disk after a server switch. The check keeps the off-lock repair path from
 * deleting a shared file, while letting it remove a download that raced a
 * local account wipe.
 */
internal fun avatarHashIsReferenced(state: PersistedState, avatarHashHex: String): Boolean {
    if (avatarHashHex.isBlank()) return false
    fun PersistedServerState.references(): Boolean =
        serverAvatarHash.equals(avatarHashHex, ignoreCase = true) ||
            contacts.any { it.avatarHash.equals(avatarHashHex, ignoreCase = true) } ||
            groups.any { it.avatarHash.equals(avatarHashHex, ignoreCase = true) }
    if (state.identity?.avatarHash.equals(avatarHashHex, ignoreCase = true)) return true
    if (state.toServerState().references()) return true
    return state.serverStates.values.any { it.references() }
}

/**
 * True when another group-event page should be fetched after a non-empty page.
 *
 * `latestEventSeq` is the relay's high-water mark; a short page with a higher
 * mark means more events remain beyond the byte-budget cutoff.
 */
internal fun groupEventPageHasMore(
    fetched: Int,
    cursorAdvanced: Boolean,
    latestEventSeq: Long,
    afterSeq: Long,
): Boolean = fetched > 0 && cursorAdvanced && latestEventSeq > afterSeq

/** The server portion of a push registration memo key. */
internal fun pushRegistrationServerSessionKey(
    serverUrl: String,
    serverIdHex: String,
): String = "$serverUrl|$serverIdHex"

/** The full server + endpoint memo key for one UnifiedPush registration. */
internal fun pushRegistrationKey(
    serverUrl: String,
    serverIdHex: String,
    endpoint: String,
): String = "${pushRegistrationServerSessionKey(serverUrl, serverIdHex)}|$endpoint"

/**
 * Memory-only state for UnifiedPush endpoint registration.
 *
 * [registeredKey] suppresses repeated PUTs for the same server+endpoint pair.
 * A failure is remembered separately so a broken relay does not get a PUT on
 * every poll. Explicit invalidation (reconnect, auth/role change, successful
 * DELETE, ban recovery) makes the same key eligible again.
 */
internal class PushRegistrationMemo {
    @Volatile
    var registeredKey: String? = null
        private set
    @Volatile
    private var failedKey: String? = null
    @Volatile
    private var periodicRefreshSession: String? = null

    fun isRegistered(key: String): Boolean = key == registeredKey

    /** True when this key should be sent now. Forced refreshes bypass throttles. */
    fun shouldAttempt(key: String, force: Boolean = false): Boolean {
        if (force) return true
        return key != registeredKey && key != failedKey
    }

    fun markRegistered(key: String) {
        registeredKey = key
        failedKey = null
    }

    fun markFailed(key: String) {
        if (registeredKey == key) registeredKey = null
        failedKey = key
    }

    /** Clears every memo because the endpoint or server session changed. */
    fun invalidate() {
        registeredKey = null
        failedKey = null
    }

    /** Clears only entries that belong to [serverSessionKey]. */
    fun invalidateServer(serverSessionKey: String) {
        if (registeredKey?.startsWith("$serverSessionKey|") == true) {
            registeredKey = null
        }
        if (failedKey?.startsWith("$serverSessionKey|") == true) {
            failedKey = null
        }
    }

    /**
     * Claims the single periodic recovery attempt for an app/server session.
     * Returns false when that session already used its attempt.
     */
    fun claimPeriodicRefresh(serverSessionKey: String): Boolean {
        if (periodicRefreshSession == serverSessionKey) return false
        periodicRefreshSession = serverSessionKey
        return true
    }
}

/** What the owner can do next with a join request. */
enum class GroupJoinRequestAction {
    APPROVE,
    RETRY_ADD,
}

/** The action implied by a request status, before membership is considered. */
internal fun groupJoinRequestActionForStatus(
    status: String,
): GroupJoinRequestAction? = when {
    status.equals("pending", ignoreCase = true) -> GroupJoinRequestAction.APPROVE
    status.equals("approved", ignoreCase = true) -> GroupJoinRequestAction.RETRY_ADD
    else -> null
}

/**
 * Maps a join request to the next owner action. Approved requests stay
 * actionable until their target appears in the signed group membership;
 * rejected/expired requests are never actionable.
 */
internal fun groupJoinRequestAction(
    request: GroupJoinRequest,
    group: StoredGroup?,
): GroupJoinRequestAction? {
    val action = groupJoinRequestActionForStatus(request.status) ?: return null
    if (action == GroupJoinRequestAction.RETRY_ADD &&
        (group == null || group.hasMember(request.synaIdHex))
    ) {
        return null
    }
    return action
}

/** Pending requests plus approved requests whose member add has not landed. */
internal fun actionableGroupJoinRequests(
    requests: List<GroupJoinRequest>,
    group: StoredGroup?,
): List<GroupJoinRequest> = requests.filter { groupJoinRequestAction(it, group) != null }

/**
 * The connect/claim flow may establish a new server identity only when there
 * is no saved server at all, or when this is an explicit add-another-server.
 * A legacy/partial state with a saved ID but onboardingComplete=false must
 * still fail closed rather than silently replacing the saved server.
 */
internal fun allowServerIdentityChangeForConnect(
    storedServerId: String,
    storedFingerprint: String,
    addingServer: Boolean,
): Boolean = addingServer ||
    (storedServerId.isBlank() && storedFingerprint.isBlank())

/**
 * True only when an MLS-authenticated sender is the signed group owner or a
 * member of the verified signed membership. A valid MLS leaf that is absent
 * from the signed roster must not be able to inject application messages.
 */
internal fun isMlsSenderInSignedRoster(
    senderIdHex: String,
    ownerIdHex: String,
    members: List<GroupMemberRecord>,
): Boolean {
    if (senderIdHex.isBlank()) return false
    if (senderIdHex.equals(ownerIdHex, ignoreCase = true)) return true
    return members.any { it.synaIdHex.equals(senderIdHex, ignoreCase = true) }
}

/**
 * Binds a server's signed identity fields to the key that signed them and to
 * the identity already saved on this device.
 *
 * The Ed25519 signature proves possession of [serverPublicKey]. Because the
 * hello signature covers the declared fields, an attacker who controls the
 * pinned TLS certificate could still generate a fresh key and copy the stored
 * `server_id`/fingerprint into a validly signed hello. Deriving both values
 * from the key and requiring them to match the declared and saved values closes
 * that substitution.
 */
internal fun requireServerIdentityBinding(
    serverPublicKey: ByteArray,
    declaredServerId: String,
    declaredFingerprint: String,
    storedServerId: String,
    storedFingerprint: String,
    allowServerChange: Boolean = false,
) {
    val derivedServerId = serverIdFromPublicKey(serverPublicKey)
        ?: throw IllegalStateException("The server public key is not a valid Ed25519 key.")
    val derivedFingerprint = serverFingerprintFromPublicKey(serverPublicKey)
        ?: throw IllegalStateException("The server public key is not a valid Ed25519 key.")
    if (!derivedServerId.equals(declaredServerId, ignoreCase = true) ||
        !derivedFingerprint.equals(declaredFingerprint, ignoreCase = true)
    ) {
        throw IllegalStateException(
            "The server's signed identity fields do not match its public key.",
        )
    }
    if (allowServerChange) return
    if (storedServerId.isBlank() ||
        !derivedServerId.equals(storedServerId, ignoreCase = true)
    ) {
        throw IllegalStateException(
            "The server public key does not match the server identity saved on this device.",
        )
    }
    if (storedFingerprint.isBlank() ||
        !derivedFingerprint.equals(storedFingerprint, ignoreCase = true)
    ) {
        throw IllegalStateException(
            "The server public key does not match the fingerprint saved on this device.",
        )
    }
}

/** Requires a signed profile's public key to be the identity already pinned. */
internal fun requireServerPublicKeyIdentity(
    serverPublicKey: ByteArray,
    expectedServerId: String,
    expectedFingerprint: String,
) {
    val derivedServerId = serverIdFromPublicKey(serverPublicKey)
        ?: throw IllegalStateException("The server public key is not a valid Ed25519 key.")
    val derivedFingerprint = serverFingerprintFromPublicKey(serverPublicKey)
        ?: throw IllegalStateException("The server public key is not a valid Ed25519 key.")
    if (!derivedServerId.equals(expectedServerId, ignoreCase = true) ||
        !derivedFingerprint.equals(expectedFingerprint, ignoreCase = true)
    ) {
        throw IllegalStateException(
            "The server public key does not match the identity saved on this device.",
        )
    }
}

/**
 * True only when [file] is exactly the ciphertext recorded for a resumable
 * upload: the expected length and SHA-256. A length-only check would accept a
 * same-size corrupted or replaced staging file.
 */
internal fun stagedFileMatches(
    file: File,
    expectedLength: Long,
    expectedSha256Hex: String,
): Boolean {
    if (expectedLength < 0 || !file.isFile || file.length() != expectedLength) return false
    val expected = expectedSha256Hex.trim()
    if (expected.length != 64 || expected.any { it !in "0123456789abcdefABCDEF" }) return false
    return try {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            buffer.fill(0)
        }
        digest.digest().toHex().equals(expected, ignoreCase = true)
    } catch (_: Exception) {
        false
    }
}

/** IDs of pending uploads whose reservation and staging copy are past their TTL. */
internal fun stalePendingUploadIds(
    uploads: List<PendingAttachmentUpload>,
    now: Long,
    ttlMs: Long,
): Set<String> = uploads
    .asSequence()
    .filter { now - it.createdAt > ttlMs }
    .mapTo(mutableSetOf()) { it.uploadId }

/** Why a pending attachment upload is being dropped. */
internal enum class PendingUploadCancelReason {
    /** The user or a new attempt discarded this reservation. */
    Discarded,

    /** The upload failed permanently (expired/invalid token or reservation). */
    Failed,

    /** The local pending record outlived its seven-day reservation TTL. */
    Stale,

    /** The attachment was successfully committed and sent; never cancel it. */
    Completed,
}

/** What the client should do before removing a pending upload locally. */
internal enum class PendingUploadCancelPlan {
    Cancel,
    Reconcile,
    Skip,
}

/** Result of one best-effort server cancellation. */
internal enum class PendingUploadCancelOutcome {
    Cancelled,
    Skipped,
    Ignored,
    Failed,
}

/**
 * Decides whether a pending upload may be cancelled on the relay.
 *
 * A confirmed commit is never cancelled. Legacy single-PUT uploads are
 * ambiguous after a failure because the one request may have committed before
 * the response was lost, so they require a status lookup that confirms the
 * reservation is still `reserved`. Chunked reservations are safe to cancel at
 * any point before the relay reports commit; the server itself refuses a stale
 * token after completion.
 */
internal fun planPendingUploadCancellation(
    upload: PendingAttachmentUpload,
    reason: PendingUploadCancelReason,
    confirmedState: String? = null,
): PendingUploadCancelPlan {
    if (reason == PendingUploadCancelReason.Completed) return PendingUploadCancelPlan.Skip
    if (upload.serverCommitted) return PendingUploadCancelPlan.Skip
    val state = confirmedState?.trim()?.lowercase()
    if (state == "committed" || state == "complete") return PendingUploadCancelPlan.Skip
    if (upload.mode == "legacy") {
        return if (state == "reserved") {
            PendingUploadCancelPlan.Cancel
        } else {
            PendingUploadCancelPlan.Reconcile
        }
    }
    return PendingUploadCancelPlan.Cancel
}

/**
 * Returns a user-facing rejection when a caller rendered an operation for one
 * server but the repository is now pointed at another. The same peer/conversation
 * id can exist on both servers, so the server id is the only safe scope.
 */
internal fun serverScopeRejection(
    expectedServerId: String?,
    activeServerId: String,
    message: String,
): String? {
    if (expectedServerId == null) return null
    if (!expectedServerId.equals(activeServerId, ignoreCase = true)) return message
    return null
}

/** Transport and relay-availability failures that leave a durable outbox retry. */
internal fun isQueueableSendFailure(failure: Throwable): Boolean {
    if (failure is CancellationException) return false
    if (failure is ApiException) return failure.status >= 500
    return failure is IOException
}

/**
 * Distinguishes a durable outbox entry from a permanent rejection. A queued
 * message has not reached the relay and will be retried; FAILED means the
 * current send will not be retried automatically.
 */
internal fun messageStatusAfterSendFailure(queued: Boolean): MessageStatus =
    if (queued) MessageStatus.QUEUED else MessageStatus.FAILED

/**
 * True for cleanup responses that mean the reservation is already gone or can
 * no longer be cancelled, plus transport failures. Those must never block
 * local cleanup or surface as a send error.
 */
internal fun isIgnorablePendingUploadCancelFailure(failure: Throwable): Boolean {
    if (failure is CancellationException) return false
    if (failure is ApiException) return failure.status in setOf(404, 405, 409, 410)
    return failure is IOException
}

/** Runs one bounded cancel call, swallowing expected terminal/network errors. */
internal suspend fun cancelBlobReservationBestEffort(
    cancel: suspend () -> Unit,
): PendingUploadCancelOutcome = try {
    cancel()
    PendingUploadCancelOutcome.Cancelled
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    if (isIgnorablePendingUploadCancelFailure(failure)) {
        PendingUploadCancelOutcome.Ignored
    } else {
        PendingUploadCancelOutcome.Failed
    }
}

/**
 * Cancels one pending reservation if the plan allows it, then always runs
 * [cleanup]. The cleanup runs in `finally`, so the local encrypted copy,
 * staging file, and persisted pending row are removed even when the relay is
 * unreachable or answers an error.
 */
internal suspend fun cancelPendingUploadReservation(
    upload: PendingAttachmentUpload,
    reason: PendingUploadCancelReason,
    confirmedState: String? = null,
    lookupStatus: suspend () -> String? = { null },
    cancel: suspend (blobId: String, uploadToken: String) -> Unit,
    cleanup: () -> Unit,
): PendingUploadCancelOutcome {
    var outcome = PendingUploadCancelOutcome.Skipped
    try {
        var plan = planPendingUploadCancellation(upload, reason, confirmedState)
        if (plan == PendingUploadCancelPlan.Reconcile) {
            val state = try {
                lookupStatus()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            plan = planPendingUploadCancellation(upload, reason, state)
        }
        if (plan == PendingUploadCancelPlan.Cancel) {
            outcome = cancelBlobReservationBestEffort {
                cancel(upload.blobId, upload.uploadToken)
            }
        }
    } finally {
        runCatching(cleanup)
    }
    return outcome
}

/**
 * Staging IDs present on disk that no pending upload references.
 *
 * Only the store's `.upload-<id>.ct` shape is considered; other attachment
 * files are left untouched.
 */
/** True when a live message or resumable upload still needs this local blob. */
internal fun localBlobIsReferenced(state: PersistedState, blobId: String): Boolean {
    if (state.messages.any { it.attachment?.blobId == blobId }) return true
    if (state.pendingAttachmentUploads.any { it.blobId == blobId }) return true
    return state.serverStates.values.any { server ->
        localBlobIsReferencedInServer(server, blobId)
    }
}

/** True when [serverState]'s messages or pending uploads reference [blobId]. */
internal fun localBlobIsReferencedInServer(
    serverState: PersistedServerState,
    blobId: String,
    exceptMessageId: String? = null,
): Boolean {
    if (serverState.messages.any {
            it.id != exceptMessageId && it.attachment?.blobId == blobId
        }
    ) {
        return true
    }
    return serverState.pendingAttachmentUploads.any { it.blobId == blobId }
}

/**
 * True when [serverId]'s local state still needs [blobId]. The flat fields
 * belong to the currently loaded server; inactive servers live in
 * [PersistedState.serverStates].
 */
internal fun localBlobIsReferenced(
    state: PersistedState,
    blobId: String,
    serverId: String,
    exceptMessageId: String? = null,
): Boolean {
    if (serverId.isBlank()) return localBlobIsReferenced(state, blobId)
    val loadedServerId = state.serverIdHex.ifBlank { state.activeServerId }
    if (serverId.equals(loadedServerId, ignoreCase = true)) {
        if (state.messages.any {
                it.id != exceptMessageId && it.attachment?.blobId == blobId
            }
        ) {
            return true
        }
        if (state.pendingAttachmentUploads.any { it.blobId == blobId }) return true
    }
    val snapshot = state.serverStates.entries.firstOrNull {
        it.key.equals(serverId, ignoreCase = true)
    }?.value ?: return false
    return localBlobIsReferencedInServer(snapshot, blobId, exceptMessageId)
}

/**
 * Source identity for resumable uploads. A URI is not a content identity:
 * the same URI and size can produce different bytes. Old rows with no stored
 * content hash are never resumed.
 */
internal fun pendingUploadSourceMatches(
    upload: PendingAttachmentUpload,
    sourceKey: String,
    chatKey: String,
    plaintextSize: Long,
    sourceContentSha256: String,
): Boolean {
    if (upload.sourceKey != sourceKey || upload.chatKey != chatKey) return false
    if (upload.plaintextSize != plaintextSize) return false
    val expected = upload.sourceContentSha256.trim()
    if (expected.length != 64 || expected.any { it !in "0123456789abcdefABCDEF" }) return false
    val actual = sourceContentSha256.trim()
    if (actual.length != 64 || actual.any { it !in "0123456789abcdefABCDEF" }) return false
    return expected.equals(actual, ignoreCase = true)
}

/** Every attachment blob id that a message or resumable upload still references. */
internal fun referencedBlobIds(state: PersistedState): Set<String> = buildSet {
    state.messages.forEach { message -> message.attachment?.blobId?.let(::add) }
    state.pendingAttachmentUploads.forEach { add(it.blobId) }
    state.serverStates.values.forEach { server ->
        server.messages.forEach { message -> message.attachment?.blobId?.let(::add) }
        server.pendingAttachmentUploads.forEach { add(it.blobId) }
    }
}

/**
 * Staging ids that must survive startup. Inactive server snapshots are included
 * because an upload to another server may resume after the user switches back.
 */
internal fun pendingUploadStagingIds(state: PersistedState): Set<String> = buildSet {
    addAll(state.pendingAttachmentUploads.map { it.uploadId })
    state.serverStates.values.forEach { server ->
        addAll(server.pendingAttachmentUploads.map { it.uploadId })
    }
}

internal fun orphanUploadStagingIds(
    fileNames: Iterable<String>,
    keepUploadIds: Set<String>,
): List<String> = fileNames.mapNotNull { name ->
    if (!name.startsWith(".upload-") || !name.endsWith(".ct")) return@mapNotNull null
    val uploadId = name.removePrefix(".upload-").removeSuffix(".ct")
    uploadId.takeIf { it.isNotEmpty() && it !in keepUploadIds }
}
