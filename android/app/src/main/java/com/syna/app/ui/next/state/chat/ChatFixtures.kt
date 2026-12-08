package com.syna.app.ui.next.state.chat

import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import java.time.Instant
import java.time.ZoneId

/**
 * Deterministic review fixtures.
 *
 * The fixtures are intentionally adversarial: 600+ character messages, every
 * attachment kind, every delivery state, edit/reply/reaction combinations, a
 * burn timer, group system events, a failed transfer and enough messages to
 * scroll. They are not a fake data layer; milestone 4 replaces them with the
 * repository projection.
 */
object ChatFixtures {
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private fun at(nowMs: Long, daysAgo: Long, hour: Int, minute: Int): Long =
        Instant.ofEpochMilli(nowMs)
            .atZone(zone)
            .minusDays(daysAgo)
            .withHour(hour)
            .withMinute(minute)
            .withSecond(0)
            .withNano(0)
            .toInstant()
            .toEpochMilli()

    private const val LONG_MESSAGE =
        "The migration plan is finally settled. I moved the relay keys to the new " +
            "hardware token on Tuesday, rotated the TLS pin, and wrote down every step " +
            "in the runbook so we are not improvising at two in the morning again. The " +
            "only open question is whether the standby node should keep the old pin for " +
            "one more release window. I lean towards no: the overlap adds a second valid " +
            "certificate path and that is exactly what the pin rotation check is supposed " +
            "to prevent. If you agree, I will remove the old entry after the next backup, " +
            "then send the signed checklist to Priya so she can verify the second half."

    private const val SECOND_LONG_MESSAGE =
        "Also, the invite flow now explains what happens before anyone joins: the group " +
            "name, the member count and the fact that the invite expires. That one extra " +
            "screen removed most of the confused messages we were getting. I still want to " +
            "test it at 200% font on the smallest phone we have, because the buttons were " +
            "tight when the explanation wrapped to five lines."

    private fun reaction(emoji: String, count: Int, self: Boolean = false) =
        ReactionUi(emoji = emoji, count = count, selfReacted = self)

