package com.syna.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.syna.app.BuildConfig
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import java.util.concurrent.TimeUnit

class ApiException(
    val status: Int,
    val code: String,
    val serverMessage: String,
    /** Parsed `Retry-After` delay in milliseconds, when the server supplied one. */
    val retryAfterMs: Long? = null,
) : IOException(serverMessage.ifBlank { code }) {
    val displayMessage: String
        get() = when (code) {
            "invalid setup code" -> "That setup code is not valid."
            "invalid invite code" -> "That invite code is not valid."
            "server already claimed" -> "This server already has an owner. Use an invite code."
            "server is unclaimed" -> "This server has no owner yet. Use the setup code."
            "invite already redeemed" -> "That invite has already been used."
            "unknown identity" -> "The server does not know this identity."
            "key_package_unavailable" ->
                "This member has no unused MLS key package. Ask them to open Syna, then retry."
            "invalid_message_kind" -> "This MLS message type is not supported."
            "message_id_conflict" -> "An MLS message with this ID already exists with different content."
            "banned" -> "This identity has been banned by the server owner."
            "owner_cannot_be_banned" -> "The server owner cannot be banned."
            "group_owner_cannot_be_banned" ->
                "This identity owns a group. Transfer or delete the group before banning it."
            "group_log_full" -> "This group's message log has reached its storage limit."
            "key_package_quota" -> "Too many unused KeyPackages are already stored for this identity."
            "invalid_transfer_signature" ->
                "The signed ownership transfer was rejected. Nothing changed; try again."
            "owner_transfer_invalid" ->
                "That identity cannot receive ownership. The target must be a current, " +
                    "unbanned member other than you."
            "transfer_consent_required" ->
                "Ask the target to open Group Info → Accept ownership transfer, then retry."
            "invalid_push_endpoint" ->
                "The relay rejected this device's push endpoint."
            "invalid_push_instance" ->
                "The relay rejected this device's push registration."
            "transfer_replay" ->
                "This transfer was already submitted. Generate a new confirmation and retry."
            "invalid_nonce" ->
                "The server challenge expired. Refresh and retry."
            "rate_limited" -> "The server is busy. Try again in a moment."
            "not_found" -> "Not found on this server."
            "forbidden" -> "The server refused that request."
            "unauthenticated" -> "Sign-in with the server failed."
            else -> serverMessage.ifBlank { "Server error ($status)." }
        }
}

@Serializable
data class ServerInfoDto(
    @SerialName("server_pub") val serverPub: String,
    @SerialName("server_id") val serverId: String,
    val fingerprint: String,
    val nonce: String,
    val claimed: Boolean,
    val versions: List<Int> = emptyList(),
    val suites: List<Int> = emptyList(),
    @SerialName("setup_required") val setupRequired: Boolean = false,
    /**
     * Relay capabilities as a comma-separated list (`core::capability` names).
     * Empty means the legacy set; an old relay may omit the field entirely.
     */
    val capabilities: String = "",
    @SerialName("tls_fingerprint") val tlsFingerprint: String? = null,
    @SerialName("hello_sig") val helloSig: String? = null,
    /**
     * ML-DSA-65 server public key, present only when this client negotiated
     * `pq-signatures`. An old relay omits it, so the field is optional.
     */
    @SerialName("pq_server_pub") val pqServerPub: String? = null,
    /** ML-DSA-65 signature over the same v2 hello transcript as [helloSig]. */
    @SerialName("pq_hello_sig") val pqHelloSig: String? = null,
    /** Optional echo of the address-change probe challenge. */
    val challenge: String? = null,
)

@Serializable
data class AdmissionResponseDto(
    @SerialName("syna_id") val synaId: String,
    val role: String,
)

@Serializable
data class AuthResponseDto(
    val token: String,
    @SerialName("expires_at") val expiresAt: Long,
)

@Serializable
data class OwnerTransferResponseDto(
    @SerialName("owner_id") val ownerId: String,
    @SerialName("previous_owner_id") val previousOwnerId: String,
)

@Serializable
data class MeResponseDto(
    @SerialName("syna_id") val synaId: String,
    val role: String,
)

@Serializable
private data class OwnerTransferRequestDto(
    @SerialName("syna_id") val synaId: String,
    val timestamp: Long,
    val nonce: String,
    val signature: String,
)

@Serializable
data class BundleResponseDto(
    val bundle: String,
    /** Unused classical one-time prekeys left after this response. */
    @SerialName("remaining_opks") val remainingOpks: Long = 0,
    /** `remaining_opks < OPK_REPLENISH_THRESHOLD`. */
    val replenish: Boolean = false,
    /** Unused PQ one-time prekeys left after this response (v2 only). */
    @SerialName("remaining_pq_opks") val remainingPqOpks: Long = 0,
    /** `remaining_pq_opks < OPK_REPLENISH_THRESHOLD`; false for v1. */
    @SerialName("pq_replenish") val pqReplenish: Boolean = false,
    /** Signed-prekey expiry in Unix milliseconds. */
    @SerialName("spk_expires_at") val spkExpiresAt: Long = 0,
    /** Whether the served signed prekey reached the 7-day rotation interval. */
    @SerialName("spk_rotation_due") val spkRotationDue: Boolean = false,
)

/** A fetched prekey bundle plus the relay's pool and rotation signals. */
data class FetchedBundle(
    val bundle: ByteArray,
    val remainingOpks: Long,
    val replenish: Boolean,
    val remainingPqOpks: Long,
    val pqReplenish: Boolean,
    val spkExpiresAt: Long,
    val spkRotationDue: Boolean,
)

@Serializable
data class AvatarResponseDto(
    @SerialName("avatar_id") val avatarId: String,
    @SerialName("avatar_hash") val avatarHash: String,
    val mime: String,
)

@Serializable
data class ServerProfileResponseDto(
    val profile: String,
    @SerialName("server_pub") val serverPub: String,
    @SerialName("server_id") val serverId: String,
)

@Serializable
private data class UpdateServerProfileDto(
    val name: String,
    @SerialName("avatar_id") val avatarId: String? = null,
    @SerialName("avatar_hash") val avatarHash: String? = null,
)

@Serializable
data class SendResponseDto(val seq: Long)

@Serializable
data class FetchedEnvelopeDto(
    val seq: Long,
    val envelope: String,
    @SerialName("received_at") val receivedAt: Long,
)

@Serializable
data class FetchResponseDto(val envelopes: List<FetchedEnvelopeDto>)

@Serializable
data class AckResponseDto(val acked: Int)

@Serializable
private data class ErrorDto(val code: String = "error", val message: String = "")

@Serializable
private data class AdmissionRequestDto(
    val bundle: String,
    val code: String,
    val nonce: String,
    val signature: String,
    @SerialName("invite_id") val inviteId: String? = null,
)

@Serializable
private data class AuthRequestDto(
    @SerialName("syna_id") val synaId: String,
    @SerialName("device_id") val deviceId: Int = 0,
    @SerialName("nonce_s") val nonceS: String,
    @SerialName("nonce_c") val nonceC: String,
    @SerialName("tls_exporter") val tlsExporter: String,
    val signature: String,
)

@Serializable
internal data class BundleUpdateDto(
    val bundle: String,
    /** ML-DSA-65 signature over the v2 update transcript; absent on v1. */
    @SerialName("signature_pq") val signaturePq: String? = null,
    val nonce: String,
    val signature: String,
    @SerialName("update_kind") val updateKind: String,
    @SerialName("clear_one_time_prekey") val clearOneTimePrekey: Boolean = false,
    /**
     * Additive PQ one-time prekey batch (canonical `PqOneTimePreKey` CBOR,
     * base64url). Requires a v2 bundle; null keeps the v1 wire byte-for-byte.
     */
    @SerialName("pq_one_time_prekeys") val pqOneTimePrekeys: List<String>? = null,
)

