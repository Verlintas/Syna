package com.syna.app.data

import kotlinx.serialization.json.Json
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Local metadata indexing scheme (MET-02).
 *
 * Message JSON is sealed with AES-GCM, but the row table still needs to find a
 * conversation and page it without decrypting the whole history. The database
 * therefore stores:
 *
 *  - `peer_bidx` / `group_bidx`: the first 8 bytes of
 *    `HMAC-SHA256(server-subkey, domain || id)`, where the subkey is
 *    `HMAC-SHA256(index-key, "Syna/state/blind-index/v1" || server_id)`. The raw
 *    peer/group id stays inside the AES-GCM payload.
 *  - `time_bucket`: the exact timestamp rounded down to six hours. The exact
 *    timestamp also stays inside the payload.
 *
 * The index key is a non-exportable Keystore HMAC key, separate from the state
 * data key and from the message-row hash key. Because the subkey is bound to
 * the clear `server_id`, the same peer on two servers produces unrelated
 * indexes.
 *
 * ## Leakage and false positives
 *
 * Truncation to 64 bits is deliberate: a SQLite index over 32-byte MACs costs
 * more and leaks no less useful ordering. Equality is still observable, so a
 * copied database reveals which rows belong to the same conversation, how many
 * messages it contains, and how many messages fall in each six-hour bucket.
 * Direction, kind, read state, and expiry are inside the payload and are not
 * indexed. Two different conversations collide with probability about
 * `2^-64` per comparison; a store with `n` conversations has a birthday
 * collision probability around `n^2 / 2^65` (roughly 3·10^-15 for one million
 * conversations). A collision only merges two conversation buckets in a local
 * query; it does not reveal either id.
 *
 * Six-hour buckets intentionally hide exact timing at the cost of ordering
 * within a bucket. The chat list uses the newest bucket (and message id as an
 * arbitrary tie-breaker); scrolling pages by bucket. Search is limited to the
 * open conversation or a recent window because there is no searchable
 * encryption.
 */
internal const val STATE_BLIND_INDEX_DOMAIN = "Syna/state/blind-index/v1"
internal const val STATE_BLIND_INDEX_VERSION = "1"
internal const val STATE_BLIND_INDEX_BYTES = 8
internal const val STATE_TIME_BUCKET_MS = 6L * 60L * 60L * 1000L

private const val HMAC_ALGORITHM = "HmacSHA256"

internal fun stateTimeBucket(timestamp: Long): Long =
    Math.floorDiv(timestamp, STATE_TIME_BUCKET_MS) * STATE_TIME_BUCKET_MS

/**
 * Per-server blind-index derivation. Holds a derived 32-byte subkey, not the
 * Keystore key, so a caller cannot use it outside this server's rows.
 */
internal class ServerBlindIndex(key: SecretKey, private val serverId: String) {
    private val serverKey: SecretKeySpec = SecretKeySpec(
        hmac(key, STATE_BLIND_INDEX_DOMAIN, "server", serverId),
        HMAC_ALGORITHM,
    )

    fun peer(peerId: String): ByteArray =
        hmac(serverKey, STATE_BLIND_INDEX_DOMAIN, "peer", peerId)
            .copyOf(STATE_BLIND_INDEX_BYTES)

    fun group(groupId: String): ByteArray =
        hmac(serverKey, STATE_BLIND_INDEX_DOMAIN, "group", groupId)
            .copyOf(STATE_BLIND_INDEX_BYTES)

    fun columns(metadata: MessageRowMetadata, groupIdHex: String?): MessageIndexColumns =
        MessageIndexColumns(
            peerBidx = peer(metadata.peerId),
            groupBidx = groupIdHex
                ?.takeIf { it.isNotBlank() }
                ?.let(::group),
            timeBucket = stateTimeBucket(metadata.timestamp),
        )
}

/** The three index columns written for one message row. */
internal data class MessageIndexColumns(
    val peerBidx: ByteArray,
    val groupBidx: ByteArray?,
    val timeBucket: Long,
) {
    fun sameAs(other: MessageIndexColumns): Boolean =
        timeBucket == other.timeBucket &&
            peerBidx.contentEquals(other.peerBidx) &&
            when {
                groupBidx == null && other.groupBidx == null -> true
                groupBidx == null || other.groupBidx == null -> false
                else -> groupBidx.contentEquals(other.groupBidx)
            }
}

/** One message row read only through its index columns. */
internal data class IndexedMessageRow(
    val serverId: String,
    val messageId: String,
    val peerBidx: ByteArray,
    val groupBidx: ByteArray?,
    val timeBucket: Long,
)

/** A conversation the caller wants summarized; both indexes are supplied. */
internal data class ConversationIndexTarget(
    val conversationId: String,
    val peerBidx: ByteArray,
    val groupBidx: ByteArray,
)

/** Index-only summary of one conversation. */
internal data class ConversationIndexSummary(
    val conversationId: String,
    val messageCount: Int,
    val latestMessageId: String?,
    val latestTimeBucket: Long?,
)

/**
 * Pure index selection used by the database layer and by JVM tests. The
 * database reads only index columns, then decrypts exactly one payload per
 * conversation for the preview.
 */