    fun directChat(nowMs: Long = System.currentTimeMillis()): ChatUiState {
        val messages = listOf(
            ChatMessageUi(
                id = "direct-01",
                senderId = "mara",
                senderName = "Mara Voss",
                senderInitials = "MV",
                outgoing = false,
                timestampMs = at(nowMs, 2, 18, 42),
                content = MessageContent.Text(
                    "Did the relay come back after the rotation? I lost the status page " +
                        "for a minute and then everything looked normal.",
                ),
                delivery = DeliveryState.READ,
            ),
            ChatMessageUi(
                id = "direct-02",
                senderId = "self",
                senderName = "You",
                senderInitials = "YO",
                outgoing = true,
                timestampMs = at(nowMs, 2, 18, 45),
                content = MessageContent.Text(
                    "It did. New pin, same endpoint. I am keeping the old node idle " +
                        "until the weekend.",
                ),
                delivery = DeliveryState.READ,
            ),
            ChatMessageUi(
                id = "direct-03",
                senderId = "mara",
                senderName = "Mara Voss",
                senderInitials = "MV",
                outgoing = false,
                timestampMs = at(nowMs, 2, 18, 47),
                content = MessageContent.Voice(
                    durationMs = 47_000L,
                    waveform = listOf(
                        0.18f, 0.42f, 0.66f, 0.31f, 0.72f, 0.55f, 0.22f, 0.48f,
                        0.81f, 0.62f, 0.29f, 0.51f, 0.73f, 0.44f, 0.25f, 0.58f,
                        0.69f, 0.38f, 0.19f, 0.47f, 0.63f, 0.35f, 0.52f, 0.76f,
                        0.41f, 0.23f, 0.56f, 0.68f, 0.33f, 0.49f, 0.71f, 0.27f,
                    ),
                    transcript = "Check the standby node before the weekend, not after.",
                ),
                delivery = DeliveryState.READ,
                reactions = listOf(reaction("👍", 1, self = true)),
            ),
            ChatMessageUi(
                id = "direct-04",
                senderId = "self",
                senderName = "You",
                senderInitials = "YO",
                outgoing = true,
                timestampMs = at(nowMs, 1, 9, 12),
                content = MessageContent.Text(
                    "Morning. I wrote the whole rotation down so the next one is boring.",
                ),
                delivery = DeliveryState.READ,
            ),
            ChatMessageUi(
                id = "direct-05",
                senderId = "mara",
                senderName = "Mara Voss",
                senderInitials = "MV",
                outgoing = false,
                timestampMs = at(nowMs, 1, 9, 16),
                content = MessageContent.Image(
                    caption = "The new rack, finally labelled.",
                    aspectRatio = 4f / 3f,
                    seed = 7,
                ),
                delivery = DeliveryState.READ,
            ),
            ChatMessageUi(
                id = "direct-06",
                senderId = "self",
                senderName = "You",
                senderInitials = "YO",
                outgoing = true,
                timestampMs = at(nowMs, 1, 9, 21),
                content = MessageContent.Text(LONG_MESSAGE),
                delivery = DeliveryState.READ,
                editedAtMs = at(nowMs, 1, 9, 26),
                reply = ReplySnippet(
                    messageId = "direct-05",
                    senderName = "Mara Voss",
                    preview = "The new rack, finally labelled.",
                    outgoing = false,
                ),
                reactions = listOf(
                    reaction("🔥", 3, self = true),
                    reaction("✅", 2),
                ),
            ),
            ChatMessageUi(
                id = "direct-07",
                senderId = "mara",
                senderName = "Mara Voss",
                senderInitials = "MV",
                outgoing = false,
                timestampMs = at(nowMs, 1, 9, 34),
                content = MessageContent.File(
                    fileName = "rotation-runbook-final.pdf",
                    mime = "application/pdf",
                    bytes = 2_412_544L,
                    caption = "Signed copy for the archive.",
                ),
                delivery = DeliveryState.READ,
                transfer = AttachmentTransfer.READY,
                pinned = true,
                reply = ReplySnippet(
                    messageId = "direct-06",
                    senderName = "You",
                    preview = "…the overlap adds a second valid certificate path…",
                    outgoing = true,
                ),
            ),
            ChatMessageUi(
                id = "direct-08",
                senderId = "self",
                senderName = "You",
                senderInitials = "YO",
                outgoing = true,
                timestampMs = at(nowMs, 1, 9, 38),
                content = MessageContent.Media(
                    title = "rack-walkthrough.mp4",
                    durationMs = 92_000L,
                    caption = "Thirty seconds on the new cabling.",
                    seed = 11,
                ),
                delivery = DeliveryState.DELIVERED,
                transfer = AttachmentTransfer.DOWNLOADING,
                transferProgress = 0.34f,
                reactions = listOf(reaction("👀", 1)),
            ),
            ChatMessageUi(
                id = "direct-09",
                senderId = "self",
                senderName = "You",
                senderInitials = "YO",
                outgoing = true,
                timestampMs = at(nowMs, 1, 9, 40),
                content = MessageContent.Text(SECOND_LONG_MESSAGE),
                delivery = DeliveryState.FAILED,
                failedReason = "No route to the relay. The message is saved locally.",
                reactions = listOf(reaction("😮", 1, self = true)),
            ),
            ChatMessageUi(
                id = "direct-10",
                senderId = "self",
                senderName = "You",
                senderInitials = "YO",
                outgoing = true,
                timestampMs = at(nowMs, 1, 9, 41),
                content = MessageContent.File(
                    fileName = "font-audit-320dp.zip",
                    mime = "application/zip",
                    bytes = 884_736L,
                ),
                delivery = DeliveryState.QUEUED,
                transfer = AttachmentTransfer.READY,
            ),
            ChatMessageUi(
                id = "direct-11",
                senderId = "mara",
                senderName = "Mara Voss",
                senderInitials = "MV",
                outgoing = false,
                timestampMs = at(nowMs, 0, 8, 58),
                content = MessageContent.Text(
                    "One more thing before I forget: the burn timer on the recovery " +
                        "codes is set to one day. Do not open the message until you are " +
                        "at the machine.",
                ),
                delivery = DeliveryState.READ,
                burn = BurnUi(
                    afterReadMs = 86_400_000L,
                    remainingMs = 86_400_000L,
                    revealed = true,
                ),
            ),
            ChatMessageUi(
                id = "direct-12",
                senderId = "mara",
                senderName = "Mara Voss",
                senderInitials = "MV",
                outgoing = false,
                timestampMs = at(nowMs, 0, 9, 2),
                content = MessageContent.Text(
                    "Recovery codes enclosed. Tap once to reveal; the copy burns 24 " +
                        "hours after it is opened.",
                ),
                delivery = DeliveryState.READ,
                burn = BurnUi(
                    afterReadMs = 86_400_000L,
                    remainingMs = 21_000L,
                    revealed = false,
                ),
            ),
            ChatMessageUi(
                id = "direct-13",
                senderId = "self",
                senderName = "You",
                senderInitials = "YO",
                outgoing = true,
                timestampMs = at(nowMs, 0, 9, 5),
                content = MessageContent.Voice(
                    durationMs = 12_000L,
                    waveform = listOf(
                        0.31f, 0.63f, 0.48f, 0.77f, 0.36f, 0.58f, 0.82f, 0.44f,
                        0.22f, 0.54f, 0.69f, 0.39f, 0.61f, 0.28f, 0.49f, 0.73f,
                    ),
                ),
                delivery = DeliveryState.SENT,
            ),
            ChatMessageUi(
                id = "direct-14",
                senderId = "mara",
                senderName = "Mara Voss",
                senderInitials = "MV",
                outgoing = false,
                timestampMs = at(nowMs, 0, 9, 8),
                content = MessageContent.Text(
                    "Good. I will be at the desk in twenty minutes.",
                ),
                delivery = DeliveryState.READ,
                reactions = listOf(reaction("❤️", 2, self = true)),
            ),
        )

        return ChatUiState(
            conversationId = "direct-mara",
            kind = ChatKind.DIRECT,
            header = ChatHeaderUi(
                title = "Mara Voss",
                initials = "MV",
                subtitle = "online",
                presence = ChatPresence.ONLINE,
                verified = true,
                avatarSeed = 3,
            ),
            messages = messages,
            pinned = PinnedBannerUi(
                messageId = "direct-07",
                senderName = "Mara Voss",
                preview = "rotation-runbook-final.pdf · Signed copy for the archive.",
                pinnedCount = 3,
                pinnedBy = "You",
            ),
            typing = TypingUi(names = listOf("Mara")),
            composer = ComposerUiState(
                hint = "Message Mara",
                burnAfterReadMs = 0L,
            ),
            burnAfterReadMs = 0L,
            unreadAfterMessageId = "direct-10",
            capabilities = ChatCapabilities(canCall = true, canVideo = true),
            empty = null,
        )
    }