@Serializable
private data class SendRequestDto(
    @SerialName("envelope_id") val envelopeId: String,
    @SerialName("mailbox_id") val mailboxId: String,
    val envelope: String,
)

@Serializable
private data class AckRequestDto(@SerialName("up_to_seq") val upToSeq: Long)

@Serializable
private data class PushRegistrationRequestDto(
    val endpoint: String,
    val instance: String? = null,
)

/**
 * Reports that the TLS certificate presented by a server no longer matches the
 * fingerprint pinned by this device.
 *
 * The call made with this exception never reaches the relay: the handshake is
 * rejected before any HTTP request or credential can be sent. Callers must not
 * re-pin automatically; the user reviews the change first.
 */
class TlsPinMismatchException(
    val expectedFingerprint: String,
    val observedFingerprint: String,
    val host: String,
    val baseUrl: String,
    cause: Throwable? = null,
) : CertificateException(
    "The TLS certificate for $host does not match the pinned fingerprint.",
    cause,
) {
    /** Fingerprint to keep pinned until the user explicitly trusts the new one. */
    val expected: String get() = expectedFingerprint

    /** Certificate that was presented and rejected. */
    val observed: String get() = observedFingerprint
}

/** The signed hello and certificate observed with an unpinned probe client. */
data class ServerHelloProbe(
    val info: ServerInfoDto,
    val certificateFingerprint: String?,
)

/** Parses a relay `Retry-After` header in whole seconds, bounded to one hour. */
internal fun parseRetryAfterMs(value: String?): Long? =
    value
        ?.trim()
        ?.toLongOrNull()
        ?.coerceIn(0, 3_600)
        ?.times(1_000)

/**
 * Returns the wake type of a relay event-stream frame, or null when the frame
 * is malformed or is not a poll trigger.
 *
 * The relay sends `envelope` for mailbox appends, `group` for group appends,
 * `resync` after a lagged broadcast, and `ready` on connect.
 */
