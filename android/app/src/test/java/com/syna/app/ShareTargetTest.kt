package com.syna.app

import com.syna.app.data.Contact
import com.syna.app.data.GroupMemberRecord
import com.syna.app.data.PersistedState
import com.syna.app.data.Phase
import com.syna.app.data.StoredGroup
import com.syna.app.data.StoredIdentity
import com.syna.app.data.UiSnapshot
import com.syna.app.ui.MAX_SHARED_ATTACHMENT_BYTES
import com.syna.app.ui.MAX_SHARED_DISPLAY_NAME_CHARS
import com.syna.app.ui.MAX_SHARED_TEXT_BYTES
import com.syna.app.ui.MAX_SHARED_TEXT_SCALARS
import com.syna.app.ui.MAX_SHARED_URI_CHARS
import com.syna.app.ui.SharedAttachmentKind
import com.syna.app.ui.ShareAttachmentRules
import com.syna.app.ui.ShareReadiness
import com.syna.app.ui.ShareTargetInbox
import com.syna.app.ui.ShareTextRules
import com.syna.app.ui.SharedPayload
import com.syna.app.ui.SharedText
import com.syna.app.ui.shareReadiness
import com.syna.app.ui.shareTargets
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareTargetTest {
    private val owner = "aa".repeat(16)
    private val bob = "bb".repeat(16)

    private fun extract(
        text: CharSequence?,
        action: String? = ShareTextRules.ACTION_SEND,
        type: String? = ShareTextRules.MIME_TYPE_TEXT_PLAIN,
        subject: CharSequence? = null,
        clip: CharSequence? = null,
    ) = ShareTextRules.extract(
        action = action,
        mimeType = type,
        text = text,
        subject = subject,
        clipText = clip,
    )

    private val contentUri = "content://com.example.provider/share/1"

    private fun extractAttachment(
        uri: String? = contentUri,
        type: String? = "image/png",
        action: String? = ShareTextRules.ACTION_SEND,
        resolved: String? = null,
    ) = ShareAttachmentRules.extract(
        action = action,
        mimeType = type,
        streamUri = uri,
        resolvedMimeType = resolved,
    )

    @Test
    fun blankTextIsRejected() {
        assertNull(extract(null))
        assertNull(extract(""))
        assertNull(extract("   \n\t "))
        assertNull(extract(text = "", subject = "Only a subject"))
    }

    @Test
    fun onlySendActionWithTextPlainIsAccepted() {
        assertNull(extract("hello", action = "android.intent.action.SEND_MULTIPLE"))
        assertNull(extract("hello", action = "android.intent.action.VIEW"))
        assertNull(extract("hello", action = null))
        assertNull(extract("hello", type = null))
        assertNull(extract("hello", type = "application/octet-stream"))
        assertNull(extract("hello", type = "text/html"))
        assertEquals("hello", extract("hello", type = "text/plain; charset=utf-8")?.text)
        assertEquals("hello", extract("hello", type = " TEXT/PLAIN ")?.text)
    }

    @Test
    fun subjectIsIgnoredInsteadOfPrefixed() {
        val shared = extract(
            text = "The actual body",
            subject = "A title that must not become a prefix",
        )
        assertEquals("The actual body", shared?.text)
        assertFalse(shared?.text.orEmpty().contains("title"))
        assertNull(
            extract(text = "", subject = "A title with no body"),
        )
    }

    @Test
    fun clipTextIsFallbackOnly() {
        assertEquals("from clip", extract(text = null, clip = "from clip")?.text)
        assertEquals("from clip", extract(text = "   ", clip = "from clip")?.text)
        assertEquals("from extra", extract(text = "from extra", clip = "from clip")?.text)
        assertNull(
            extract(
                text = null,
                action = "android.intent.action.SEND_MULTIPLE",
                clip = "from clip",
            ),
        )
        assertNull(extract(text = null, type = "image/png", clip = "from clip"))
    }

    @Test
    fun surroundingWhitespaceIsTrimmed() {
        val shared = extract(text = "  hello world \n")!!
        assertEquals("hello world", shared.text)
        assertFalse(shared.truncated)
    }

    @Test
    fun oversizedAsciiIsTruncatedToTheScalarLimit() {
        val shared = extract(text = "a".repeat(9_000))!!
        assertEquals(MAX_SHARED_TEXT_SCALARS, shared.text.length)
        assertEquals(MAX_SHARED_TEXT_SCALARS, shared.text.codePointCount(0, shared.text.length))
        assertTrue(shared.text.toByteArray(StandardCharsets.UTF_8).size <= MAX_SHARED_TEXT_BYTES)
        assertTrue(shared.truncated)
    }

    @Test
    fun astralTextIsTruncatedOnTheByteLimitWithoutSplittingPairs() {
        val emoji = "\uD83D\uDE00"
        val shared = extract(text = emoji.repeat(5_000))!!
        assertEquals(4_000, shared.text.codePointCount(0, shared.text.length))
        assertEquals(MAX_SHARED_TEXT_BYTES, shared.text.toByteArray(StandardCharsets.UTF_8).size)
        assertTrue(shared.text.last().isLowSurrogate())
        assertTrue(shared.truncated)
    }

    @Test
    fun mixedTextAlsoStaysInsideTheMessageUtf16Limit() {
        val text = "\uD83D\uDE00".repeat(3_000) + "a".repeat(4_000)
        val shared = extract(text = text)!!
        assertEquals(MAX_SHARED_TEXT_SCALARS, shared.text.length)
        assertEquals(5_000, shared.text.codePointCount(0, shared.text.length))
        assertTrue(shared.text.toByteArray(StandardCharsets.UTF_8).size <= MAX_SHARED_TEXT_BYTES)
        assertTrue(shared.truncated)
    }

    @Test
    fun loneSurrogatesAreReplaced() {
        val shared = extract(text = "ok \uD800")!!
        assertEquals("ok \uFFFD", shared.text)
        assertEquals(6, shared.text.toByteArray(StandardCharsets.UTF_8).size)
        assertFalse(shared.truncated)
    }

    @Test
    fun targetsExcludeHiddenContactsAndLeftGroups() {
        val joinedGroup = "cc".repeat(16)
        val leftGroup = "dd".repeat(16)
        val serverId = "ab".repeat(16)
        val state = PersistedState(
            serverIdHex = serverId,
            contacts = listOf(
                Contact(bob, "syna:bbb", "Bob"),
                Contact("ee".repeat(16), "syna:eee", "Hidden", hidden = true),
            ),
            groups = listOf(
                StoredGroup(
                    groupIdHex = joinedGroup,
                    name = "Core Team",
                    epoch = 1,
                    revision = 1,
                    membershipHashHex = "ff".repeat(32),
                    ownerIdHex = owner,
                    members = listOf(GroupMemberRecord(owner, "owner")),
                    state = "",
                ),
                StoredGroup(
                    groupIdHex = leftGroup,
                    name = "Left Behind",
                    epoch = 1,
                    revision = 1,
                    membershipHashHex = "11".repeat(32),
                    ownerIdHex = owner,
                    members = listOf(GroupMemberRecord(owner, "owner")),
                    state = "",
                    left = true,
                ),
            ),
        )
        val targets = shareTargets(state)
        assertEquals(listOf("Bob", "Core Team"), targets.map { it.name })
        assertEquals(listOf(false, true), targets.map { it.isGroup })
        assertTrue(targets.all { it.serverIdHex == serverId })
        assertFalse(targets.any { it.conversationId == leftGroup })
        assertFalse(targets.any { it.name == "Hidden" })
    }

    @Test
    fun readinessNeedsIdentityServerAndCompletedOnboarding() {
        val identity = StoredIdentity(
            signingSeed = "seed",
            dhSecret = "secret",
            identityDoc = "doc",
        )
        val readyState = PersistedState(
            identity = identity,
            onboardingComplete = true,
            serverUrl = "https://relay.example",
            serverIdHex = "aa".repeat(32),
            token = "token",
        )
        assertEquals(
            ShareReadiness.READY,
            shareReadiness(UiSnapshot(phase = Phase.READY, state = readyState)),
        )
        assertEquals(
            ShareReadiness.NEEDS_SETUP,
            shareReadiness(
                UiSnapshot(phase = Phase.READY, state = readyState.copy(token = "")),
            ),
        )
        assertEquals(
            ShareReadiness.NEEDS_SETUP,
            shareReadiness(
                UiSnapshot(
                    phase = Phase.READY,
                    state = readyState.copy(identity = null),
                ),
            ),
        )
        assertEquals(
            ShareReadiness.NEEDS_SETUP,
            shareReadiness(
                UiSnapshot(phase = Phase.ONBOARDING, state = PersistedState()),
            ),
        )
        assertEquals(
            ShareReadiness.LOADING,
            shareReadiness(UiSnapshot(phase = Phase.LOADING)),
        )
        assertEquals(
            ShareReadiness.UNAVAILABLE,
            shareReadiness(UiSnapshot(phase = Phase.FATAL, state = readyState)),
        )
    }

    @Test
    fun attachmentRequiresSendActionAndAnAllowedMimeType() {
        assertNull(extractAttachment(action = "android.intent.action.SEND_MULTIPLE"))
        assertNull(extractAttachment(action = "android.intent.action.VIEW"))
        assertNull(extractAttachment(action = null))
        assertNull(extractAttachment(type = null))
        assertNull(extractAttachment(type = "text/plain"))
        assertNull(extractAttachment(type = "text/html"))
        assertNull(extractAttachment(type = "application/x-msdownload"))
        assertNull(extractAttachment(type = "application/vnd.android.package-archive"))
        assertNull(extractAttachment(type = "image/"))

        val image = extractAttachment(type = "image/png; charset=binary")
        assertEquals(SharedAttachmentKind.IMAGE, image?.kind)
        assertEquals("image/png", image?.mimeType)

        val file = extractAttachment(type = " APPLICATION/PDF ")
        assertEquals(SharedAttachmentKind.FILE, file?.kind)
        assertEquals("application/pdf", file?.mimeType)

        val wildcard = extractAttachment(type = "image/*")
        assertEquals(SharedAttachmentKind.IMAGE, wildcard?.kind)
        assertEquals("image/*", wildcard?.mimeType)
    }

    @Test
    fun resolvedMimeTypeMustAgreeWithTheSharedKind() {
        assertEquals(
            SharedAttachmentKind.IMAGE,
            extractAttachment(type = "image/png", resolved = "image/jpeg")?.kind,
        )
        assertEquals(
            "image/jpeg",
            extractAttachment(type = "image/*", resolved = "image/jpeg")?.mimeType,
        )
        assertNull(extractAttachment(type = "*/*", resolved = "image/webp"))
        assertNull(extractAttachment(type = "*/*"))
        assertNull(extractAttachment(type = "image/png", resolved = "application/pdf"))
        assertNull(extractAttachment(type = "application/pdf", resolved = "image/png"))
        assertNull(extractAttachment(type = "application/pdf", resolved = "application/x-msdownload"))
    }

    @Test
    fun onlyContentUrisAreAccepted() {
        assertNull(extractAttachment(uri = null))
        assertNull(extractAttachment(uri = ""))
        assertNull(extractAttachment(uri = "   "))
        assertNull(extractAttachment(uri = "file:///sdcard/Download/cat.png"))
        assertNull(extractAttachment(uri = "file://com.example.provider/share/1"))
        assertNull(extractAttachment(uri = "https://example.com/cat.png"))
        assertNull(extractAttachment(uri = "content://"))
        assertNull(extractAttachment(uri = "content:///share/1"))
        assertNull(extractAttachment(uri = "content://user@authority/share/1"))
        assertNull(extractAttachment(uri = "content://authority/share/1#fragment"))
        assertNull(extractAttachment(uri = "content://authority/share 1"))
        assertNull(extractAttachment(uri = "content://authority/share\n1"))
        assertNull(extractAttachment(uri = "content://authority/\u0000"))
        assertNull(
            extractAttachment(
                uri = "content://authority/" + "a".repeat(MAX_SHARED_URI_CHARS),
            ),
        )
        assertEquals(contentUri, extractAttachment(uri = " $contentUri ")?.uri)
        assertEquals(
            "content://com.google.android.apps.photos.contentprovider/-1/1/" +
                "content%3A%2F%2Fmedia%2Fimages%2F1/ORIGINAL/NONE/image%2Fjpeg/123",
            extractAttachment(
                uri = "content://com.google.android.apps.photos.contentprovider/-1/1/" +
                    "content%3A%2F%2Fmedia%2Fimages%2F1/ORIGINAL/NONE/image%2Fjpeg/123",
            )?.uri,
        )
    }

    @Test
    fun displayNamesAreBoundedAndStrippedOfControls() {
        assertNull(ShareAttachmentRules.sanitizeDisplayName(null))
        assertNull(ShareAttachmentRules.sanitizeDisplayName("  \n\t "))
        assertNull(ShareAttachmentRules.sanitizeDisplayName("\u200B\u202E"))
        assertEquals(
            "photo 1.png",
            ShareAttachmentRules.sanitizeDisplayName("  photo\n1.png  "),
        )
        val longName = ShareAttachmentRules.sanitizeDisplayName("a".repeat(500))!!
        assertEquals(MAX_SHARED_DISPLAY_NAME_CHARS, longName.length)

        val image = extractAttachment()!!
        assertEquals("Image", ShareAttachmentRules.previewLabel(image))
        assertEquals(
            "Image · cat.png",
            ShareAttachmentRules.previewLabel(image.copy(displayName = "cat.png")),
        )
        val file = extractAttachment(type = "application/pdf")!!
        assertEquals(
            "File · report.pdf",
            ShareAttachmentRules.previewLabel(file.copy(displayName = "report.pdf")),
        )
    }

    @Test
    fun attachmentSizeBoundMatchesTheRepositoryLimit() {
        assertTrue(ShareAttachmentRules.isAllowedAttachmentSize(null))
        assertTrue(ShareAttachmentRules.isAllowedAttachmentSize(-1))
        assertTrue(ShareAttachmentRules.isAllowedAttachmentSize(0))
        assertTrue(ShareAttachmentRules.isAllowedAttachmentSize(MAX_SHARED_ATTACHMENT_BYTES))
        assertFalse(ShareAttachmentRules.isAllowedAttachmentSize(MAX_SHARED_ATTACHMENT_BYTES + 1))
    }

    @Test
    fun inboxHoldsTextOrOneAttachmentAndDiscardClearsIt() {
        try {
            ShareTargetInbox.offer(SharedPayload.Text(SharedText("hello")))
            assertTrue(ShareTargetInbox.pending.value is SharedPayload.Text)

            val image = extractAttachment()!!
            ShareTargetInbox.offer(SharedPayload.Attachment(image))
            val current = ShareTargetInbox.pending.value
            assertTrue(current is SharedPayload.Attachment)
            assertEquals(
                SharedAttachmentKind.IMAGE,
                (current as SharedPayload.Attachment).attachment.kind,
            )

            val file = extractAttachment(type = "application/pdf")!!
            ShareTargetInbox.offer(SharedPayload.Attachment(file))
            assertEquals(
                SharedAttachmentKind.FILE,
                (ShareTargetInbox.pending.value as SharedPayload.Attachment).attachment.kind,
            )
        } finally {
            ShareTargetInbox.discard()
        }
        assertNull(ShareTargetInbox.pending.value)
    }
}