    fun emptyDirectChat(): ChatUiState = directChat().copy(
        messages = emptyList(),
        systemEvents = emptyList(),
        pinned = null,
        typing = TypingUi(),
        unreadAfterMessageId = null,
        composer = ComposerUiState(hint = "Message Mara"),
        empty = ChatEmptyUi(
            kind = ChatEmptyKind.NEW_CONVERSATION,
            title = "No messages yet",
            body = "This conversation is end-to-end encrypted. Send the first " +
                "message, a photo or a voice note to begin.",
            actionLabel = "Say hello",
        ),
    )

    fun emptySearchChat(): ChatUiState = directChat().copy(
        search = ChatSearchUiState(open = true, query = "keys that do not exist"),
    )

    fun longBurnChat(): ChatUiState = directChat().copy(
        conversationId = "direct-burn",
        composer = ComposerUiState(
            hint = "Message Mara",
            burnAfterReadMs = 3_600_000L,
            pending = listOf(
                PendingAttachmentUi(
                    id = "pending-1",
                    name = "recovery-codes.txt",
                    mime = "text/plain",
                    bytes = 4_096L,
                    option = AttachmentOption.FILE,
                    progress = 0.62f,
                ),
                PendingAttachmentUi(
                    id = "pending-2",
                    name = "rack-photo.jpg",
                    mime = "image/jpeg",
                    bytes = 1_824_000L,
                    option = AttachmentOption.PHOTO,
                    failed = true,
                ),
            ),
            reply = ReplyTargetUi(
                messageId = "direct-12",
                senderName = "Mara Voss",
                preview = "Recovery codes enclosed. Tap once to reveal…",
            ),
        ),
    )