internal object ConversationIndexRows {
    fun matches(row: IndexedMessageRow, target: ConversationIndexTarget): Boolean =
        row.peerBidx.contentEquals(target.peerBidx) ||
            (row.groupBidx != null && row.groupBidx.contentEquals(target.groupBidx))

    fun summarize(
        rows: List<IndexedMessageRow>,
        targets: List<ConversationIndexTarget>,
    ): List<ConversationIndexSummary> = targets.map { target ->
        var count = 0
        var latest: IndexedMessageRow? = null
        rows.forEach { row ->
            if (!matches(row, target)) return@forEach
            count++
            val current = latest
            if (current == null ||
                row.timeBucket > current.timeBucket ||
                (row.timeBucket == current.timeBucket && row.messageId > current.messageId)
            ) {
                latest = row
            }
        }
        ConversationIndexSummary(
            conversationId = target.conversationId,
            messageCount = count,
            latestMessageId = latest?.messageId,
            latestTimeBucket = latest?.timeBucket,
        )
    }

    /**
     * One page of a conversation, newest bucket first. `beforeTimeBucket` is
     * exclusive so a caller can pass the oldest bucket of the previous page.
     */
    fun page(
        rows: List<IndexedMessageRow>,
        target: ConversationIndexTarget,
        beforeTimeBucket: Long?,
        beforeMessageId: String? = null,
        limit: Int,
    ): List<IndexedMessageRow> {
        if (limit <= 0) return emptyList()
        return rows.asSequence()
            .filter { matches(it, target) }
            .filter { row ->
                when {
                    beforeTimeBucket == null -> true
                    row.timeBucket < beforeTimeBucket -> true
                    row.timeBucket > beforeTimeBucket -> false
                    beforeMessageId == null -> false
                    else -> row.messageId < beforeMessageId
                }
            }
            .sortedWith(
                compareByDescending<IndexedMessageRow> { it.timeBucket }
                    .thenByDescending { it.messageId },
            )
            .take(limit)
            .toList()
    }
}

/** A pre-v4 message row carrying the old plaintext metadata columns. */
internal data class LegacyMessageRow(
    val serverId: String,
    val messageId: String,
    val metadata: MessageRowMetadata,
    val sealed: ByteArray,
    val payloadHash: String,
)

/** A message row moved to the v4 index columns without re-encryption. */
internal data class MigratedMessageRow(
    val serverId: String,
    val messageId: String,
    val index: MessageIndexColumns,
    val sealed: ByteArray,
    val payloadHash: String,
)

/**
 * Converts legacy plaintext-index message rows to blind indexes.
 *
 * The plan is computed completely before the caller writes anything. Any
 * decrypt, JSON, metadata, or index failure throws, so the database migration's
 * single transaction (live rows + snapshot rows + markers) rolls back.
 */
internal object StateBlindIndexMigration {
    fun plan(
        rows: List<LegacyMessageRow>,
        cipher: AesGcmStateRowCipher,
        hasher: MessageRowHasher,
        indexFor: (String) -> ServerBlindIndex,
        codec: Json = stateStorageCodec,
    ): List<MigratedMessageRow> = rows.map { row ->
        try {
            val plaintext = cipher.open(
                row.sealed,
                StateRowAad.messageRow(row.serverId, row.messageId),
            )
            val json = try {
                plaintext.toString(Charsets.UTF_8)
            } finally {
                plaintext.fill(0)
            }
            // A pre-v3 database may still carry the old unkeyed SHA-256 hash,
            // so this pass checks the plaintext metadata but not the stored
            // digest; the keyed-hash migration runs immediately afterwards on
            // the v4 rows.
            val message = StateMessageRows.decodeMessageIgnoringHash(
                metadata = row.metadata,
                json = json,
                codec = codec,
            )
            MigratedMessageRow(
                serverId = row.serverId,
                messageId = row.messageId,
                index = indexFor(row.serverId).columns(row.metadata, message.groupIdHex),
                sealed = row.sealed,
                payloadHash = row.payloadHash,
            )
        } catch (failure: Exception) {
            if (failure is SecureStoreException) throw failure
            throw SecureStoreException(
                "Could not read a message row during the metadata index migration.",
                failure,
            )
        }
    }

    /**
     * Applies a fully built plan only when counts match. Tests use this with a
     * recording writer to model the database's all-or-nothing transaction.
     */
    fun migrate(
        rows: List<LegacyMessageRow>,
        cipher: AesGcmStateRowCipher,
        hasher: MessageRowHasher,
        indexFor: (String) -> ServerBlindIndex,
        write: (List<MigratedMessageRow>) -> Unit,
        codec: Json = stateStorageCodec,
    ) {
        val migrated = plan(rows, cipher, hasher, indexFor, codec)
        if (migrated.size != rows.size) {
            throw SecureStoreException(
                "The Syna metadata index migration lost message rows; the database was not changed.",
            )
        }
        write(migrated)
    }
}

private fun hmac(key: SecretKey, vararg fields: String): ByteArray {
    val mac = Mac.getInstance(HMAC_ALGORITHM)
    mac.init(key)
    fields.forEach { field ->
        mac.update(field.toByteArray(Charsets.UTF_8))
        mac.update(0)
    }
    return mac.doFinal()
}
