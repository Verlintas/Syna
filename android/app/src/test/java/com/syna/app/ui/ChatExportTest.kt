package com.syna.app.ui

import com.syna.app.data.ChatMessage
import com.syna.app.data.MessageAttachment
import com.syna.app.data.MessageStatus
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatExportTest {
    private val fixedNow = Instant.parse("2026-12-01T14:05:00Z").toEpochMilli()
    private val utc = ZoneOffset.UTC
    private var nextId = 0

    private fun message(
        text: String = "",
        outgoing: Boolean = true,
        kind: String = "text",
        timestamp: Long = Instant.parse("2026-12-01T14:03:22Z").toEpochMilli(),
        attachment: MessageAttachment? = null,
        editedAt: Long? = null,
        expiresAt: Long = 0,
        burnAfterReadMs: Long = 0,
    ): ChatMessage = ChatMessage(
        id = "m${nextId++}",
        peerIdHex = PEER_ID,
        outgoing = outgoing,
        text = text,
        timestamp = timestamp,
        status = if (outgoing) MessageStatus.SENT else MessageStatus.RECEIVED,
        kind = kind,
        attachment = attachment,
        expiresAt = expiresAt,
        burnAfterReadMs = burnAfterReadMs,
        editedAt = editedAt,
    )

    private fun attachment(
        fileName: String?,
        mime: String = "application/octet-stream",
        durationMs: Long? = null,
    ): MessageAttachment = MessageAttachment(
        blobId = "blob-id-secret",
        key = "attachment-key-secret",
        noncePrefix = "nonce-secret",
        plaintextSize = 123,
        ciphertextSize = 456,
        sha256 = "sha256-secret",
        mime = mime,
        fileName = fileName,
        durationMs = durationMs,
    )

    @Test
    fun fileNameUsesSanitizedContactNameAndLocalTimestamp() {
        assertEquals(
            "syna-chat-Alice-20261201-140500.txt",
            chatExportFileName("Alice", fixedNow, utc),
        )
        assertEquals(
            "syna-chat-Alice-Smith-20261201-140500.txt",
            chatExportFileName(" Alice   Smith ", fixedNow, utc),
        )
    }

    @Test
    fun fileNameRemovesPathTraversalControlAndBidiCharacters() {
        val name = chatExportFileName(
            "..\\secret/\u202Eevil\u0000:?.txt",
            fixedNow,
            utc,
        )
        assertEquals("syna-chat-evil-.txt-20261201-140500.txt", name)
        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertFalse(name.contains('\u0000'))
        assertFalse(name.contains('\u202E'))
        assertFalse(name.contains('?'))
        assertFalse(name.contains(':'))
        assertFalse(name.startsWith("."))
    }

    @Test
    fun fileNameFallsBackWhenNothingUsableRemains() {
        assertEquals(
            "syna-chat-chat-20261201-140500.txt",
            chatExportFileName("...", fixedNow, utc),
        )
        assertEquals(
            "syna-chat-chat-20261201-140500.txt",
            chatExportFileName("\u0000\u202E/../", fixedNow, utc),
        )
    }

    @Test
    fun fileNameIsBoundedAndNeverSplitsEmoji() {
        val longName = chatExportFileName("a".repeat(500), fixedNow, utc)
        assertEquals(
            "syna-chat-${"a".repeat(CHAT_EXPORT_NAME_MAX_CHARS)}-20261201-140500.txt",
            longName,
        )
        assertEquals(78, longName.length)

        val emoji = chatExportFileName("😀".repeat(100), fixedNow, utc)
        val base = emoji
            .removePrefix("syna-chat-")
            .removeSuffix("-20261201-140500.txt")
        assertEquals("😀".repeat(CHAT_EXPORT_NAME_MAX_CHARS / 2), base)
        assertTrue(emoji.endsWith(".txt"))
        assertTrue(emoji.length <= 78)
    }

    @Test
    fun lineIncludesLocalTimestampSenderAndText() {
        assertEquals(
            "[2026-12-01 14:03:22] Me: hello",
            formatChatExportLine(message(text = "hello"), "Alice", fixedNow, utc),
        )
        assertEquals(
            "[2026-12-01 14:03:22] Alice: hi",
            formatChatExportLine(
                message(text = "hi", outgoing = false),
                "Alice",
                fixedNow,
                utc,
            ),
        )
    }

    @Test
    fun editedMessageUsesCurrentTextAndMarker() {
        val line = formatChatExportLine(
            message(text = "new text", editedAt = fixedNow - 1_000),
            "Alice",
            fixedNow,
            utc,
        )
        assertEquals("[2026-12-01 14:03:22] Me: new text (edited)", line)
        assertFalse(line!!.contains("old text"))
    }

    @Test
    fun attachmentsExportMetadataOnly() {
        assertEquals(
            "[2026-12-01 14:03:22] Me: [image] cat.jpg",
            formatChatExportLine(
                message(
                    kind = "image",
                    attachment = attachment("cat.jpg", mime = "image/jpeg"),
                ),
                "Alice",
                fixedNow,
                utc,
            ),
        )
        assertEquals(
            "[2026-12-01 14:03:22] Alice: look [file] report.pdf",
            formatChatExportLine(
                message(
                    text = "look",
                    outgoing = false,
                    kind = "file",
                    attachment = attachment("report.pdf", mime = "application/pdf"),
                ),
                "Alice",
                fixedNow,
                utc,
            ),
        )
        assertEquals(
            "[2026-12-01 14:03:22] Me: [voice] 0:12",
            formatChatExportLine(
                message(
                    kind = "voice",
                    attachment = attachment(
                        fileName = "note.m4a",
                        mime = "audio/mp4",
                        durationMs = 12_000,
                    ),
                ),
                "Alice",
                fixedNow,
                utc,
            ),
        )
    }

    @Test
    fun controlBodiesBlankMessagesAndExpiredMessagesAreSkipped() {
        val now = fixedNow
        listOf("profile", "reaction", "edit", "control", "receipt", "typing").forEach { kind ->
            assertNull(
                "kind=$kind",
                formatChatExportLine(message(text = "control", kind = kind), "Alice", now, utc),
            )
        }
        assertNull(formatChatExportLine(message(text = "   "), "Alice", now, utc))
        assertNull(
            formatChatExportLine(
                message(text = "gone", expiresAt = now - 1),
                "Alice",
                now,
                utc,
            ),
        )
        assertNull(
            formatChatExportLine(
                message(
                    text = "burned",
                    timestamp = now - 25L * 60 * 60 * 1000,
                    burnAfterReadMs = 60_000,
                ),
                "Alice",
                now,
                utc,
            ),
        )
    }

    @Test
    fun transcriptHasHeaderOldestFirstAndNoAttachmentSecrets() {
        val older = message(text = "older", timestamp = Instant.parse("2026-12-01T14:04:00Z").toEpochMilli())
        val newer = message(
            text = "newer",
            outgoing = false,
            timestamp = Instant.parse("2026-12-01T14:04:30Z").toEpochMilli(),
        )
        val output = ByteArrayOutputStream()
        writeChatExport(
            output = output,
            contactName = "Alice",
            synaId = "abcde-fghij",
            messages = listOf(newer, older),
            exportedAtMs = fixedNow,
            zone = utc,
        )
        val lines = output.toString(Charsets.UTF_8.name()).lineSequence().toList()

        assertEquals("Syna chat export", lines[0])
        assertEquals(CHAT_EXPORT_WARNING, lines[1])
        assertEquals("Exported at: 2026-12-01 14:05:00", lines[2])
        assertEquals("Contact: Alice", lines[3])
        assertEquals("Syna ID: abcde-fghij", lines[4])
        assertEquals("", lines[5])
        assertTrue(lines[6].endsWith("Me: older"))
        assertTrue(lines[7].endsWith("Alice: newer"))
        assertTrue(lines.indexOfFirst { it.contains("older") } <
            lines.indexOfFirst { it.contains("newer") })

        val transcript = lines.joinToString("\n")
        assertFalse(transcript.contains("attachment-key-secret"))
        assertFalse(transcript.contains("blob-id-secret"))
        assertFalse(transcript.contains("nonce-secret"))
        assertFalse(transcript.contains("sha256-secret"))
        assertFalse(transcript.contains("http://"))
        assertFalse(transcript.contains("https://"))
    }

    @Test
    fun exportCarriesAnExplicitPlaintextWarning() {
        val output = ByteArrayOutputStream()
        writeChatExport(
            output = output,
            contactName = "Alice",
            synaId = "abcde-fghij",
            messages = listOf(message(text = "hi")),
            exportedAtMs = fixedNow,
            zone = utc,
        )
        val lines = output.toString(Charsets.UTF_8.name()).lineSequence().toList()
        assertTrue(lines.contains(CHAT_EXPORT_WARNING))
        assertTrue(CHAT_EXPORT_WARNING.contains("UNENCRYPTED"))
        assertTrue(CHAT_EXPORT_WARNING.contains("no keys, tokens"))
    }

    private companion object {
        const val PEER_ID = "0123456789abcdef0123456789abcdef"
    }
}