    fun groupChat(nowMs: Long = System.currentTimeMillis()): GroupUiState {
        val members = listOf(
            GroupMemberUi("self", "You", "YO", GroupRole.ADMIN, online = true, isSelf = true),
            GroupMemberUi("mara", "Mara Voss", "MV", GroupRole.OWNER, online = true, verified = true),
            GroupMemberUi("theo", "Theo Lang", "TL", GroupRole.ADMIN, online = true),
            GroupMemberUi("june", "June Park", "JP", GroupRole.MEMBER, online = true),
            GroupMemberUi("priya", "Priya Nair", "PN", GroupRole.MEMBER, online = false, verified = true),
            GroupMemberUi("sam", "Sam Ortiz", "SO", GroupRole.MEMBER, online = false),
            GroupMemberUi("alex", "Alex Reed", "AR", GroupRole.MEMBER, online = false),
            GroupMemberUi("nia", "Nia Bell", "NB", GroupRole.MEMBER, online = false),
        )
        val messages = listOf(
            ChatMessageUi(
                id = "group-01",
                senderId = "mara",
                senderName = "Mara Voss",
                senderInitials = "MV",
                outgoing = false,
                timestampMs = at(nowMs, 1, 17, 10),
                content = MessageContent.Text(
                    "Planning note for tomorrow: we open the new relay at 09:00, " +
                        "then keep the old one warm until June signs off.",
                ),
                delivery = DeliveryState.READ,
                pinned = true,
                reactions = listOf(reaction("👍", 4, self = true)),
            ),
            ChatMessageUi(
                id = "group-02",
                senderId = "june",
                senderName = "June Park",
                senderInitials = "JP",
                outgoing = false,
                timestampMs = at(nowMs, 1, 17, 13),
                content = MessageContent.Text(
                    "I can be on the call from 08:45. I will watch the pin and the " +
                        "first delivery receipts.",
                ),
                delivery = DeliveryState.READ,
            ),
            ChatMessageUi(
                id = "group-03",
                senderId = "self",
                senderName = "You",
                senderInitials = "YO",
                outgoing = true,
                timestampMs = at(nowMs, 1, 17, 15),
                content = MessageContent.Media(
                    title = "cutover-checklist.mp4",
                    durationMs = 58_000L,
                    caption = "Two-minute checklist, no audio needed.",
                    seed = 21,
                ),
                delivery = DeliveryState.READ,
                reactions = listOf(reaction("👀", 3), reaction("✅", 2)),
            ),
            ChatMessageUi(
                id = "group-04",
                senderId = "theo",
                senderName = "Theo Lang",
                senderInitials = "TL",
                outgoing = false,
                timestampMs = at(nowMs, 1, 17, 20),
                content = MessageContent.File(
                    fileName = "relay-rollback.sh",
                    mime = "text/x-shellscript",
                    bytes = 18_842L,
                    caption = "The rollback script, now idempotent.",
                ),
                delivery = DeliveryState.READ,
                transfer = AttachmentTransfer.NONE,
            ),
            ChatMessageUi(
                id = "group-05",
                senderId = "priya",
                senderName = "Priya Nair",
                senderInitials = "PN",
                outgoing = false,
                timestampMs = at(nowMs, 0, 8, 12),
                content = MessageContent.Text(SECOND_LONG_MESSAGE),
                delivery = DeliveryState.READ,
                reply = ReplySnippet(
                    messageId = "group-03",
                    senderName = "You",
                    preview = "cutover-checklist.mp4 · Two-minute checklist…",
                    outgoing = true,
                ),
                reactions = listOf(reaction("😂", 2), reaction("🙏", 1)),
            ),
            ChatMessageUi(
                id = "group-06",
                senderId = "nia",
                senderName = "Nia Bell",
                senderInitials = "NB",
                outgoing = false,
                timestampMs = at(nowMs, 0, 8, 18),
                content = MessageContent.Voice(
                    durationMs = 68_000L,
                    waveform = listOf(
                        0.24f, 0.55f, 0.73f, 0.41f, 0.66f, 0.31f, 0.58f, 0.79f,
                        0.46f, 0.27f, 0.62f, 0.51f, 0.34f, 0.71f, 0.43f, 0.29f,
                        0.57f, 0.68f, 0.36f, 0.49f,
                    ),
                    transcript = "The new invite screen looks good on my phone. Nothing clipped at the largest font.",
                ),
                delivery = DeliveryState.READ,
            ),
            ChatMessageUi(
                id = "group-07",
                senderId = "self",
                senderName = "You",
                senderInitials = "YO",
                outgoing = true,
                timestampMs = at(nowMs, 0, 8, 26),
                content = MessageContent.Text(
                    "Perfect. I will pin the checklist and send the invite link to " +
                        "the on-call channel once the migration window closes.",
                ),
                delivery = DeliveryState.READ,
                editedAtMs = at(nowMs, 0, 8, 28),
            ),
            ChatMessageUi(
                id = "group-08",
                senderId = "sam",
                senderName = "Sam Ortiz",
                senderInitials = "SO",
                outgoing = false,
                timestampMs = at(nowMs, 0, 9, 1),
                content = MessageContent.Text(
                    "Relay is up. First receipt came through in 180 ms.",
                ),
                delivery = DeliveryState.READ,
                reactions = listOf(reaction("🎉", 6, self = true)),
            ),
        )
        val events = listOf(
            ChatSystemEventUi(
                id = "event-create",
                timestampMs = at(nowMs, 12, 11, 0),
                kind = SystemEventKind.CREATED,
                actorName = "Mara Voss",
            ),
            ChatSystemEventUi(
                id = "event-add-june",
                timestampMs = at(nowMs, 3, 15, 22),
                kind = SystemEventKind.ADDED,
                actorName = "Mara Voss",
                targetName = "June Park",
            ),
            ChatSystemEventUi(
                id = "event-role",
                timestampMs = at(nowMs, 1, 16, 40),
                kind = SystemEventKind.ROLE_CHANGED,
                actorName = "Mara Voss",
                targetName = "You",
                detail = "admin",
            ),
        )
        val chat = ChatUiState(
            conversationId = "group-night-shift",
            kind = ChatKind.GROUP,
            header = ChatHeaderUi(
                title = "Night Shift",
                initials = "NS",
                subtitle = "8 members · 4 online",
                presence = ChatPresence.ONLINE,
                isGroup = true,
                memberCount = members.size,
                verified = false,
                encrypted = true,
                avatarSeed = 8,
            ),
            messages = messages,
            systemEvents = events,
            pinned = PinnedBannerUi(
                messageId = "group-01",
                senderName = "Mara Voss",
                preview = "Planning note for tomorrow: we open the new relay at 09:00…",
                pinnedCount = 2,
                pinnedBy = "Mara Voss",
            ),
            typing = TypingUi(names = listOf("Theo", "June")),
            composer = ComposerUiState(hint = "Message Night Shift"),
            unreadAfterMessageId = "group-05",
            capabilities = ChatCapabilities(canCall = false, canVideo = false),
        )
        return GroupUiState(
            groupId = "group-night-shift",
            name = "Night Shift",
            initials = "NS",
            description = "Relay operations, release windows and the occasional " +
                "photo of a very tidy rack.",
            members = members,
            invites = listOf(
                GroupInviteUi(
                    id = "invite-1",
                    code = "NIGHT-4F2K",
                    link = "https://syna.chat/join/NIGHT-4F2K",
                    createdAtMs = at(nowMs, 2, 12, 0),
                    expiresAtMs = at(nowMs, -5, 12, 0),
                    usesLeft = 4,
                ),
                GroupInviteUi(
                    id = "invite-0",
                    code = "NIGHT-9QX1",
                    link = "https://syna.chat/join/NIGHT-9QX1",
                    createdAtMs = at(nowMs, 20, 9, 0),
                    expiresAtMs = null,
                    usesLeft = null,
                    revoked = true,
                ),
            ),
            events = events,
            chat = chat,
            permissions = GroupPermissionsUi(
                canInvite = true,
                canCreateInvite = true,
                canEditInfo = true,
                canRemoveMembers = true,
                canPromoteMembers = true,
                canTransferOwnership = false,
                canLeave = true,
                canManageInvites = true,
            ),
            ownerId = "mara",
            selfId = "self",
            createdAtMs = at(nowMs, 12, 11, 0),
            muted = false,
            avatarSeed = 8,
        )
    }

