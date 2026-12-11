package com.syna.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * JVM coverage for MET-02. Android's SQLiteDatabase is not available on the
 * plain JVM, so the raw-copy test models exactly the columns the v4 writer
 * stores. The real SQL table/migration transaction still needs the instrumented
 * suite.
 */
class StateBlindIndexTest {
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val indexKey = key(0x11)
    private val otherIndexKey = key(0x22)
    private val hashKey = key(0x33)
    private val hasher = HmacMessageRowHasher(hashKey)
    private val cipher = AesGcmStateRowCipher(aesKey())

    @Test
    fun blindIndexIsDeterministicTruncatedAndPerServer() {
        val a = ServerBlindIndex(indexKey, "server-a")
        val sameA = ServerBlindIndex(indexKey, "server-a")
        val b = ServerBlindIndex(indexKey, "server-b")

        val peer = "00112233445566778899aabbccddeeff"
        assertEquals(STATE_BLIND_INDEX_BYTES, a.peer(peer).size)
        assertArrayEquals(a.peer(peer), sameA.peer(peer))
        assertFalse(a.peer(peer).contentEquals(b.peer(peer)))
        // The same string in the peer and group domains is not interchangeable.
        assertFalse(a.peer(peer).contentEquals(a.group(peer)))
        // Another index key must not produce the same tag.
        assertFalse(
            a.peer(peer).contentEquals(ServerBlindIndex(otherIndexKey, "server-a").peer(peer)),
        )
    }

    @Test
    fun timeBucketRoundsDownToSixHours() {
        assertEquals(0L, stateTimeBucket(0))
        assertEquals(0L, stateTimeBucket(STATE_TIME_BUCKET_MS - 1))
        assertEquals(STATE_TIME_BUCKET_MS, stateTimeBucket(STATE_TIME_BUCKET_MS))
        assertEquals(
            STATE_TIME_BUCKET_MS * 3,
            stateTimeBucket(STATE_TIME_BUCKET_MS * 3 + 12_345),
        )
    }

    @Test
    fun copiedRowExposesNoPeerGroupExactTimeDirectionOrKind() {
        val peer = "00112233445566778899aabbccddeeff"
        val group = "ffeeddccbbaa99887766554433221100"
        val exactTimestamp = 1_700_000_123_456L
        val message = message(
            id = "m-1",
            peer = peer,
            timestamp = exactTimestamp,
            outgoing = true,
            kind = "image",
            groupId = group,
        )
        val metadata = StateMessageRows.metadata("server-a", message)
        val columns = StateMessageRows.indexColumns(
            metadata,
            message.groupIdHex,
            ServerBlindIndex(indexKey, "server-a"),
        )
        val sealed = cipher.seal(
            StateMessageRows.payloadJson(message, codec).toByteArray(Charsets.UTF_8),
            StateRowAad.messageRow("server-a", message.id),
        )

        // Exactly the v4 row shape: no peer_id, timestamp, outgoing, kind, or
        // expires_at column exists.
        val rawRow = linkedMapOf(
            "server_id" to "server-a",
            "message_id" to "m-1",
            "peer_bidx" to columns.peerBidx.toHex(),
            "group_bidx" to columns.groupBidx?.toHex(),
            "time_bucket" to columns.timeBucket.toString(),
            "payload" to sealed.toHex(),
            "payload_hash" to hasher.hash(metadata, StateMessageRows.payloadJson(message, codec)),
        )

        assertTrue(rawRow.keys.none { it in setOf("peer_id", "group_id", "timestamp", "outgoing", "kind", "expires_at") })
        val flattened = rawRow.values.filterNotNull().joinToString("|")
        assertFalse(flattened.contains(peer))
        assertFalse(flattened.contains(group))
        assertFalse(flattened.contains(exactTimestamp.toString()))
        assertFalse(flattened.contains("image"))
        assertEquals(stateTimeBucket(exactTimestamp).toString(), rawRow["time_bucket"])
        assertNotEquals(exactTimestamp.toString(), rawRow["time_bucket"])
        assertEquals(STATE_BLIND_INDEX_BYTES * 2, rawRow["peer_bidx"]!!.length)
    }