internal fun eventStreamWakeType(text: String): String? =
    runCatching {
        Json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()

/** True when a relay event-stream frame should trigger a poll. */
internal fun isEventStreamWake(text: String): Boolean =
    eventStreamWakeType(text) in setOf("envelope", "group", "resync", "ready")

/**
 * Finds the typed pin mismatch inside OkHttp/JSSE handshake wrappers.
 *
 * Kept pure so the unwrapping path can be tested without a network or device.
 */
internal fun findTlsPinMismatchCause(failure: Throwable?): TlsPinMismatchException? {
    var current = failure
    var depth = 0
    while (current != null && depth < 12) {
        if (current is TlsPinMismatchException) return current
        current = current.cause
        depth += 1
    }
    return null
}

/**
 * REST client for the M1 relay.
 *
 * HTTPS uses the platform TLS stack with certificate-fingerprint pinning. The
 * negotiated TLS version is not asserted here; plain HTTP remains available
 * for local development and is visibly warned in the UI.
 */
class SynaApi(
    val baseUrl: String,
    pinnedTlsFingerprint: String? = null,
    allowUnknownCertificate: Boolean = false,
    private val sendJitter: SendJitter = SendJitter.REAL,
) {
    init {
        // Cleartext is a debug-only development path. Release builds must never
        // construct an HTTP client, even if a URL reaches the repository from a
        // stale setup link or a pasted address.
        require(BuildConfig.DEBUG || baseUrl.startsWith("https://")) {
            "Release builds require an https:// server address."
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
    private val tlsHost: String? =
        if (baseUrl.startsWith("https://")) baseUrl.toHttpUrlOrNull()?.host else null
    private val tlsTrustManager: PinnedTrustManager? = if (baseUrl.startsWith("https://")) {
        PinnedTrustManager(
            pinnedFingerprint = pinnedTlsFingerprint?.takeIf { it.isNotBlank() },
            allowUnknown = allowUnknownCertificate,
            host = tlsHost ?: baseUrl,
            baseUrl = baseUrl,
        )
    } else {
        null
    }
    val certificateFingerprint: String?
        get() = tlsTrustManager?.lastFingerprint

    /**
     * Key-exchange group of the most recent completed TLS handshake, when the
     * bundled Conscrypt provider exposes it. Null on the platform provider.
     */
    val lastNegotiatedTlsGroup: String?
        get() = tlsSocketFactory?.lastNegotiatedGroup

    private var tlsSocketFactory: SynaTls.TrackingSocketFactory? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        // A pinned transport must stay bound to the exact reviewed host and
        // scheme. Redirects could silently downgrade HTTPS or move the request
        // (and its bearer token) to another host, so every relay request
        // refuses 3xx responses instead.
        .followRedirects(false)
        .followSslRedirects(false)
        .apply {
            if (baseUrl.startsWith("https://")) {
                // rustls on the relay is TLS 1.3-only. Requiring modern TLS on
                // the client also prevents a downgrade to legacy TLS suites on
                // older Android releases.
                connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            }
            val trust = tlsTrustManager ?: return@apply
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf(trust), SecureRandom())
            // PQ-08: request X25519MLKEM768 > X25519 > P-256 from the bundled
            // Conscrypt provider. This returns false and leaves the platform
            // provider's classical offer unchanged when Conscrypt is absent or
            // rejects the hybrid name; the fallback stays visible in the docs
            // and in the probe log rather than being presented as hybrid.
            SynaTls.configureNamedGroups(context.socketFactory)
            val tracking = SynaTls.trackingSocketFactory(context.socketFactory)
            tlsSocketFactory = tracking
            sslSocketFactory(tracking, trust)
            hostnameVerifier { hostname, session ->
                val certificate = session.peerCertificates.firstOrNull() as? X509Certificate
                    ?: return@hostnameVerifier false
                // Syna relays use a self-signed certificate and may be reached
                // through an FRP hostname. The exact certificate pin is the
                // identity in that case. If an operator installs a CA-issued
                // certificate, retain the platform hostname check as well.
                val selfSigned = certificate.subjectX500Principal ==
                    certificate.issuerX500Principal
                selfSigned || HttpsURLConnection.getDefaultHostnameVerifier()
                    .verify(hostname, session)
            }
        }
        .build()

    /**
     * Blob transfers are long-lived: one chunk request still gets a bounded
     * timeout, while a whole attachment download may span several minutes.
     */
    private val blobClient = client.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    /**
     * Cancellation is cleanup, not transfer: it must not hold up a discard or
     * startup prune behind a slow or unreachable relay.
     */
    private val cancelClient = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun serverInfo(challenge: String? = null): ServerInfoDto =
        decodeJson(getJson(serverInfoPath(challenge)), ServerInfoDto.serializer())

    /**
     * Fetches the signed server hello over a short-lived unpinned connection.
     *
     * This probe deliberately uses a separate client with no token and no
     * authorization state, so a certificate rotation can be inspected without
     * sending this device's credentials to the new certificate. The returned
     * hello is still untrusted until the caller verifies its signature against
     * the previously stored server identity.
     */
    suspend fun probeServerHello(): ServerHelloProbe {
        require(baseUrl.startsWith("https://")) {
            "A TLS certificate probe requires an https server URL."
        }
        val probe = SynaApi(
            baseUrl = baseUrl,
            pinnedTlsFingerprint = null,
            allowUnknownCertificate = true,
        )
        return ServerHelloProbe(
            info = probe.serverInfo(),
            certificateFingerprint = probe.certificateFingerprint,
        )
    }

    suspend fun setup(
        bundle: ByteArray,
        code: String,
        nonce: String,
        signature: ByteArray,
    ): AdmissionResponseDto =
        decodeJson(
            postJson(
                "/v1/setup",
                json.encodeToString(
                    AdmissionRequestDto.serializer(),
                    AdmissionRequestDto(
                        bundle = bundle.toBase64Url(),
                        code = code.trim(),
                        nonce = nonce,
                        signature = signature.toHex(),
                    ),
                ),
            ),
            AdmissionResponseDto.serializer(),
        )

    suspend fun redeemInvite(
        bundle: ByteArray,
        code: String,
        inviteId: String? = null,
        nonce: String,
        signature: ByteArray,
    ): AdmissionResponseDto =
        decodeJson(
            postJson(
                "/v1/invites/redeem",
                json.encodeToString(
                    AdmissionRequestDto.serializer(),
                    AdmissionRequestDto(
                        bundle = bundle.toBase64Url(),
                        code = code.trim(),
                        nonce = nonce,
                        signature = signature.toHex(),
                        inviteId = inviteId,
                    ),
                ),
            ),
            AdmissionResponseDto.serializer(),
        )

    suspend fun createInvite(
        token: String,
        expiresInMs: Long? = null,
        maxUses: Int? = null,
    ): InviteCreatedDto = decodeJson(
        postJson(
            "/v1/invites",
            json.encodeToString(
                CreateInviteRequestDto.serializer(),
                CreateInviteRequestDto(expiresInMs, maxUses),
            ),
            token,
        ),
        InviteCreatedDto.serializer(),
    )

    suspend fun listInvites(token: String): List<InviteDto> = decodeJson(
        getJson("/v1/invites", token),
        InviteListDto.serializer(),
    ).invites

    suspend fun revokeInvite(token: String, inviteId: String) {
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/invites/$inviteId")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            executeBytes(request)
        }
    }

    suspend fun createGroupInvite(
        groupIdHex: String,
        token: String,
        expiresInMs: Long? = null,
        maxUses: Int? = null,
    ): GroupInviteCreatedDto = decodeJson(
        postJson(
            "/v1/groups/$groupIdHex/invites",
            json.encodeToString(
                GroupInviteCreateRequestDto.serializer(),
                GroupInviteCreateRequestDto(expiresInMs, maxUses),
            ),
            token,
        ),
        GroupInviteCreatedDto.serializer(),
    )

    suspend fun listGroupInvites(
        groupIdHex: String,
        token: String,
    ): List<GroupInviteDto> = decodeJson(
        getJson("/v1/groups/$groupIdHex/invites", token),
        GroupInviteListDto.serializer(),
    ).invites

    suspend fun revokeGroupInvite(groupIdHex: String, inviteId: String, token: String) {
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/groups/$groupIdHex/invites/$inviteId")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            executeBytes(request)
        }
    }

    suspend fun redeemGroupInvite(
        groupIdHex: String,
        code: String,
        token: String,
    ): GroupInviteRedeemDto = decodeJson(
        postJson(
            "/v1/groups/$groupIdHex/invites/redeem",
            json.encodeToString(
                GroupInviteRedeemRequestDto.serializer(),
                GroupInviteRedeemRequestDto(code),
            ),
            token,
        ),
        GroupInviteRedeemDto.serializer(),
    )

    suspend fun listGroupJoinRequests(
        groupIdHex: String,
        token: String,
        status: String = "pending",
    ): List<GroupJoinRequestDto> = decodeJson(
        getJson("/v1/groups/$groupIdHex/join-requests?status=$status", token),
        GroupJoinRequestListDto.serializer(),
    ).requests

    suspend fun approveGroupJoinRequest(
        groupIdHex: String,
        requestId: String,
        token: String,
    ): GroupJoinDecisionDto = decodeJson(
        postJson("/v1/groups/$groupIdHex/join-requests/$requestId/approve", "", token),
        GroupJoinDecisionDto.serializer(),
    )

    suspend fun rejectGroupJoinRequest(
        groupIdHex: String,
        requestId: String,
        token: String,
    ): GroupJoinDecisionDto = decodeJson(
        postJson("/v1/groups/$groupIdHex/join-requests/$requestId/reject", "", token),
        GroupJoinDecisionDto.serializer(),
    )

    suspend fun authenticate(
        synaIdHex: String,
        nonceSHex: String,
        nonceCHex: String,
        tlsExporterHex: String,
        signatureHex: String,
    ): AuthResponseDto = decodeJson(
        postJson("/v1/auth", encodeAuthRequest(synaIdHex, nonceSHex, nonceCHex, tlsExporterHex, signatureHex)),
        AuthResponseDto.serializer(),
    )

    /**
     * Encodes the exact `POST /v1/auth` body the OkHttp path sends.
     *
     * The Rust transport posts these same bytes, so switching stacks cannot
     * change the wire format (ADR 0005).
     */
    internal fun encodeAuthRequest(
        synaIdHex: String,
        nonceSHex: String,
        nonceCHex: String,
        tlsExporterHex: String,
        signatureHex: String,
    ): String = json.encodeToString(
        AuthRequestDto.serializer(),
        AuthRequestDto(
            synaId = synaIdHex,
            nonceS = nonceSHex,
            nonceC = nonceCHex,
            tlsExporter = tlsExporterHex,
            signature = signatureHex,
        ),
    )

    /** Decodes a `GET /v1/server` body received through the Rust transport. */
    internal fun decodeServerInfoBody(body: String): ServerInfoDto =
        decodeJson(body, ServerInfoDto.serializer())

    /** Decodes a `POST /v1/auth` body received through the Rust transport. */
    internal fun decodeAuthResponseBody(body: String): AuthResponseDto =
        decodeJson(body, AuthResponseDto.serializer())

    /**
     * Applies the OkHttp error policy to a Rust transport response.
     *
     * Redirects stay refused and non-2xx replies become the same [ApiException]
     * the OkHttp path throws, so callers keep one error contract.
     */
    internal fun decodeRustTransportBody(status: Int, body: ByteArray): String {
        if (status in 300..399) {
            throw ApiException(
                status = status,
                code = REDIRECT_REFUSED,
                serverMessage = "The server replied with a redirect. Syna does not " +
                    "follow server redirects.",
            )
        }
        if (status !in 200..299) {
            throw apiError(status, body)
        }
        return body.toString(Charsets.UTF_8)
    }

    suspend fun fetchBundle(synaIdHex: String, token: String): ByteArray =
        fetchBundleState(synaIdHex, token).bundle

    /**
     * Fetches a peer's bundle plus the relay's one-time-pool and rotation
     * signals.
     *
     * `remaining_pq_opks`/`pq_replenish` describe the target peer's PQ pool
     * (the relay claims one key per fetch); the client uses the same threshold
     * against its own stored PQ-OPKs because an own-bundle fetch would spend a
     * key. `spk_rotation_due` lets the caller refresh a stale peer view.
     */
    suspend fun fetchBundleState(synaIdHex: String, token: String): FetchedBundle {
        val response = decodeJson(
            getJson("/v1/keys/$synaIdHex", token),
            BundleResponseDto.serializer(),
        )
        return FetchedBundle(
            bundle = response.bundle.base64UrlBytes(),
            remainingOpks = response.remainingOpks,
            replenish = response.replenish,
            remainingPqOpks = response.remainingPqOpks,
            pqReplenish = response.pqReplenish,
            spkExpiresAt = response.spkExpiresAt,
            spkRotationDue = response.spkRotationDue,
        )
    }

    /**
     * Uploads a signed prekey bundle or profile update.
     *
     * [nonceHex] must be a fresh 64-hex nonce from `GET /v1/server`;
     * [signatureHex] signs the canonical prekey-update transcript for this
     * bundle. The server rejects a replayed or expired nonce.
     */
    suspend fun uploadPrekeys(
        bundle: ByteArray,
        token: String,
        nonceHex: String,
        signatureHex: String,
        updateKind: String,
        clearOneTimePrekey: Boolean = false,
        pqSignatureHex: String? = null,
        pqOneTimePrekeys: List<String>? = null,
    ) {
        putJson(
            "/v1/devices/0/prekeys",
            json.encodeToString(
                BundleUpdateDto.serializer(),
                BundleUpdateDto(
                    bundle = bundle.toBase64Url(),
                    signaturePq = pqSignatureHex,
                    nonce = nonceHex,
                    signature = signatureHex,
                    updateKind = updateKind,
                    clearOneTimePrekey = clearOneTimePrekey,
                    pqOneTimePrekeys = pqOneTimePrekeys,
                ),
            ),
            token,
        )
    }

    /** Records this member's consent to receive ownership of [groupIdHex]. */
    suspend fun acceptGroupOwnership(groupIdHex: String, token: String) {
        postJson("/v1/groups/$groupIdHex/ownership/accept", "", token)
    }

    suspend fun uploadAvatar(bytes: ByteArray, token: String): AvatarResponseDto =
        decodeJson(
            postBytes("/v1/avatars", bytes, token, IMAGE_MEDIA_TYPE),
            AvatarResponseDto.serializer(),
        )

    suspend fun fetchAvatar(
        synaIdHex: String,
        avatarIdHex: String,
        token: String,
    ): ByteArray = getBytes("/v1/avatars/$synaIdHex/$avatarIdHex", token)

    suspend fun getServerProfile(): ServerProfileResponseDto =
        decodeJson(getJson("/v1/server/profile"), ServerProfileResponseDto.serializer())

    suspend fun updateServerProfile(
        name: String,
        avatarId: String?,
        avatarHash: String?,
        token: String,
    ): ServerProfileResponseDto = decodeJson(
        putJsonReturning(
            "/v1/server/profile",
            json.encodeToString(
                UpdateServerProfileDto.serializer(),
                UpdateServerProfileDto(name, avatarId, avatarHash),
            ),
            token,
        ),
        ServerProfileResponseDto.serializer(),
    )

    suspend fun uploadServerAvatar(bytes: ByteArray, token: String): AvatarResponseDto =
        decodeJson(
            postBytes("/v1/server/avatar", bytes, token, IMAGE_MEDIA_TYPE),
            AvatarResponseDto.serializer(),
        )

    suspend fun fetchServerAvatar(avatarIdHex: String): ByteArray =
        getBytes("/v1/server/avatar/$avatarIdHex", token = null)

    suspend fun uploadGroupAvatar(
        groupIdHex: String,
        bytes: ByteArray,
        token: String,
    ): AvatarResponseDto = decodeJson(
        postBytes("/v1/groups/$groupIdHex/avatars", bytes, token, IMAGE_MEDIA_TYPE),
        AvatarResponseDto.serializer(),
    )

    suspend fun fetchGroupAvatar(
        groupIdHex: String,
        avatarIdHex: String,
        token: String,
    ): ByteArray = getBytes("/v1/groups/$groupIdHex/avatars/$avatarIdHex", token)

    suspend fun deleteAvatar(token: String) {
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/avatars")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            executeBytes(request)
        }
    }

    suspend fun deleteIdentity(
        token: String,
        synaIdHex: String,
        nonceHex: String,
        timestamp: Long,
        signatureHex: String,
    ) {
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(
                DeleteIdentityRequestDto.serializer(),
                DeleteIdentityRequestDto(
                    synaId = synaIdHex,
                    nonce = nonceHex,
                    timestamp = timestamp,
                    signature = signatureHex,
                ),
            )
            val request = Request.Builder()
                .url(baseUrl + "/v1/identity")
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .delete(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            executeBytes(request)
        }
    }

    suspend fun transferServerOwnership(
        token: String,
        synaIdHex: String,
        timestamp: Long,
        nonceHex: String,
        signatureHex: String,
    ): OwnerTransferResponseDto = decodeJson(
        postJson(
            "/v1/owner/transfer",
            json.encodeToString(
                OwnerTransferRequestDto.serializer(),
                OwnerTransferRequestDto(
                    synaId = synaIdHex,
                    timestamp = timestamp,
                    nonce = nonceHex,
                    signature = signatureHex,
                ),
            ),
            token,
        ),
        OwnerTransferResponseDto.serializer(),
    )

    /** Returns the authenticated identity's current relay role. */
    suspend fun me(token: String): MeResponseDto =
        decodeJson(getJson("/v1/me", token), MeResponseDto.serializer())

    suspend fun deleteGroup(groupIdHex: String, token: String) {
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/groups/" + groupIdHex)
                .header("Authorization", "Bearer " + token)
                .delete()
                .build()
            executeBytes(request)
        }
    }

    suspend fun uploadMlsKeyPackages(token: String, packages: List<ByteArray>): Int =
        decodeJson(
            putJsonReturning(
                "/v1/mls/keypackages",
                json.encodeToString(
                    MlsKeyPackageUploadDto.serializer(),
                    MlsKeyPackageUploadDto(packages.map { it.toBase64Url() }),
                ),
                token,
            ),
            MlsKeyPackageCountDto.serializer(),
        ).stored

    suspend fun fetchMlsKeyPackage(token: String, synaIdHex: String): MlsKeyPackageDto =
        decodeJson(
            getJson("/v1/mls/keypackages/$synaIdHex", token),
            MlsKeyPackageDto.serializer(),
        )

    suspend fun sendGroupMlsMessage(
        groupIdHex: String,
        ciphertext: ByteArray,
        epoch: Long,
        kind: String = "application",
        recipientId: String? = null,
        messageId: String? = null,
        token: String,
    ): GroupMessageSendResultDto {
        sendJitter.beforeSend()
        return decodeJson(
            postJson(
                "/v1/groups/$groupIdHex/messages",
                json.encodeToString(
                    GroupMessageSendDto.serializer(),
                    GroupMessageSendDto(
                        ciphertext = ciphertext.toBase64Url(),
                        epoch = epoch,
                        kind = kind,
                        recipientId = recipientId,
                        messageId = messageId,
                    ),
                ),
                token,
            ),
            GroupMessageSendResultDto.serializer(),
        )
    }

    suspend fun fetchGroupMlsMessages(
        groupIdHex: String,
        afterSeq: Long,
        token: String,
        limit: Int = 100,
    ): List<GroupMessageDto> = decodeJson(
        getJson(
            "/v1/groups/$groupIdHex/messages?after_seq=$afterSeq&limit=$limit",
            token,
        ),
        GroupMessageListDto.serializer(),
    ).messages

    /**
     * Fetches one page of the relay's bounded signed membership-event history.
     *
     * The response is metadata only. Callers must verify every event through
     * the Rust core before storing or displaying it.
     */
    suspend fun fetchGroupEventHistory(
        groupIdHex: String,
        afterSeq: Long,
        limit: Int = 100,
        token: String,
    ): GroupEventHistoryDto = decodeJson(
        getJson(
            "/v1/groups/$groupIdHex/events/history?after_event_seq=$afterSeq&limit=$limit",
            token,
        ),
        GroupEventHistoryDto.serializer(),
    )

    suspend fun listMembers(token: String): List<ServerMemberDto> = decodeJson(
        getJson("/v1/members", token),
        ServerMemberListDto.serializer(),
    ).members

    suspend fun listBans(token: String): List<BanDto> = decodeJson(
        getJson("/v1/bans", token),
        BanListDto.serializer(),
    ).bans

    suspend fun createBan(token: String, synaIdHex: String, reason: String?): Boolean =
        decodeJson(
            postJson(
                "/v1/bans",
                json.encodeToString(
                    BanCreateRequestDto.serializer(),
                    BanCreateRequestDto(synaIdHex, reason),
                ),
                token,
            ),
            BanResponseDto.serializer(),
        ).banned

    suspend fun deleteBan(token: String, synaIdHex: String) {
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/bans/" + synaIdHex)
                .header("Authorization", "Bearer " + token)
                .delete()
                .build()
            executeBytes(request)
        }
    }

    suspend fun leaveGroup(
        groupIdHex: String,
        state: ByteArray,
        event: ByteArray,
        token: String,
    ) {
        postJson(
            "/v1/groups/$groupIdHex/leave",
            json.encodeToString(
                GroupMutationDto.serializer(),
                GroupMutationDto(state.toBase64Url(), event.toBase64Url()),
            ),
            token,
        )
    }

    suspend fun sendEnvelope(
        envelopeId: String,
        mailboxIdHex: String,
        envelope: ByteArray,
        token: String,
    ): Long {
        sendJitter.beforeSend()
        val response = decodeJson(
            postJson(
                "/v1/envelopes",
                json.encodeToString(
                    SendRequestDto.serializer(),
                    SendRequestDto(envelopeId, mailboxIdHex, envelope.toBase64Url()),
                ),
                token,
            ),
            SendResponseDto.serializer(),
        )
        return response.seq
    }

    suspend fun fetchEnvelopes(
        mailboxIdHex: String,
        afterSeq: Long,
        token: String,
        limit: Int = 50,
    ): List<FetchedEnvelopeDto> {
        val response = decodeJson(
            getJson("/v1/mailboxes/$mailboxIdHex/envelopes?after_seq=$afterSeq&limit=$limit", token),
            FetchResponseDto.serializer(),
        )
        return response.envelopes
    }

    suspend fun reserveBlob(
        ciphertextSize: Long,
        token: String,
        chunkSize: Int = 0,
        chunkCount: Int = 0,
        ciphertextHash: String? = null,
    ): BlobReservationDto =
        decodeJson(
            postJson(
                "/v1/blobs/reserve",
                json.encodeToString(
                    BlobReserveRequestDto.serializer(),
                    BlobReserveRequestDto(
                        ciphertextSize = ciphertextSize,
                        chunkSize = chunkSize.takeIf { it > 0 },
                        chunkCount = chunkCount.takeIf { it > 0 },
                        ciphertextHash = ciphertextHash,
                    ),
                ),
                token,
            ),
            BlobReservationDto.serializer(),
        )

    /**
     * Uploads one ciphertext chunk. The per-chunk SHA-256 is lowercase hex as
     * required by the resumable blob API.
     */
    suspend fun uploadBlobChunk(
        blobIdHex: String,
        uploadToken: String,
        chunkIndex: Int,
        ciphertext: ByteArray,
        chunkSha256Hex: String,
    ) {
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/blobs/" + blobIdHex + "/chunks/" + chunkIndex)
                .blobUploadAuth(uploadToken)
                .header("X-Syna-Chunk-SHA256", chunkSha256Hex)
                .put(ciphertext.toRequestBody(OCTET_STREAM))
                .build()
            execute(request)
        }
    }

    /** Marks a chunked upload complete after every chunk has been stored. */
    suspend fun completeBlob(blobIdHex: String, uploadToken: String) {
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/blobs/" + blobIdHex + "/complete")
                .blobUploadAuth(uploadToken)
                .post(ByteArray(0).toRequestBody(OCTET_STREAM))
                .build()
            execute(request)
        }
    }

    /**
     * Cancels an unfinished upload reservation and releases its server quota.
     *
     * Both upload-token header forms are sent. The relay answers `204` for a
     * deleted or already absent reservation, `409` when the blob was already
     * committed (or has grants), and `403` for a token that belongs to another
     * blob. The caller treats those as terminal cleanup states.
     */
    suspend fun cancelBlob(blobIdHex: String, uploadToken: String) {
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/blobs/" + blobIdHex)
                .blobUploadAuth(uploadToken)
                .delete()
                .build()
            try {
                cancelClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw apiError(response.code, response.body?.bytes() ?: ByteArray(0))
                    }
                }
            } catch (failure: Exception) {
                throw findTlsPinMismatchCause(failure) ?: failure
            }
        }
    }

    /** Returns the upload state and received-chunk list when the relay supports it. */
    suspend fun blobStatus(blobIdHex: String, uploadToken: String): BlobStatusDto =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/blobs/" + blobIdHex + "/status")
                .blobUploadAuth(uploadToken)
                .get()
                .build()
            decodeJson(execute(request), BlobStatusDto.serializer())
        }

    /** Legacy single-request upload, kept as a fallback for relays without chunks. */
    suspend fun uploadBlobFile(
        blobIdHex: String,
        uploadToken: String,
        ciphertext: File,
        onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> },
    ) {
        withContext(Dispatchers.IO) {
            val body = ProgressFileRequestBody(ciphertext, OCTET_STREAM, onProgress)
            val request = Request.Builder()
                .url(baseUrl + "/v1/blobs/" + blobIdHex)
                .blobUploadAuth(uploadToken)
                .put(body)
                .build()
            try {
                blobClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw apiError(response.code, response.body?.bytes() ?: ByteArray(0))
                    }
                }
            } catch (failure: Exception) {
                throw findTlsPinMismatchCause(failure) ?: failure
            }
        }
    }

    suspend fun grantBlob(blobIdHex: String, recipients: List<String>, token: String) {
        postJson(
            "/v1/blobs/" + blobIdHex + "/grants",
            json.encodeToString(
                BlobGrantRequestDto.serializer(),
                BlobGrantRequestDto(recipients),
            ),
            token,
        )
    }

    /**
     * Streams ciphertext into [target], resuming from the existing file length
     * with a `Range` request. Relays that ignore ranges answer `200`; the
     * partial file is then truncated and restarted. The caller owns [target]
     * and decides whether to delete it after a failure.
     */
    suspend fun downloadBlobToFile(
        blobIdHex: String,
        token: String,
        target: File,
        expectedCiphertextSize: Long,
        onProgress: (received: Long, total: Long) -> Unit = { _, _ -> },
    ) = withContext(Dispatchers.IO) {
        require(expectedCiphertextSize >= 0) { "Invalid blob size." }
        if (target.isFile && target.length() > expectedCiphertextSize) {
            runCatching { target.delete() }
        }
        var offset = if (target.isFile) {
            BlobTransfer.resumeOffset(target.length(), expectedCiphertextSize)
        } else {
            0L
        }
        onProgress(offset, expectedCiphertextSize)
        var attempts = 0
        while (true) {
            if (offset == expectedCiphertextSize) return@withContext
            val request = Request.Builder()
                .url(baseUrl + "/v1/blobs/" + blobIdHex)
                .header("Authorization", "Bearer " + token)
                .apply { if (offset > 0) header("Range", "bytes=$offset-") }
                .get()
                .build()
            try {
                blobClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw apiError(response.code, response.body?.bytes() ?: ByteArray(0))
                    }
                    var append = false
                    if (response.code == 206) {
                        val start = parseContentRangeStart(response.header("Content-Range"))
                            ?: throw IOException("The server omitted the blob range offset.")
                        if (start == offset) {
                            append = offset > 0
                        } else {
                            // The relay resumed at a different offset; restart.
                            offset = 0
                            runCatching { target.delete() }
                            if (start != 0L) {
                                throw IOException("The server returned an unexpected blob range.")
                            }
                        }
                    } else if (offset > 0) {
                        // The relay ignored Range and sent the whole blob.
                        offset = 0
                        runCatching { target.delete() }
                    }
                    val body = response.body
                        ?: throw IOException("The server returned an empty blob response.")
                    target.parentFile?.mkdirs()
                    FileOutputStream(target, append).use { output ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            var received = offset
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (received + read > expectedCiphertextSize) {
                                    throw IOException("The server sent more blob bytes than expected.")
                                }
                                output.write(buffer, 0, read)
                                received += read
                                onProgress(received, expectedCiphertextSize)
                            }
                            output.flush()
                            output.fd.sync()
                            if (received != expectedCiphertextSize) {
                                throw IOException("The blob download ended early.")
                            }
                        }
                    }
                }
                return@withContext
            } catch (failure: ApiException) {
                throw failure
            } catch (failure: Exception) {
                findTlsPinMismatchCause(failure)?.let { throw it }
                if (failure !is IOException) throw failure
                attempts += 1
                offset = if (target.isFile) {
                    target.length().coerceAtMost(expectedCiphertextSize)
                } else {
                    0L
                }
                if (attempts >= 3 || offset >= expectedCiphertextSize) {
                    throw failure
                }
            }
        }
    }

    /** Compatibility helper for callers that still need the whole ciphertext. */
    suspend fun downloadBlob(blobIdHex: String, token: String): ByteArray =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/blobs/" + blobIdHex)
                .header("Authorization", "Bearer " + token)
                .get()
                .build()
            executeBytes(request)
        }

    private fun Request.Builder.blobUploadAuth(uploadToken: String): Request.Builder =
        header("Authorization", "Blob $uploadToken")
            .header("X-Syna-Upload-Token", uploadToken)

    suspend fun createGroup(state: ByteArray, event: ByteArray, token: String): GroupStateResponseDto =
        decodeJson(
            postJson(
                "/v1/groups",
                json.encodeToString(
                    GroupMutationDto.serializer(),
                    GroupMutationDto(state.toBase64Url(), event.toBase64Url()),
                ),
                token,
            ),
            GroupStateResponseDto.serializer(),
        )

    suspend fun updateGroup(
        groupIdHex: String,
        state: ByteArray,
        event: ByteArray,
        token: String,
    ) {
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + "/v1/groups/" + groupIdHex)
                .header("Authorization", "Bearer " + token)
                .put(
                    json.encodeToString(
                        GroupMutationDto.serializer(),
                        GroupMutationDto(state.toBase64Url(), event.toBase64Url()),
                    ).toRequestBody(JSON_MEDIA_TYPE),
                )
                .build()
            execute(request)
        }
    }

    suspend fun getGroup(groupIdHex: String, token: String): GroupStateResponseDto =
        decodeJson(
            getJson("/v1/groups/" + groupIdHex, token),
            GroupStateResponseDto.serializer(),
        )

    suspend fun listGroups(token: String): List<GroupSummaryDto> =
        decodeJson(getJson("/v1/groups", token), GroupListDto.serializer()).groups

    fun openEventSocket(token: String, listener: WebSocketListener): WebSocket {
        val scheme = if (baseUrl.startsWith("https://")) "wss://" else "ws://"
        val host = baseUrl.substringAfter("://")
        val request = Request.Builder()
            .url(scheme + host + "/v1/events")
            .header("Authorization", "Bearer " + token)
            .build()
        return client.newWebSocket(request, listener)
    }

    suspend fun ack(mailboxIdHex: String, upToSeq: Long, token: String) {
        postJson(
            "/v1/mailboxes/$mailboxIdHex/acks",
            json.encodeToString(AckRequestDto.serializer(), AckRequestDto(upToSeq)),
            token,
        )
    }

    /**
     * Registers the device's current UnifiedPush endpoint with this relay.
     *
     * The relay stores at most one endpoint per identity and never returns it.
     * The endpoint is capability material and is never logged here.
     */
    suspend fun registerPush(token: String, endpoint: String, instance: String?) {
        val body = json.encodeToString(
            PushRegistrationRequestDto.serializer(),
            PushRegistrationRequestDto(endpoint = endpoint, instance = instance),
        )
        putJson("/v1/push", body, token)
    }

    /** Removes this identity's wake endpoint from the relay. Idempotent. */
    suspend fun unregisterPush(token: String) {
        deleteRequest("/v1/push", token)
    }

    private suspend fun getJson(path: String, token: String? = null): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + path)
                .apply { if (token != null) header("Authorization", "Bearer $token") }
                .header(SYNA_CAPABILITIES_HEADER, CLIENT_CAPABILITIES)
                .get()
                .build()
            execute(request)
        }

    private suspend fun postJson(path: String, body: String, token: String? = null): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + path)
                .apply { if (token != null) header("Authorization", "Bearer $token") }
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            execute(request)
        }

    private suspend fun postBytes(
        path: String,
        body: ByteArray,
        token: String,
        mediaType: okhttp3.MediaType,
    ): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(baseUrl + path)
            .header("Authorization", "Bearer $token")
            .post(body.toRequestBody(mediaType))
            .build()
        execute(request)
    }

    private suspend fun getBytes(path: String, token: String?): ByteArray =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + path)
                .apply { if (token != null) header("Authorization", "Bearer $token") }
                .get()
                .build()
            executeBytes(request)
        }

    private suspend fun putJson(path: String, body: String, token: String) {
        putJsonReturning(path, body, token)
    }

    private suspend fun deleteRequest(path: String, token: String): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + path)
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            execute(request)
        }

    private suspend fun putJsonReturning(path: String, body: String, token: String): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl + path)
                .header("Authorization", "Bearer $token")
                .header(SYNA_CAPABILITIES_HEADER, CLIENT_CAPABILITIES)
                .put(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            execute(request)
        }

    private fun execute(request: Request): String {
        val bytes = executeBytes(request)
        return bytes.toString(Charsets.UTF_8)
    }

    private fun executeBytes(request: Request): ByteArray {
        try {
            client.newCall(request).execute().use { response ->
                if (response.code in 300..399) {
                    throw ApiException(
                        status = response.code,
                        code = REDIRECT_REFUSED,
                        serverMessage = "The server replied with a redirect. Syna does not " +
                            "follow server redirects.",
                    )
                }
                val body = response.body
                if (!response.isSuccessful) {
                    val errorBytes = body?.let {
                        readBounded(it, MAX_ERROR_BODY_BYTES)
                    } ?: ByteArray(0)
                    throw apiError(
                        response.code,
                        errorBytes,
                        response.header("Retry-After"),
                    )
                }
                if (body == null) return ByteArray(0)
                return readBounded(body, MAX_RESPONSE_BODY_BYTES)
            }
        } catch (failure: Exception) {
            // JSSE and OkHttp wrap trust-manager failures in SSL handshake
            // exceptions. Surface the typed pin mismatch so the repository can
            // offer an explicit, verified rotation instead of a generic TLS error.
            throw findTlsPinMismatchCause(failure) ?: failure
        }
    }

    /**
     * Reads a non-streaming response with a hard bound. Attachments use
     * [downloadBlobToFile]; only JSON, status and avatar responses use this path.
     */
    private fun readBounded(body: okhttp3.ResponseBody, maxBytes: Long): ByteArray {
        val declared = body.contentLength()
        if (declared > maxBytes) {
            throw IOException("The server response is too large.")
        }
        val initial = if (declared in 0..maxBytes) declared.toInt() else 8 * 1024
        val output = ByteArrayOutputStream(initial.coerceAtLeast(64))
        var total = 0L
        body.byteStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    throw IOException("The server response is too large.")
                }
                output.write(buffer, 0, read)
            }
        }
        return output.toByteArray()
    }

    private fun apiError(status: Int, body: ByteArray, retryAfter: String? = null): ApiException {
        val text = body.toString(Charsets.UTF_8)
        val error = runCatching { json.decodeFromString(ErrorDto.serializer(), text) }.getOrNull()
        return ApiException(
            status,
            error?.code ?: "http_$status",
            error?.message ?: text.take(300),
            retryAfterMs = parseRetryAfterMs(retryAfter),
        )
    }

    private fun <T> decodeJson(
        body: String,
        deserializer: kotlinx.serialization.DeserializationStrategy<T>,
    ): T = json.decodeFromString(deserializer, body)

    private companion object {
        val IMAGE_MEDIA_TYPE = "image/jpeg".toMediaType()
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val OCTET_STREAM = "application/octet-stream".toMediaType()
        const val REDIRECT_REFUSED = "redirect_refused"
        const val MAX_ERROR_BODY_BYTES = 64L * 1024
        const val MAX_RESPONSE_BODY_BYTES = 16L * 1024 * 1024
    }
}