    /**
     * A second group fixture where the signed-in user is the owner. It exists to
     * exercise the transfer/promotion actions that must not appear for an admin.
     */
    fun groupChatAsOwner(nowMs: Long = System.currentTimeMillis()): GroupUiState {
        val base = groupChat(nowMs)
        val members = base.members.map { member ->
            when (member.id) {
                "self" -> member.copy(role = GroupRole.OWNER)
                "mara" -> member.copy(role = GroupRole.ADMIN)
                else -> member
            }
        }
        return base.copy(
            members = members,
            ownerId = "self",
            permissions = base.permissions.copy(canTransferOwnership = true),
            chat = base.chat.copy(
                header = base.chat.header.copy(initials = "NS"),
            ),
        )
    }

    fun settings(): SettingsUiState = SettingsUiState(
        displayName = "Mara Voss",
        initials = "MV",
        synaId = "syna:7f3a9c2e14b8d005",
        serverName = "origin.syna.chat",
        appearance = SynaAppearance.DEEP_GREY,
        accent = SynaAccent.RAINBOW,
        interfaceScale = 0.9f,
        messageScale = 1f,
        reducedMotion = false,
        wallpaper = WallpaperUi(WallpaperStyle.WARM, intensity = 0.55f, seed = 4),
        privacy = PrivacySettingsUi(
            readReceipts = true,
            typingIndicators = true,
            shareLastSeen = false,
            screenshotProtection = true,
            appLockEnabled = true,
            appLockTimeoutMs = 60_000L,
            blockUnknown = true,
            linkPreviews = false,
            disappearingDefaultMs = 604_800_000L,
            blockedCount = 2,
        ),
        notifications = NotificationSettingsUi(
            enabled = true,
            messageLevel = NotificationLevel.ALL,
            groupLevel = NotificationLevel.MENTIONS,
            previews = false,
            sound = true,
            vibration = true,
            quietHoursEnabled = true,
            quietStart = "22:30",
            quietEnd = "07:00",
            pushHealthy = true,
            pushStatus = "Connected · relay-push",
        ),
        devices = listOf(
            LinkedDeviceUi(
                id = "dev-1",
                name = "Pixel 9",
                platform = "Android 16",
                lastActiveMs = System.currentTimeMillis(),
                location = "Local device",
                current = true,
                verified = true,
            ),
            LinkedDeviceUi(
                id = "dev-2",
                name = "MacBook Air",
                platform = "Syna Desktop",
                lastActiveMs = System.currentTimeMillis() - 2 * 3_600_000L,
                location = "Home",
                verified = true,
            ),
            LinkedDeviceUi(
                id = "dev-3",
                name = "Work laptop",
                platform = "Syna Desktop",
                lastActiveMs = System.currentTimeMillis() - 6 * 86_400_000L,
                location = "Office",
                verified = false,
            ),
        ),
        storage = StorageUsageUi(
            messagesBytes = 42L * 1_048_576L,
            mediaBytes = 386L * 1_048_576L,
            filesBytes = 118L * 1_048_576L,
            cacheBytes = 64L * 1_048_576L,
            attachmentCount = 318,
        ),
        versionName = "0.1.3",
        versionCode = 1_030L,
        buildType = "uinext",
    )