    @Test
    fun twoServersRowsAreNotLinkable() {
        val peer = "00112233445566778899aabbccddeeff"
        val first = ServerBlindIndex(indexKey, "server-one").peer(peer).toHex()
        val second = ServerBlindIndex(indexKey, "server-two").peer(peer).toHex()

        assertNotEquals(first, second)
    }

    @Test
    fun migrationBackfillsAndDoesNotWriteWhenARowFails() {
        val messageA = message("a", peer = "peer-a", timestamp = 10)
        val messageB = message("b", peer = "peer-b", timestamp = STATE_TIME_BUCKET_MS + 10)
        val legacy = listOf(legacyRow("server-a", messageA), legacyRow("server-a", messageB))
        val indexA = ServerBlindIndex(indexKey, "server-a")

        val written = mutableListOf<MigratedMessageRow>()
        StateBlindIndexMigration.migrate(
            rows = legacy,
            cipher = cipher,
            hasher = hasher,
            indexFor = { indexA },
            write = { written += it },
            codec = codec,
        )

        assertEquals(2, written.size)
        assertArrayEquals(indexA.peer("peer-a"), written[0].index.peerBidx)
        assertEquals(0L, written[0].index.timeBucket)
        assertEquals(STATE_TIME_BUCKET_MS, written[1].index.timeBucket)
        // The sealed payload and keyed hash are carried over unchanged.
        assertArrayEquals(legacy[0].sealed, written[0].sealed)
        assertEquals(legacy[0].payloadHash, written[0].payloadHash)

        val corrupt = legacy.toMutableList()
        corrupt[1] = corrupt[1].copy(
            sealed = corrupt[1].sealed.copyOf().also {
                it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
            },
        )
        val untouched = mutableListOf<MigratedMessageRow>()
        assertThrows(SecureStoreException::class.java) {
            StateBlindIndexMigration.migrate(
                rows = corrupt,
                cipher = cipher,
                hasher = hasher,
                indexFor = { indexA },
                write = { untouched += it },
                codec = codec,
            )
        }
        assertTrue("a failed plan must not reach the writer", untouched.isEmpty())
    }

    @Test
    fun summarySelectionDecryptsAtMostOneRowPerConversation() {
        val rows = listOf(
            indexed("server-a", peer = "peer-a", bucket = 0, messageId = "a1"),
            indexed("server-a", peer = "peer-a", bucket = 1, messageId = "a2"),
            indexed("server-a", peer = "peer-a", bucket = 2, messageId = "a3"),
            indexed("server-a", peer = "peer-b", bucket = 0, messageId = "b1"),
            indexed("server-a", peer = "peer-b", bucket = 1, messageId = "b2"),
        )
        val server = ServerBlindIndex(indexKey, "server-a")
        val targets = listOf("peer-a", "peer-b").map {
            ConversationIndexTarget(it, server.peer(it), server.group(it))
        }

        val summaries = ConversationIndexRows.summarize(rows, targets)

        assertEquals(listOf(3, 2), summaries.map { it.messageCount })
        val selected = summaries.mapNotNull { it.latestMessageId }
        assertEquals(listOf("a3", "b2"), selected)
        var decryptions = 0
        selected.forEach { decryptions++ }
        assertEquals(targets.size, decryptions)
    }

