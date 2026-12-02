package com.syna.app.ui

import com.syna.app.data.ChatMessage
import com.syna.app.data.MessageAttachment
import com.syna.app.data.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaIndexTest {
    private fun message(
        id: String,
        timestamp: Long,
        text: String = "",
        kind: String = "text",
        attachment: MessageAttachment? = null,
    ) = ChatMessage(
        id = id,
        peerIdHex = "peer",
        outgoing = false,
        text = text,
        timestamp = timestamp,
        status = MessageStatus.RECEIVED,
        kind = kind,
        attachment = attachment,
    )

    private fun attachment(mime: String, name: String) = MessageAttachment(
        blobId = "blob-$name",
        key = "key",
        noncePrefix = "nonce",
        plaintextSize = 2048,
        ciphertextSize = 2112,
        sha256 = "sha256",
        mime = mime,
        fileName = name,
    )

    @Test
    fun attachmentsSplitImagesFromFilesAndVoiceNewestFirst() {
        val messages = listOf(
            message("text", 500, text = "hello"),
            message("image-old", 100, kind = "image", attachment = attachment("image/jpeg", "old.jpg")),
            message("file", 200, kind = "file", attachment = attachment("application/pdf", "notes.pdf")),
            message("voice", 250, kind = "voice", attachment = attachment("audio/mp4", "voice.m4a")),
            message("image-new", 400, kind = "image", attachment = attachment("image/png", "new.png")),
        )

        assertEquals(
            listOf("image-new", "image-old"),
            imageAttachments(messages).map { it.id },
        )
        assertEquals(
            listOf("voice", "file"),
            fileAttachments(messages).map { it.id },
        )
    }

    @Test
    fun imageMimeDetectedWhenKindIsGeneric() {
        val messages = listOf(
            message("by-mime", 100, kind = "file", attachment = attachment("image/webp", "photo.webp")),
            message("voice", 200, kind = "voice", attachment = attachment("audio/mp4", "voice.m4a")),
        )

        assertEquals(listOf("by-mime"), imageAttachments(messages).map { it.id })
        assertEquals(listOf("voice"), fileAttachments(messages).map { it.id })
    }

    @Test
    fun expiredMessagesAreExcludedFromMediaAndLinks() {
        val expiredImage = message(
            "expired-image",
            10,
            kind = "image",
            attachment = attachment("image/jpeg", "old.jpg"),
        ).copy(expiresAt = 20)
        val expiredLink = message("expired-link", 15, text = "https://example.com/old")
            .copy(expiresAt = 20)
        val liveImage = message(
            "live-image",
            30,
            kind = "image",
            attachment = attachment("image/png", "new.png"),
        )
        val liveLink = message("live-link", 40, text = "https://example.com/new")
        val messages = listOf(expiredImage, expiredLink, liveImage, liveLink)

        assertEquals(listOf("live-image"), imageAttachments(messages).map { it.id })
        assertTrue(fileAttachments(messages).isEmpty())
        assertEquals(listOf("https://example.com/new"), extractLinks(messages))
    }

    @Test
    fun linksAreDeduplicatedNewestFirstAndTrailingPunctuationIsTrimmed() {
        val messages = listOf(
            message(
                "old",
                100,
                text = "Old https://example.com/old and https://example.com/shared.",
            ),
            message("middle", 200, text = "Again https://example.com/shared"),
            message(
                "new",
                300,
                text = "New https://example.com/new and HTTPS://Example.com/Case",
            ),
        )

        assertEquals(
            listOf(
                "https://example.com/new",
                "HTTPS://Example.com/Case",
                "https://example.com/shared",
                "https://example.com/old",
            ),
            extractLinks(messages),
        )
    }

    @Test
    fun linksCapAtTwelveByDefaultAndHonorCustomLimit() {
        val messages = (0 until 15).map { index ->
            message("m$index", index.toLong(), text = "https://example.com/$index")
        }

        assertEquals(
            (14 downTo 3).map { "https://example.com/$it" },
            extractLinks(messages),
        )
        assertEquals(
            listOf("https://example.com/14", "https://example.com/13"),
            extractLinks(messages, limit = 2),
        )
        assertTrue(extractLinks(messages, limit = 0).isEmpty())
    }

    @Test
    fun linksKeepBalancedParenthesesAndIgnoreOtherSchemes() {
        val messages = listOf(
            message(
                "links",
                100,
                text = "See (https://example.com/wiki/Foo_(bar)), and " +
                    "https://example.com/path?q=1. Also mailto:test@example.com, " +
                    "ftp://example.com/file and http://",
            ),
        )

        assertEquals(
            listOf(
                "https://example.com/wiki/Foo_(bar)",
                "https://example.com/path?q=1",
            ),
            extractLinks(messages),
        )
    }
}