    fun about(): AboutUiState {
        val settings = settings()
        return AboutUiState(
            versionName = settings.versionName,
            versionCode = settings.versionCode,
            buildType = settings.buildType,
            channel = "Next UI · milestone 3",
            synaId = settings.synaId,
            serverName = settings.serverName,
            security = SecuritySummaryUi(
                serverOperator = "origin.syna.chat",
                protocolVersion = "Syna MLS · v1",
                safetyNumber = "83 190 442 771 016 558 203 941 670 228",
                verifiedDevices = 2,
                totalDevices = 3,
            ),
            libraries = listOf(
                AboutLibraryUi("Jetpack Compose", "Interface", "Apache-2.0"),
                AboutLibraryUi("Kotlin & Coroutines", "Language and concurrency", "Apache-2.0"),
                AboutLibraryUi("Backdrop", "Glass optics", "Apache-2.0"),
                AboutLibraryUi("ZXing", "QR encoding and scanning", "Apache-2.0"),
                AboutLibraryUi("OkHttp", "Transport", "Apache-2.0"),
                AboutLibraryUi("UnifiedPush", "Push without Google services", "Apache-2.0"),
            ),
            links = listOf(
                AboutLinkUi("Privacy policy", "What the relay can and cannot see", "https://syna.chat/privacy"),
                AboutLinkUi("Security overview", "Keys, sessions and verification", "https://syna.chat/security"),
                AboutLinkUi("Source code", "Client and protocol", "https://github.com/syna-chat"),
            ),
            diagnosticId = "diag-4f7a-9c2e-14b8-d005",
            buildTimestamp = "2026-12-07T09:41:00Z",
        )
    }