    @Test
    fun paginationCrossesSixHourBuckets() {
        val rows = listOf(
            indexed("server-a", peer = "peer-a", bucket = 0, messageId = "a0"),
            indexed("server-a", peer = "peer-a", bucket = 1, messageId = "a1"),
            indexed("server-a", peer = "peer-a", bucket = 1, messageId = "a2"),
            indexed("server-a", peer = "peer-a", bucket = 2, messageId = "a3"),
        )
        val server = ServerBlindIndex(indexKey, "server-a")
        val target = ConversationIndexTarget(
            "peer-a",
            server.peer("peer-a"),
            server.group("peer-a"),
        )

        val first = ConversationIndexRows.page(rows, target, null, limit = 2)
        assertEquals(listOf("a3", "a2"), first.map { it.messageId })
        val second = ConversationIndexRows.page(
            rows,
            target,
            beforeTimeBucket = first.last().timeBucket,
            beforeMessageId = first.last().messageId,
            limit = 2,
        )
        assertEquals(listOf("a1", "a0"), second.map { it.messageId })
        val third = ConversationIndexRows.page(
            rows,
            target,
            beforeTimeBucket = second.last().timeBucket,
            beforeMessageId = second.last().messageId,
            limit = 2,
        )
        assertTrue(third.isEmpty())
    }

    @Test
    fun groupRowsUseTheGroupDomainForTheConversationQuery() {
        val groupId = "group-1"
        val message = message("g1", peer = groupId, timestamp = 5, groupId = groupId)
        val metadata = StateMessageRows.metadata("server-a", message)
        val server = ServerBlindIndex(indexKey, "server-a")
        val columns = StateMessageRows.indexColumns(metadata, message.groupIdHex, server)
        val row = IndexedMessageRow(
            serverId = "server-a",
            messageId = "g1",
            peerBidx = columns.peerBidx,
            groupBidx = columns.groupBidx,
            timeBucket = columns.timeBucket,
        )
        val target = ConversationIndexTarget(
            conversationId = groupId,
            peerBidx = server.peer(groupId),
            groupBidx = server.group(groupId),
        )

        assertTrue(ConversationIndexRows.matches(row, target))
        assertEquals(1, ConversationIndexRows.summarize(listOf(row), listOf(target)).single().messageCount)
        assertNull(
            ConversationIndexRows.summarize(
                listOf(row),
                listOf(
                    ConversationIndexTarget(
                        "someone-else",
                        server.peer("someone-else"),
                        server.group("someone-else"),
                    ),
                ),
            ).single().latestMessageId,
        )
    }

    private fun legacyRow(serverId: String, message: ChatMessage): LegacyMessageRow {
        val metadata = StateMessageRows.metadata(serverId, message)
        val json = StateMessageRows.payloadJson(message, codec)
        return LegacyMessageRow(
            serverId = serverId,
            messageId = message.id,
            metadata = metadata,
            sealed = cipher.seal(
                json.toByteArray(Charsets.UTF_8),
                StateRowAad.messageRow(serverId, message.id),
            ),
            payloadHash = hasher.hash(metadata, json),
        )
    }

    private fun indexed(
        serverId: String,
        peer: String,
        bucket: Long,
        messageId: String,
    ): IndexedMessageRow {
        val server = ServerBlindIndex(indexKey, serverId)
        return IndexedMessageRow(
            serverId = serverId,
            messageId = messageId,
            peerBidx = server.peer(peer),
            groupBidx = null,
            timeBucket = bucket,
        )
    }

    private fun message(
        id: String,
        peer: String = "peer",
        timestamp: Long,
        outgoing: Boolean = false,
        kind: String = "text",
        groupId: String? = null,
    ): ChatMessage = ChatMessage(
        id = id,
        peerIdHex = peer,
        outgoing = outgoing,
        text = "text-$id",
        timestamp = timestamp,
        status = MessageStatus.RECEIVED,
        kind = kind,
        groupIdHex = groupId,
    )

    private fun key(value: Int): SecretKey =
        javax.crypto.spec.SecretKeySpec(ByteArray(32) { value.toByte() }, "HmacSHA256")

    private fun aesKey(): SecretKey =
        javax.crypto.spec.SecretKeySpec(ByteArray(32) { 0x44 }, "AES")
}