/**
 * Streams a file request body from disk with progress. This keeps a whole
 * attachment out of the heap even on the legacy single-PUT fallback.
 */
private class ProgressFileRequestBody(
    private val file: File,
    private val mediaType: MediaType,
    private val onProgress: (sent: Long, total: Long) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType = mediaType

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        val total = file.length()
        var sent = 0L
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                sink.write(buffer, 0, read)
                sent += read
                onProgress(sent, total)
            }
            buffer.fill(0)
        }
    }
}

/** Parses `bytes 100-199/200` into 100, or null when absent/malformed. */
internal fun parseContentRangeStart(value: String?): Long? {
    if (value == null) return null
    val match = Regex("^bytes\\s+(\\d+)-").find(value.trim()) ?: return null
    return match.groupValues[1].toLongOrNull()
}

/**
 * Pins the SHA-256 of the server certificate DER.
 *
 * Hostname verification is intentionally delegated to the fingerprint: the
 * relay's certificate may be issued for a local name while clients connect by
 * LAN IP. Unknown certificates are accepted only when the caller explicitly
 * opts into first-use pinning, and the observed fingerprint must still match
 * the signed server hello before it is trusted.
 */
private class PinnedTrustManager(
    private val pinnedFingerprint: String?,
    private val allowUnknown: Boolean,
    private val host: String,
    private val baseUrl: String,
) : X509TrustManager {
    @Volatile
    var lastFingerprint: String? = null
        private set

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
        throw CertificateException("Client certificates are not used")
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        if (chain.isEmpty()) throw CertificateException("Empty server certificate chain")
        val certificate = chain[0]
        certificate.checkValidity()
        val fingerprint = normalizeTlsFingerprint(
            MessageDigest.getInstance("SHA-256")
                .digest(certificate.encoded)
                .toHex(),
        ) ?: throw CertificateException("The server certificate has no usable fingerprint")
        lastFingerprint = fingerprint
        if (pinnedFingerprint != null) {
            val expected = normalizeTlsFingerprint(pinnedFingerprint)
                ?: throw CertificateException("The pinned TLS fingerprint is not a SHA-256 value")
            if (fingerprint != expected) {
                // Reject before any request is written. The user can review the
                // observed certificate through a credential-free signed probe.
                throw TlsPinMismatchException(
                    expectedFingerprint = expected,
                    observedFingerprint = fingerprint,
                    host = host,
                    baseUrl = baseUrl,
                )
            }
        } else if (!allowUnknown) {
            throw CertificateException("No pinned server TLS fingerprint")
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * Normalizes a server address, defaulting scheme-less input to HTTPS.
 *
 * Explicit `http://` is still accepted for local development, where debug
 * builds allow cleartext traffic. Malformed or non-HTTP schemes are rejected.
 */
fun normalizeServerUrl(input: String): String {
    var value = input.trim()
    if (value.isEmpty()) throw IllegalArgumentException("Enter the server address.")
    if (!value.contains("://")) value = "https://$value"
    val url = value.toHttpUrlOrNull()
        ?: throw IllegalArgumentException("That server address is not valid.")
    if (url.scheme != "http" && url.scheme != "https") {
        throw IllegalArgumentException("Use an https:// server address (or http:// for local development).")
    }
    if (url.query != null || url.fragment != null) {
        throw IllegalArgumentException("The server address cannot include a query or fragment.")
    }
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
        throw IllegalArgumentException("The server address cannot include credentials.")
    }
    if (url.encodedPath != "/" && url.encodedPath.isNotEmpty()) {
        throw IllegalArgumentException("The server address cannot include a path.")
    }
    return url.newBuilder()
        .encodedPath("/")
        .build()
        .toString()
        .trimEnd('/')
}

fun serverDisplayName(baseUrl: String): String {
    val url = baseUrl.toHttpUrlOrNull() ?: return "Syna server"
    val host = url.host
    return if (url.port == 80 || url.port == 443) host else "$host:${url.port}"
}

/**
 * Builds the `GET /v1/server` path for an optional address-change challenge.
 *
 * Ordinary server info calls pass `null` and keep the legacy path and signed
 * transcript. A provided challenge must be exactly 32 hex-encoded bytes; the
 * relay rejects any other length or alphabet with `invalid_challenge`.
 */
internal fun serverInfoPath(challenge: String?): String {
    if (challenge == null) return "/v1/server"
    require(challenge.length == 64 && challenge.all { it.isHexDigit() }) {
        "A server challenge must be exactly 64 hex characters."
    }
    return "/v1/server?challenge=$challenge"
}

/**
 * Checks an optional `challenge` echo from `GET /v1/server`.
 *
 * The hello signature over the client challenge is authoritative, so a server
 * that omits the echo is still acceptable. When the field is present it must be
 * the exact challenge this probe sent; an empty or different echo is rejected.
 */
internal fun serverHelloChallengeEchoMatches(requestedHex: String, echoedHex: String?): Boolean =
    echoedHex == null || echoedHex.equals(requestedHex, ignoreCase = true)

private fun Char.isHexDigit(): Boolean =
    this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

@Serializable
data class BlobReservationDto(
    @SerialName("blob_id") val blobId: String,
    @SerialName("upload_token") val uploadToken: String,
    @SerialName("expires_at") val expiresAt: Long,
)

@Serializable
private data class BlobReserveRequestDto(
    @SerialName("ciphertext_size") val ciphertextSize: Long,
    @SerialName("chunk_size") val chunkSize: Int? = null,
    @SerialName("chunk_count") val chunkCount: Int? = null,
    @SerialName("ciphertext_hash") val ciphertextHash: String? = null,
)

@Serializable
data class BlobStatusDto(
    val state: String = "",
    @SerialName("received_chunks") val receivedChunks: List<Int> = emptyList(),
    val received: List<Int> = emptyList(),
    @SerialName("chunk_count") val chunkCount: Int = 0,
    val complete: Boolean = false,
) {
    val receivedChunkIndexes: List<Int>
        get() = receivedChunks.ifEmpty { received }
}

/**
 * The only safe reactions to a 409 from `POST /complete`.
 *
 * A conflict is never treated as success. [Complete] is used only when the
 * status endpoint reports the blob committed (for example after a concurrent
 * completion). [RetryMissing] carries the exact chunks the relay says it lacks,
 * and [RetainPending] means the upload must stay saved for a later attempt.
 */
internal sealed interface BlobCompletionRecovery {
    data object Complete : BlobCompletionRecovery
    data class RetryMissing(val chunkIndexes: List<Int>) : BlobCompletionRecovery
    data object RetainPending : BlobCompletionRecovery
}

/**
 * Maps a completion conflict and the relay's status reply to a retry decision.
 *
 * Only chunk gaps are recoverable by resending bytes. Conflicts that report
 * different stored bytes or a lost reservation keep the pending upload instead
 * of pretending the attachment was committed.
 */
internal fun planBlobCompletionRecovery(
    status: BlobStatusDto?,
    errorCode: String,
    chunkCount: Int,
    alreadyRetried: Boolean,
): BlobCompletionRecovery {
    if (status == null || chunkCount < 0) return BlobCompletionRecovery.RetainPending
    if (status.complete || status.state.equals("committed", ignoreCase = true)) {
        return BlobCompletionRecovery.Complete
    }
    if (status.chunkCount > 0 && status.chunkCount != chunkCount) {
        return BlobCompletionRecovery.RetainPending
    }
    if (alreadyRetried) return BlobCompletionRecovery.RetainPending
    val received = status.receivedChunkIndexes.toSet()
    val missing = (0 until chunkCount).filterNot { it in received }
    if (missing.isEmpty()) return BlobCompletionRecovery.RetainPending
    return when (errorCode.lowercase()) {
        "missing_chunks", "conflict", "http_409", "" ->
            BlobCompletionRecovery.RetryMissing(missing)
        else -> BlobCompletionRecovery.RetainPending
    }
}

@Serializable
private data class BlobGrantRequestDto(val recipients: List<String>)

@Serializable
private data class DeleteIdentityRequestDto(
    @SerialName("syna_id") val synaId: String,
    val nonce: String,
    val timestamp: Long,
    val signature: String,
    val action: String = "delete",
)

@Serializable
private data class CreateInviteRequestDto(
    @SerialName("expires_in_ms") val expiresInMs: Long? = null,
    @SerialName("max_uses") val maxUses: Int? = null,
)

@Serializable
data class InviteCreatedDto(
    @SerialName("invite_id") val inviteId: String,
    val code: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("max_uses") val maxUses: Int = 1,
    @SerialName("created_at") val createdAt: Long = 0,
)

@Serializable
data class InviteDto(
    @SerialName("invite_id") val inviteId: String,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("expires_at") val expiresAt: Long = 0,
    @SerialName("max_uses") val maxUses: Int = 1,
    val uses: Int = 0,
    val status: String = "",
)

@Serializable
private data class InviteListDto(val invites: List<InviteDto>)

@Serializable
private data class GroupInviteCreateRequestDto(
    @SerialName("expires_in_ms") val expiresInMs: Long? = null,
    @SerialName("max_uses") val maxUses: Int? = null,
)

@Serializable
data class GroupInviteCreatedDto(
    @SerialName("invite_id") val inviteId: String,
    val code: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("max_uses") val maxUses: Int = 1,
    @SerialName("created_at") val createdAt: Long = 0,
)

@Serializable
data class GroupInviteDto(
    @SerialName("invite_id") val inviteId: String,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("expires_at") val expiresAt: Long = 0,
    @SerialName("max_uses") val maxUses: Int = 1,
    val uses: Int = 0,
    val status: String = "",
)

@Serializable
private data class GroupInviteListDto(val invites: List<GroupInviteDto> = emptyList())

@Serializable
private data class GroupInviteRedeemRequestDto(val code: String)

@Serializable
data class GroupInviteRedeemDto(
    @SerialName("group_id") val groupId: String,
    val name: String = "",
    @SerialName("owner_id") val ownerId: String = "",
    @SerialName("request_id") val requestId: String,
    val status: String = "pending",
)

@Serializable
data class GroupJoinRequestDto(
    @SerialName("request_id") val requestId: String,
    @SerialName("group_id") val groupId: String,
    @SerialName("syna_id") val synaId: String,
    @SerialName("invite_id") val inviteId: String = "",
    @SerialName("created_at") val createdAt: Long = 0,
    val status: String = "pending",
    @SerialName("decided_by") val decidedBy: String? = null,
    @SerialName("decided_at") val decidedAt: Long? = null,
)

@Serializable
private data class GroupJoinRequestListDto(
    val requests: List<GroupJoinRequestDto> = emptyList(),
)

@Serializable
data class GroupJoinDecisionDto(
    @SerialName("request_id") val requestId: String,
    @SerialName("syna_id") val synaId: String,
    val status: String,
)

@Serializable
private data class MlsKeyPackageUploadDto(
    val packages: List<String>,
)

@Serializable
private data class MlsKeyPackageCountDto(
    @SerialName("stored") val stored: Int = 0,
)

@Serializable
data class MlsKeyPackageDto(
    @SerialName("package") val packageData: String,
    @SerialName("package_id") val packageId: String = "",
)

@Serializable
data class GroupMessageDto(
    val seq: Long,
    @SerialName("sender_id") val senderId: String = "",
    val epoch: Long = 0,
    val ciphertext: String = "",
    val kind: String = "application",
    @SerialName("recipient_id") val recipientId: String? = null,
    @SerialName("created_at") val createdAt: Long = 0,
)

@Serializable
private data class GroupMessageListDto(
    val messages: List<GroupMessageDto> = emptyList(),
)

@Serializable
private data class GroupMessageSendDto(
    val ciphertext: String,
    val epoch: Long,
    val kind: String = "application",
    @SerialName("recipient_id") val recipientId: String? = null,
    @SerialName("message_id") val messageId: String? = null,
)

@Serializable
data class GroupMessageSendResultDto(
    val seq: Long,
    val duplicate: Boolean = false,
)

@Serializable
private data class BanCreateRequestDto(
    @SerialName("syna_id") val synaId: String,
    val reason: String? = null,
)

@Serializable
data class BanDto(
    @SerialName("syna_id") val synaId: String,
    @SerialName("banned_by") val bannedBy: String = "",
    @SerialName("created_at") val createdAt: Long = 0,
    val reason: String? = null,
)

@Serializable
data class ServerMemberDto(
    @SerialName("syna_id") val synaId: String,
    val role: String = "member",
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("display_name") val displayName: String = "",
    @SerialName("avatar_id") val avatarId: String? = null,
    @SerialName("avatar_hash") val avatarHash: String? = null,
)

@Serializable
private data class ServerMemberListDto(
    val members: List<ServerMemberDto> = emptyList(),
)

@Serializable
private data class BanListDto(val bans: List<BanDto> = emptyList())

@Serializable
private data class BanResponseDto(val banned: Boolean = true)

@Serializable
data class GroupStateResponseDto(
    @SerialName("group_id") val groupId: String,
    val state: String,
    @SerialName("event") val event: String? = null,
    @SerialName("event_actor") val eventActor: String? = null,
    @SerialName("event_actor_public") val eventActorPublic: String? = null,
    @SerialName("updated_at") val updatedAt: Long = 0,
)

/** One signed membership event from the relay event history. */
@Serializable
data class GroupEventDto(
    @SerialName("event_seq") val eventSeq: Long,
    /** Canonical signed group event bytes, base64url without padding. */
    val event: String,
    /** Relay's actor label as lowercase hex; verified against the signature. */
    @SerialName("event_actor") val eventActor: String,
    /** Actor Ed25519 public key, base64url without padding. */
    @SerialName("event_actor_public") val eventActorPublic: String,
    /** Server receipt time in Unix milliseconds. */
    @SerialName("created_at") val createdAt: Long,
)

/** One page of signed membership-event history. */
@Serializable
data class GroupEventHistoryDto(
    val events: List<GroupEventDto>,
    @SerialName("latest_event_seq") val latestEventSeq: Long,
)

@Serializable
data class GroupSummaryDto(
    @SerialName("group_id") val groupId: String,
    val name: String,
    val epoch: Long,
    val revision: Long,
    @SerialName("updated_at") val updatedAt: Long = 0,
    /** MET-01 checkpoint: hash of the latest signed membership event. */
    @SerialName("latest_event_hash") val latestEventHash: String? = null,
)

@Serializable
data class GroupListDto(val groups: List<GroupSummaryDto>)

@Serializable
private data class GroupMutationDto(val state: String, val event: String)