    fun mediaViewer(initialIndex: Int = 0, failure: Boolean = false): MediaViewerUiState {
        val items = listOf(
            MediaItemUi(
                id = "media-1",
                kind = MediaItemKind.PHOTO,
                title = "Rack, labelled",
                subtitle = "Photo · 1600 × 1200",
                senderName = "Mara Voss",
                timestampMs = System.currentTimeMillis() - 86_400_000L,
                bytes = 1_824_000L,
                mime = "image/jpeg",
                width = 1600,
                height = 1200,
                seed = 7,
            ),
            MediaItemUi(
                id = "media-2",
                kind = MediaItemKind.PHOTO,
                title = "Cable tray",
                subtitle = "Photo · 1200 × 1600",
                senderName = "Theo Lang",
                timestampMs = System.currentTimeMillis() - 86_400_000L,
                bytes = 1_224_000L,
                mime = "image/jpeg",
                width = 1200,
                height = 1600,
                seed = 12,
            ),
            MediaItemUi(
                id = "media-3",
                kind = MediaItemKind.VIDEO,
                title = "rack-walkthrough.mp4",
                subtitle = "Video · 1:32",
                senderName = "You",
                timestampMs = System.currentTimeMillis() - 86_000_000L,
                bytes = 24_180_000L,
                mime = "video/mp4",
                width = 1920,
                height = 1080,
                durationMs = 92_000L,
                seed = 11,
                isFavorite = true,
            ),
            MediaItemUi(
                id = "media-4",
                kind = MediaItemKind.PHOTO,
                title = "New rack, finally labelled",
                subtitle = "Photo · 1440 × 1080",
                senderName = "Mara Voss",
                timestampMs = System.currentTimeMillis() - 3_600_000L,
                bytes = 2_048_000L,
                mime = "image/jpeg",
                width = 1440,
                height = 1080,
                seed = 19,
                availableLocally = false,
            ),
            MediaItemUi(
                id = "media-5",
                kind = MediaItemKind.PHOTO,
                title = "Pin board",
                subtitle = "Photo · 1080 × 1440",
                senderName = "June Park",
                timestampMs = System.currentTimeMillis() - 3_000_000L,
                bytes = 1_612_000L,
                mime = "image/jpeg",
                width = 1080,
                height = 1440,
                seed = 23,
                availableLocally = false,
            ),
            MediaItemUi(
                id = "media-6",
                kind = MediaItemKind.FILE,
                title = "rotation-runbook-final.pdf",
                subtitle = "PDF · 2.3 MB",
                senderName = "Mara Voss",
                timestampMs = System.currentTimeMillis() - 86_400_000L,
                bytes = 2_412_544L,
                mime = "application/pdf",
                width = 0,
                height = 0,
                seed = 3,
            ),
            MediaItemUi(
                id = "media-7",
                kind = MediaItemKind.FILE,
                title = "relay-rollback.sh",
                subtitle = "Shell script · 18.4 KB",
                senderName = "Theo Lang",
                timestampMs = System.currentTimeMillis() - 82_000_000L,
                bytes = 18_842L,
                mime = "text/x-shellscript",
                width = 0,
                height = 0,
                seed = 5,
            ),
        )
        val transfers = mutableMapOf(
            "media-3" to MediaTransferUi(MediaTransferState.IDLE),
            "media-4" to MediaTransferUi(MediaTransferState.DOWNLOADING, 0.42f),
            "media-5" to if (failure) {
                MediaTransferUi(
                    MediaTransferState.FAILED,
                    message = "The relay closed the transfer before the last block arrived.",
                )
            } else {
                MediaTransferUi(MediaTransferState.IDLE)
            },
            "media-7" to MediaTransferUi(
                MediaTransferState.SAVED,
                message = "Saved to Downloads/Syna",
            ),
        )
        return MediaViewerUiState(
            title = "Shared media",
            items = items,
            initialIndex = initialIndex,
            transfers = transfers,
            favedIds = setOf("media-3"),
            error = if (failure) "This photo is no longer available on the relay." else null,
            canDelete = true,
            canShare = true,
        )
    }

    fun mediaGallery(): MediaGalleryUiState = MediaGalleryUiState(
        title = "Media and files",
        photos = mediaViewer().items.filter { it.isPhoto || it.isVideo },
        files = mediaViewer().items.filter { it.isFile },
    )

    fun qrViewer(kind: QrViewerKind = QrViewerKind.IDENTITY): QrViewerUiState = when (kind) {
        QrViewerKind.IDENTITY -> QrViewerUiState(
            kind = kind,
            title = "Your Syna ID",
            subtitle = "Show this code to add you. It never expires.",
            payload = "syna://id/7f3a9c2e14b8d005?name=Mara%20Voss",
            displayName = "Mara Voss",
            initials = "MV",
            synaId = "syna:7f3a9c2e14b8d005",
            verified = true,
            canCopy = true,
            canShare = true,
            avatarSeed = 3,
        )

        QrViewerKind.GROUP_INVITE -> QrViewerUiState(
            kind = kind,
            title = "Invite to Night Shift",
            subtitle = "4 uses left · expires in 5 days",
            payload = "https://syna.chat/join/NIGHT-4F2K",
            displayName = "Night Shift",
            initials = "NS",
            synaId = "8 members · relay operations",
            verified = false,
            canCopy = true,
            canShare = true,
            expiresAtMs = System.currentTimeMillis() + 5 * 86_400_000L,
            avatarSeed = 8,
        )

        QrViewerKind.DEVICE_LINK -> QrViewerUiState(
            kind = kind,
            title = "Link a device",
            subtitle = "Scan from Syna Desktop. The code expires in 2 minutes.",
            payload = "syna://link/4e18-aa72-9d03",
            displayName = "New device",
            initials = "ND",
            synaId = "One-time pairing code",
            verified = false,
            canCopy = false,
            canShare = false,
            expiresAtMs = System.currentTimeMillis() + 120_000L,
            avatarSeed = 1,
        )
    }

    fun qrScanner(status: QrScannerStatus = QrScannerStatus.SCANNING): QrScannerUiState =
        when (status) {
            QrScannerStatus.SCANNING -> QrScannerUiState()
            QrScannerStatus.REQUESTING_PERMISSION -> QrScannerUiState(
                status = status,
                hint = "Camera permission is needed to scan a code",
            )

            QrScannerStatus.ERROR -> QrScannerUiState(
                status = status,
                hint = "The camera is not available",
                error = "Another app is using the camera. Close it and try again.",
                permissionPermanentlyDenied = false,
            )

            QrScannerStatus.FOUND -> QrScannerUiState(
                status = status,
                hint = "Invite found",
                lastPayload = "https://syna.chat/join/NIGHT-4F2K",
            )

            QrScannerStatus.UNAVAILABLE -> QrScannerUiState(
                status = status,
                hint = "Scanning is unavailable on this device",
                error = "Camera hardware was not found. You can paste an invite link instead.",
                permissionPermanentlyDenied = false,
                galleryAvailable = false,
            )
        }
}
