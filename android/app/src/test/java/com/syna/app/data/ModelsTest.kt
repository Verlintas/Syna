package com.syna.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    private val alice = "aa".repeat(16)
    private val bob = "bb".repeat(16)

    private fun message(
        id: String,
        peer: String,
        outgoing: Boolean,
        read: Boolean = false,
        timestamp: Long = 1,
    ) = ChatMessage(
        id = id,
        peerIdHex = peer,
        outgoing = outgoing,
        text = "hello",
        timestamp = timestamp,
        status = if (outgoing) MessageStatus.SENT else MessageStatus.RECEIVED,
        read = read,
    )

    @Test
    fun unreadCountsOnlyIncomingUnreadMessages() {
        val state = PersistedState(
            contacts = listOf(Contact(bob, "syna:bbb", "Bob")),
            messages = listOf(
                message("1", bob, outgoing = false, read = false),
                message("2", bob, outgoing = false, read = true),
                message("3", bob, outgoing = true),
                message("4", alice, outgoing = false, read = false),
            ),
        )
        assertEquals(1, state.unreadCount(bob))
        assertEquals(3, state.messagesFor(bob).size)
        assertEquals("Bob", state.displayNameFor(bob))
        assertEquals("Syna user", state.displayNameFor(alice))
    }

    @Test
    fun groupConversationUsesGroupNameAndUnread() {
        val groupId = "cc".repeat(16)
        val state = PersistedState(
            groups = listOf(
                StoredGroup(
                    groupIdHex = groupId,
                    name = "Core Team",
                    epoch = 1,
                    revision = 1,
                    membershipHashHex = "dd".repeat(32),
                    ownerIdHex = alice,
                    members = listOf(
                        GroupMemberRecord(alice, "owner"),
                        GroupMemberRecord(bob, "member"),
                    ),
                    state = "",
                ),
            ),
            messages = listOf(
                message("g1", groupId, outgoing = false, read = false).copy(
                    groupIdHex = groupId,
                    senderIdHex = bob,
                ),
            ),
        )
        assertEquals("Core Team", state.displayNameFor(groupId))
        assertEquals(1, state.unreadCount(groupId))
        assertEquals(true, state.isGroupConversation(groupId))
        assertEquals(false, state.isGroupConversation(bob))
    }

    @Test
    fun anOldSaveWithTheRemovedRustTransportFlagStillDecodes() {
        // ADR 0005 stage 4 removed the user-facing switch; a save written by
        // 0.1.7 must still load, so the state codec ignores the unknown key
        // instead of failing the whole state.
        val decoded = stateStorageCodec.decodeFromString<Settings>(
            """{"rustTransportEnabled":true,"appLockEnabled":true}""",
        )
        assertTrue(decoded.appLockEnabled)
    }

    @Test
    fun privacySettingsDefaultReadReceiptsAndTypingOnAndDecodeLegacyState() {
        val defaults = Settings()
        assertTrue(defaults.readReceipts)
        assertTrue(defaults.typingIndicators)
        assertFalse(defaults.hideNotificationDetails)
        assertFalse(defaults.appLockEnabled)
        assertEquals(60_000L, defaults.appLockTimeoutMs)
        val decoded = Json { ignoreUnknownKeys = true }
            .decodeFromString<PersistedState>("""{"version":2}""")
        assertTrue(decoded.settings.readReceipts)
        assertTrue(decoded.settings.typingIndicators)
        assertFalse(decoded.settings.appLockEnabled)
        // MET-06: push wakeups default on, so an old save that predates the
        // switch keeps behaving exactly as before.
        assertTrue(defaults.pushNotificationsEnabled)
        assertTrue(decoded.settings.pushNotificationsEnabled)
        val enabled = defaults.copy(
            readReceipts = true,
            typingIndicators = true,
            hideNotificationDetails = true,
            appLockEnabled = true,
            appLockTimeoutMs = 30_000L,
        )
        val roundTrip = Json.decodeFromString<Settings>(Json.encodeToString(enabled))
        assertTrue(roundTrip.readReceipts)
        assertTrue(roundTrip.typingIndicators)
        assertTrue(roundTrip.hideNotificationDetails)
        assertTrue(roundTrip.appLockEnabled)
        assertEquals(30_000L, roundTrip.appLockTimeoutMs)
    }

    @Test
    fun pinnedConversationKeysAreServerQualified() {
        assertEquals("$alice:$bob", pinnedConversationKey(alice, bob))
        val pinned = Settings().togglePinnedConversation(alice, bob)
        assertEquals(listOf(pinnedConversationKey(alice, bob)), pinned.pinnedConversationKeys)
        assertTrue(pinned.isConversationPinned(alice, bob))
        assertFalse(pinned.isConversationPinned("cc".repeat(16), bob))
        assertFalse(pinned.isConversationPinned(alice, "dd".repeat(16)))

        val otherServer = pinned.togglePinnedConversation("ee".repeat(16), bob)
        assertTrue(otherServer.isConversationPinned("ee".repeat(16), bob))
        assertTrue(otherServer.isConversationPinned(alice, bob))
        assertFalse(otherServer.isConversationPinned("ff".repeat(16), bob))
    }

    @Test
    fun togglingPinnedConversationAddsAndRemovesWithoutDuplicates() {
        val once = Settings().togglePinnedConversation(alice, bob)
        assertTrue(once.isConversationPinned(alice, bob))
        val twice = once.togglePinnedConversation(alice, bob)
        assertFalse(twice.isConversationPinned(alice, bob))
        assertTrue(twice.pinnedConversationKeys.isEmpty())

        val key = pinnedConversationKey(alice, bob)
        val duplicated = Settings(pinnedConversationKeys = listOf(key, key))
        val removed = duplicated.togglePinnedConversation(alice, bob)
        assertFalse(removed.isConversationPinned(alice, bob))
        assertTrue(removed.pinnedConversationKeys.isEmpty())

        val reAdded = removed.togglePinnedConversation(alice, bob)
        assertEquals(listOf(key), reAdded.pinnedConversationKeys)
    }

    @Test
    fun pinnedConversationsAreCappedAtOneHundred() {
        fun peer(index: Int): String = index.toString(16).padStart(32, '0')
        var settings = Settings()
        repeat(MAX_PINNED_CONVERSATIONS) { index ->
            settings = settings.togglePinnedConversation(alice, peer(index))
        }
        assertEquals(MAX_PINNED_CONVERSATIONS, settings.pinnedConversationKeys.size)
        assertEquals(MAX_PINNED_CONVERSATIONS, settings.pinnedConversationKeys.distinct().size)
        assertTrue(settings.isConversationPinned(alice, peer(0)))
        assertTrue(settings.isConversationPinned(alice, peer(MAX_PINNED_CONVERSATIONS - 1)))

        val newest = "ff".repeat(16)
        val overflowing = settings.togglePinnedConversation(alice, newest)
        assertEquals(MAX_PINNED_CONVERSATIONS, overflowing.pinnedConversationKeys.size)
        assertEquals(MAX_PINNED_CONVERSATIONS, overflowing.pinnedConversationKeys.distinct().size)
        assertTrue(overflowing.isConversationPinned(alice, newest))
        assertFalse(overflowing.isConversationPinned(alice, peer(0)))
        assertTrue(overflowing.isConversationPinned(alice, peer(1)))
    }

    @Test
    fun pinnedConversationsDefaultToEmptyForLegacyJson() {
        val legacy = Json { ignoreUnknownKeys = true }
            .decodeFromString<Settings>("""{"accent":"TEAL"}""")
        assertTrue(legacy.pinnedConversationKeys.isEmpty())
        assertFalse(legacy.isConversationPinned(alice, bob))

        val state = Json { ignoreUnknownKeys = true }
            .decodeFromString<PersistedState>("""{"version":2}""")
        assertTrue(state.settings.pinnedConversationKeys.isEmpty())

        val pinned = state.settings.togglePinnedConversation(alice, bob)
        val roundTrip = Json.decodeFromString<Settings>(Json.encodeToString(pinned))
        assertEquals(listOf(pinnedConversationKey(alice, bob)), roundTrip.pinnedConversationKeys)
        assertTrue(roundTrip.isConversationPinned(alice, bob))
    }

    @Test
    fun appendMessageLimitKeepsPendingMessages() {
        fun message(id: String, at: Long, outgoing: Boolean = false) = ChatMessage(
            id = id,
            peerIdHex = "peer",
            outgoing = outgoing,
            text = id,
            timestamp = at,
            status = MessageStatus.RECEIVED,
        )
        val existing = (1L..5L).map { message("m$it", it) }
        val appended = appendMessageLimited(
            messages = existing,
            message = message("new", 6),
            pendingMessageIds = setOf("m1"),
            limit = 3,
        )
        assertEquals(listOf("m1", "m5", "new"), appended.map { it.id })
        assertTrue(appended.any { it.id == "m1" })
        assertTrue(appended.any { it.id == "new" })
    }

    @Test
    fun burnSenderFallbackOnlyAppliesToUnreceiptedOutgoingMessages() {
        val base = ChatMessage(
            id = "m",
            peerIdHex = "peer",
            outgoing = true,
            text = "secret",
            timestamp = 1_000,
            status = MessageStatus.SENT,
            burnAfterReadMs = 8_000,
        )
        assertFalse(base.burnFallbackExpired(1_000 + BURN_SENDER_FALLBACK_MS - 1))
        assertTrue(base.burnFallbackExpired(1_000 + BURN_SENDER_FALLBACK_MS))
        assertFalse(base.copy(expiresAt = 9_000).burnFallbackExpired(Long.MAX_VALUE))
        assertFalse(base.copy(outgoing = false).burnFallbackExpired(Long.MAX_VALUE))
        assertTrue(
            base.copy(outgoing = false, groupIdHex = "group")
                .burnFallbackExpired(1_000 + BURN_SENDER_FALLBACK_MS),
        )
        assertFalse(base.copy(burnAfterReadMs = 0).burnFallbackExpired(Long.MAX_VALUE))
    }

    @Test
    fun expiredMessagesAreHiddenFromViewsAndUnreadCounts() {
        val now = 10 + BURN_SENDER_FALLBACK_MS + 1
        val ttlExpired = message("ttl", bob, outgoing = false, timestamp = 10)
            .copy(expiresAt = 50)
        val groupBurn = message("burn", bob, outgoing = false, timestamp = 10)
            .copy(groupIdHex = "group", burnAfterReadMs = 8_000)
        val live = message("live", bob, outgoing = false, timestamp = 10)
            .copy(expiresAt = now + 60_000)
        val state = PersistedState(messages = listOf(ttlExpired, groupBurn, live))

        assertEquals(listOf("live"), state.messagesFor(bob, now).map { it.id })
        assertEquals(1, state.unreadCount(bob, now))
        assertEquals(1, state.totalUnread(now))
        assertEquals("live", state.lastMessageFor(bob, now)?.id)
    }

    @Test
    fun burnAfterReadDefaultsAndSnapshotRoundTrip() {
        val state = PersistedState()
        assertEquals(0L, state.burnAfterReadByPeer["peer"] ?: 0L)
        val withBurn = state.copy(burnAfterReadByPeer = mapOf("peer" to 8_000L))
        val serverState = withBurn.toServerState()
        assertEquals(8_000L, serverState.burnAfterReadByPeer["peer"])
        val restored = PersistedState().withServerState(serverState)
        assertEquals(8_000L, restored.burnAfterReadByPeer["peer"])
        val message = ChatMessage(
            id = "m",
            peerIdHex = "peer",
            outgoing = false,
            text = "hi",
            timestamp = 1,
            status = MessageStatus.RECEIVED,
        )
        assertEquals(0L, message.burnAfterReadMs)
    }

    @Test
    fun groupMembershipCheckUsesCurrentSignedMembers() {
        val group = StoredGroup(
            groupIdHex = "cc".repeat(16),
            name = "Core Team",
            epoch = 2,
            revision = 3,
            membershipHashHex = "dd".repeat(32),
            ownerIdHex = alice,
            members = listOf(
                GroupMemberRecord(alice, "owner"),
                GroupMemberRecord(bob, "member"),
            ),
            state = "",
        )
        assertTrue(group.hasMember(alice))
        assertTrue(group.hasMember(bob.uppercase()))
        assertFalse(group.hasMember("ee".repeat(16)))
    }

    @Test
    fun pendingSendsRoundTripAndStayServerScoped() {
        val pending = PendingSend(
            messageId = "message-1",
            chatIdHex = bob,
            recipientIdHex = bob,
            envelopeId = "envelope-1",
            envelope = "ciphertext",
            createdAt = 42,
        )
        val state = PersistedState(
            serverIdHex = alice,
            activeServerId = alice,
            pendingSends = listOf(pending),
        )
        val decoded = Json.decodeFromString<PersistedState>(
            Json.encodeToString(state),
        )
        assertEquals(listOf(pending), decoded.pendingSends)

        val snapshot = state.toServerState()
        assertEquals(listOf(pending), snapshot.pendingSends)
        assertEquals(
            listOf(pending),
            PersistedState().withServerState(snapshot).pendingSends,
        )
    }

    @Test
    fun pendingProfilePeersRoundTripAndStayServerScoped() {
        val state = PersistedState(
            serverIdHex = alice,
            activeServerId = alice,
            pendingProfilePeers = listOf(bob),
        )
        val decoded = Json.decodeFromString<PersistedState>(
            Json.encodeToString(state),
        )
        assertEquals(listOf(bob), decoded.pendingProfilePeers)

        val snapshot = state.toServerState()
        assertEquals(listOf(bob), snapshot.pendingProfilePeers)
        assertEquals(
            listOf(bob),
            PersistedState().withServerState(snapshot).pendingProfilePeers,
        )
        assertTrue(
            Json.decodeFromString<PersistedState>("{\"version\":2}")
                .pendingProfilePeers
                .isEmpty(),
        )
    }

    @Test
    fun legacyStateDecodesWithAvatarDefaults() {
        val legacy = """
            {
              "version": 1,
              "contacts": [
                {
                  "synaIdHex": "$bob",
                  "synaIdHuman": "syna:bbb",
                  "displayName": "Bob"
                }
              ]
            }
        """.trimIndent()
        val state = Json { ignoreUnknownKeys = true }
            .decodeFromString<PersistedState>(legacy)
        assertEquals("", state.contacts.single().avatarId)
        assertEquals("", state.contacts.single().avatarHash)
        assertEquals("", state.contacts.single().avatarPath)
        assertEquals(0L, state.contacts.single().profileVersion)
        assertFalse(state.contacts.single().hidden)
        assertTrue(state.blockedPeerIds.isEmpty())
        assertTrue(state.mutedPeerIds.isEmpty())
        assertTrue(state.archivedPeerIds.isEmpty())
        assertTrue(state.disappearingByPeer.isEmpty())
        assertFalse(state.profileSyncPending)
    }

    @Test
    fun blockedPeersDecodeFromPersistedState() {
        val state = Json { ignoreUnknownKeys = true }.decodeFromString<PersistedState>(
            """{"version":1,"blockedPeerIds":["$bob"]}""",
        )
        assertEquals(listOf(bob), state.blockedPeerIds)
    }

    @Test
    fun hiddenContactsStayOutOfTheAddressBook() {
        val state = PersistedState(
            contacts = listOf(
                Contact(bob, "syna:bbb", "Bob"),
                Contact(alice, "syna:aaa", "Alice").copy(hidden = true),
            ),
        )
        assertEquals(listOf(bob), state.visibleContacts().map { it.synaIdHex })
        assertEquals("Alice", state.contactFor(alice)?.displayName)
    }

    @Test
    fun deletingAContactKeepsGroupsAndHidesOnlyTheDirectChat() {
        val groupId = "cc".repeat(16)
        val state = PersistedState(
            contacts = listOf(
                Contact(bob, "syna:bbb", "Bob"),
                Contact(alice, "syna:aaa", "Alice"),
            ),
            messages = listOf(
                message("dm", bob, outgoing = false),
                message("group", groupId, outgoing = false).copy(
                    groupIdHex = groupId,
                    senderIdHex = bob,
                ),
                message("other", alice, outgoing = false),
            ),
        )
        val deleted = state.hideContactConversation(bob)
        assertEquals(true, deleted.contactFor(bob)?.hidden)
        assertEquals(listOf("group", "other"), deleted.messages.map { it.id })
        assertEquals(listOf(alice), deleted.visibleContacts().map { it.synaIdHex })
        assertEquals(state.groups, deleted.groups)
    }

    @Test
    fun mutedPeersDecodeFromPersistedState() {
        val state = Json { ignoreUnknownKeys = true }.decodeFromString<PersistedState>(
            """{"version":1,"mutedPeerIds":["$bob"]}""",
        )
        assertEquals(listOf(bob), state.mutedPeerIds)
    }

    @Test
    fun archivedPeersDecodeFromPersistedState() {
        val state = Json { ignoreUnknownKeys = true }.decodeFromString<PersistedState>(
            """{"version":1,"archivedPeerIds":["$bob"]}""",
        )
        assertEquals(listOf(bob), state.archivedPeerIds)
    }

    @Test
    fun disappearingExpiryRoundTrips() {
        val state = PersistedState(
            disappearingByPeer = mapOf(bob to 60L * 60 * 1000),
        )
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<PersistedState>(json.encodeToString(state))
        assertEquals(60L * 60 * 1000, decoded.disappearingByPeer[bob])
        assertEquals(0L, message("m", bob, outgoing = true).expiresAt)
    }

    @Test
    fun groupAvatarFieldsRoundTrip() {
        val group = StoredGroup(
            groupIdHex = "cc".repeat(16),
            name = "Core Team",
            epoch = 1,
            revision = 2,
            membershipHashHex = "dd".repeat(32),
            ownerIdHex = alice,
            members = listOf(GroupMemberRecord(alice, "owner")),
            state = "state",
            avatarId = "ee".repeat(16),
            avatarHash = "ff".repeat(32),
            avatarPath = "/tmp/avatar",
        )
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<StoredGroup>(json.encodeToString(group))
        assertEquals(group, decoded)
    }

    @Test
    fun lastMessageUsesTimestampOrder() {
        val state = PersistedState(
            messages = listOf(
                message("1", bob, outgoing = true, timestamp = 10),
                message("2", bob, outgoing = false, timestamp = 20),
            ),
        )
        assertEquals("2", state.lastMessageFor(bob)?.id)
    }

    @Test
    fun serverSnapshotRoundTripsScopedState() {
        val active = PersistedState(
            serverUrl = "https://home.example",
            serverName = "Home",
            serverIdHex = alice,
            serverRole = "owner",
            token = "home-token",
            contacts = listOf(Contact(bob, "syna:bbb", "Bob")),
            messages = listOf(message("1", bob, outgoing = false, read = false)),
            lastProcessedSeq = 7,
            backgroundSync = true,
        )
        val snapshot = active.toServerState()
        val restored = PersistedState(
            identity = StoredIdentity(
                signingSeed = "aa",
                dhSecret = "bb",
                identityDoc = "cc",
                displayName = "Mei",
            ),
            serverStates = mapOf(bob to PersistedServerState(serverIdHex = bob)),
        ).withServerState(snapshot)

        assertEquals("https://home.example", restored.serverUrl)
        assertEquals("Home", restored.serverName)
        assertEquals("home-token", restored.token)
        assertEquals(1, restored.contacts.size)
        assertEquals("Bob", restored.contacts.single().displayName)
        assertEquals(1, restored.messages.size)
        assertEquals(7L, restored.lastProcessedSeq)
        assertTrue(restored.backgroundSync)
        assertEquals(1, restored.serverStates.size)
        assertEquals("Mei", restored.identity?.displayName)
    }

    @Test
    fun serverSummariesListActiveAndBackgroundServers() {
        val other = PersistedServerState(
            serverUrl = "https://work.example",
            serverName = "Work",
            serverIdHex = bob,
            serverRole = "member",
            messages = listOf(message("2", alice, outgoing = false, read = false)),
            backgroundSync = true,
        )
        val state = PersistedState(
            serverUrl = "https://home.example",
            serverName = "Home",
            serverIdHex = alice,
            serverRole = "owner",
            messages = listOf(message("1", bob, outgoing = false, read = false)),
            serverStates = mapOf(bob to other),
        )
        val summaries = state.serverSummaries()
        assertEquals(2, summaries.size)
        assertEquals(alice, summaries[0].id)
        assertTrue(summaries[0].active)
        assertEquals(1, summaries[0].unread)
        assertEquals(bob, summaries[1].id)
        assertFalse(summaries[1].active)
        assertTrue(summaries[1].backgroundSync)
        assertEquals(1, summaries[1].unread)
    }

    @Test
    fun serverSummariesCarryCachedAvatarPaths() {
        val state = PersistedState(
            serverIdHex = alice,
            serverAvatarPath = "/avatars/home.png",
            serverStates = mapOf(
                bob to PersistedServerState(
                    serverIdHex = bob,
                    serverAvatarPath = "/avatars/work.png",
                ),
            ),
        )
        val summaries = state.serverSummaries()
        assertEquals("/avatars/home.png", summaries.first { it.id == alice }.avatarPath)
        assertEquals("/avatars/work.png", summaries.first { it.id == bob }.avatarPath)
    }

    @Test
    fun activeServerIsNotDuplicatedByItsSnapshot() {
        val state = PersistedState(
            serverIdHex = alice,
            serverName = "Home",
            serverStates = mapOf(
                alice to PersistedServerState(serverIdHex = alice, serverName = "Stale"),
                bob to PersistedServerState(serverIdHex = bob, serverName = "Work"),
            ),
        )
        val summaries = state.serverSummaries()
        assertEquals(2, summaries.size)
        assertEquals("Home", summaries.first { it.id == alice }.name)
    }

    @Test
    fun serverStatesRoundTripThroughJson() {
        val state = PersistedState(
            activeServerId = alice,
            serverStates = mapOf(
                bob to PersistedServerState(
                    serverIdHex = bob,
                    serverUrl = "https://work.example",
                    backgroundSync = true,
                    lastProcessedSeq = 42,
                ),
            ),
        )
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<PersistedState>(json.encodeToString(state))
        assertEquals(alice, decoded.activeServerId)
        assertEquals(42L, decoded.serverStates[bob]?.lastProcessedSeq)
        assertTrue(decoded.serverStates[bob]?.backgroundSync == true)
    }

    @Test
    fun restoreActiveServerRecoversFromBackgroundSweepCrash() {
        val activeSnapshot = PersistedServerState(
            serverIdHex = alice,
            serverName = "Home",
            serverUrl = "https://home.example",
            lastProcessedSeq = 9,
            messages = listOf(message("home", bob, outgoing = false)),
        )
        val flatTarget = PersistedState(
            activeServerId = alice,
            serverUrl = "https://work.example",
            serverName = "Work",
            serverIdHex = bob,
            messages = listOf(message("work", alice, outgoing = false)),
            serverStates = mapOf(alice to activeSnapshot),
        )
        val restored = flatTarget.restoreActiveServer()
        assertEquals(alice, restored.serverIdHex)
        assertEquals("Home", restored.serverName)
        assertEquals(9L, restored.lastProcessedSeq)
        assertEquals(listOf("home"), restored.messages.map { it.id })
        assertTrue(restored.serverStates.isEmpty())
    }

    @Test
    fun restoreActiveServerPrefersFlatStateWhenAlreadyActive() {
        val state = PersistedState(
            activeServerId = alice,
            serverIdHex = alice,
            serverName = "Home",
            messages = listOf(message("fresh", bob, outgoing = false)),
            serverStates = mapOf(
                alice to PersistedServerState(serverIdHex = alice, serverName = "Stale"),
                bob to PersistedServerState(serverIdHex = bob, serverName = "Work"),
            ),
        )
        val restored = state.restoreActiveServer()
        assertEquals("Home", restored.serverName)
        assertEquals(listOf("fresh"), restored.messages.map { it.id })
        assertFalse(restored.serverStates.containsKey(alice))
        assertTrue(restored.serverStates.containsKey(bob))
    }

    @Test
    fun legacyActiveServerIdIsDerivedFromFlatState() {
        val restored = PersistedState(
            serverIdHex = alice,
            serverName = "Home",
        ).restoreActiveServer()
        assertEquals(alice, restored.activeServerId)
        assertEquals("Home", restored.serverName)
    }

    @Test
    fun legacyStateDefaultsToNoBackgroundSync() {
        val state = Json { ignoreUnknownKeys = true }
            .decodeFromString<PersistedState>("""{"version":1}""")
        assertEquals("", state.activeServerId)
        assertTrue(state.serverStates.isEmpty())
        assertFalse(state.backgroundSync)
    }

    @Test
    fun replyPreviewSanitizesAndTruncatesToProtocolLimits() {
        assertEquals(200, sanitizeReplyPreview("a".repeat(250)).length)
        val emoji = "😀".repeat(250)
        val emojiPreview = sanitizeReplyPreview(emoji)
        assertEquals(200, emojiPreview.codePointCount(0, emojiPreview.length))
        assertTrue(emojiPreview.toByteArray(Charsets.UTF_8).size <= MAX_REPLY_PREVIEW_BYTES)
        val sanitized = sanitizeReplyPreview("hello\nworld\u202Eevil")
        assertFalse(sanitized.contains('\n'))
        assertFalse(sanitized.contains('\u202E'))
        assertEquals("Message", sanitizeReplyPreview("\u0000\u0007"))

        val text = ChatMessage(
            id = "m",
            peerIdHex = bob,
            outgoing = false,
            text = "quoted text",
            timestamp = 1,
            status = MessageStatus.RECEIVED,
        )
        assertEquals("quoted text", replyPreviewFor(text))
        val voice = text.copy(text = "", kind = "voice", attachment = MessageAttachment(
            blobId = "blob",
            key = "key",
            noncePrefix = "nonce",
            plaintextSize = 1,
            ciphertextSize = 17,
            sha256 = "sha",
            mime = "audio/mp4",
        ))
        assertEquals("Voice message", replyPreviewFor(voice))
    }

    @Test
    fun deleteForMeRemovesOneMessageAndItsPendingSendsOnly() {
        val groupId = "cc".repeat(16)
        val target = message("target", bob, outgoing = true).copy(
            groupIdHex = groupId,
            senderIdHex = alice,
            attachment = MessageAttachment(
                blobId = "blob",
                key = "key",
                noncePrefix = "nonce",
                plaintextSize = 1,
                ciphertextSize = 17,
                sha256 = "sha",
                mime = "image/png",
            ),
        )
        val state = PersistedState(
            contacts = listOf(Contact(bob, "syna:bbb", "Bob")),
            groups = listOf(
                StoredGroup(
                    groupIdHex = groupId,
                    name = "Core Team",
                    epoch = 1,
                    revision = 1,
                    membershipHashHex = "dd".repeat(32),
                    ownerIdHex = alice,
                    members = listOf(GroupMemberRecord(alice, "owner")),
                    state = "",
                ),
            ),
            messages = listOf(target, message("keep", bob, outgoing = false)),
            pendingSends = listOf(
                PendingSend("target", groupId, bob, "e1", "cipher"),
                PendingSend("keep", bob, bob, "e2", "cipher"),
            ),
            pendingMlsSends = listOf(
                PendingMlsSend(groupId, "application", null, "target", "cipher", 1),
                PendingMlsSend(groupId, "application", null, "other", "cipher", 1),
            ),
        )

        val updated = state.withoutLocalMessage("target")
        assertEquals(listOf("keep"), updated.messages.map { it.id })
        assertEquals(listOf("e2"), updated.pendingSends.map { it.envelopeId })
        assertEquals(listOf("other"), updated.pendingMlsSends.map { it.messageId })
        assertEquals(state.contacts, updated.contacts)
        assertEquals(state.groups, updated.groups)
    }

    @Test
    fun markLatestIncomingUnreadKeepsReceiptsAndUsesNewestIncoming() {
        val latest = message("latest", bob, outgoing = false, read = true, timestamp = 30)
            .copy(receiptSent = true)
        val state = PersistedState(
            messages = listOf(
                message("old", bob, outgoing = false, read = false, timestamp = 10),
                message("out", bob, outgoing = true, timestamp = 40),
                latest,
            ),
        )
        val updated = state.markLatestIncomingUnread(bob)
        assertEquals(false, updated?.messages?.first { it.id == "latest" }?.read)
        assertTrue(updated?.messages?.first { it.id == "latest" }?.receiptSent == true)
        assertFalse(updated?.messages?.first { it.id == "old" }?.read == true)
        assertEquals(true, updated?.messages?.first { it.id == "out" }?.read == false)

        val groupId = "cc".repeat(16)
        val groupState = PersistedState(
            messages = listOf(
                message("g", groupId, outgoing = false, read = true).copy(
                    groupIdHex = groupId,
                    senderIdHex = bob,
                ),
            ),
        )
        assertEquals(false, groupState.markLatestIncomingUnread(groupId)?.messages?.single()?.read)
        assertEquals(null, groupState.markLatestIncomingUnread(alice))
    }

    @Test
    fun replyReferencesUseTheAuthorAndDecodeWithDefaults() {
        val incomingDirect = message("m", bob, outgoing = false)
        assertEquals(
            ReplyTo(bob, "hello"),
            incomingDirect.asReplyTo(bob, alice),
        )
        val outgoingDirect = message("m", bob, outgoing = true)
        assertEquals(alice, outgoingDirect.quotedSenderId(bob, alice))
        val groupMessage = message("g", "cc".repeat(16), outgoing = false).copy(
            groupIdHex = "cc".repeat(16),
            senderIdHex = bob,
        )
        assertEquals(bob, groupMessage.quotedSenderId("cc".repeat(16), alice))

        val legacy = Json.decodeFromString<ChatMessage>(
            """{"id":"m","peerIdHex":"$bob","outgoing":false,"text":"hi","timestamp":1,"status":"RECEIVED"}""",
        )
        assertEquals(null, legacy.replyToSenderIdHex)
        assertEquals(null, legacy.replyToPreview)
        val decoded = Json.decodeFromString<ChatMessage>(
            Json.encodeToString(incomingDirect.copy(
                replyToSenderIdHex = bob,
                replyToPreview = "quoted",
            )),
        )
        assertEquals(bob, decoded.replyToSenderIdHex)
        assertEquals("quoted", decoded.replyToPreview)
    }

    @Test
    fun replySenderNamesPreferSelfThenContactThenShortId() {
        val state = PersistedState(contacts = listOf(Contact(bob, "syna:bbb", "Bob")))
        assertEquals("Mei", state.replySenderNameFor(alice, alice, "Mei"))
        assertEquals("You", state.replySenderNameFor(alice, alice, " "))
        assertEquals("Bob", state.replySenderNameFor(bob, alice, "Mei"))
        assertEquals(shortSynaId("ee".repeat(16)), state.replySenderNameFor("ee".repeat(16), alice, "Mei"))
        assertTrue(shortSynaId("ee".repeat(16)).endsWith("…"))
    }

    @Test
    fun draftsRoundTripAndStayServerScoped() {
        val home = PersistedState(
            serverIdHex = alice,
            activeServerId = alice,
            draftsByPeer = mapOf(bob to "half-written"),
        )
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<PersistedState>(json.encodeToString(home))
        assertEquals("half-written", decoded.draftsByPeer[bob])

        val snapshot = home.toServerState()
        assertEquals(mapOf(bob to "half-written"), snapshot.draftsByPeer)
        assertEquals(
            "half-written",
            PersistedState().withServerState(snapshot).draftsByPeer[bob],
        )

        // Old JSON has no draftsByPeer and must decode to an empty map.
        assertTrue(
            json.decodeFromString<PersistedState>("""{"version":2}""")
                .draftsByPeer
                .isEmpty(),
        )

        // Restoring another server replaces the flat draft map instead of
        // merging conversations from both servers.
        val work = PersistedServerState(
            serverIdHex = bob,
            serverUrl = "https://work.example",
            draftsByPeer = mapOf(alice to "work draft"),
        )
        val multiServer = PersistedState(serverStates = mapOf(bob to work))
            .withServerState(snapshot)
        assertEquals("half-written", multiServer.draftsByPeer[bob])
        val nested = json.decodeFromString<PersistedState>(json.encodeToString(multiServer))
        assertEquals("work draft", nested.serverStates[bob]?.draftsByPeer?.get(alice))
        assertEquals("half-written", nested.draftsByPeer[bob])
        val switched = multiServer.withServerState(work)
        assertEquals("work draft", switched.draftsByPeer[alice])
        assertEquals(null, switched.draftsByPeer[bob])
    }

    @Test
    fun draftsAreBoundedAndBlankDraftsAreCleared() {
        assertEquals(null, draftTextOrNull(""))
        assertEquals(null, draftTextOrNull("   \n\t "))
        assertEquals("  hi ", draftTextOrNull("  hi "))
        assertEquals("raw\nline", draftTextOrNull("raw\nline"))

        assertEquals(8_000, boundDraftText("a".repeat(9_000)).length)
        val cyrillic = boundDraftText("я".repeat(9_000))
        assertEquals(8_000, cyrillic.codePointCount(0, cyrillic.length))
        assertEquals(16_000, cyrillic.toByteArray(Charsets.UTF_8).size)
        val emoji = boundDraftText("😀".repeat(9_000))
        assertEquals(4_000, emoji.codePointCount(0, emoji.length))
        assertEquals(16_000, emoji.toByteArray(Charsets.UTF_8).size)
        val mixed = boundDraftText("a".repeat(7_999) + "😀😀")
        assertEquals(8_000, mixed.codePointCount(0, mixed.length))
        assertEquals("😀", mixed.takeLast(2))
        val noSplit = boundDraftText("a".repeat(8_000) + "😀")
        assertEquals(8_000, noSplit.length)
        assertFalse(noSplit.any { Character.isSurrogate(it) })
    }

    @Test
    fun draftPreviewCollapsesToOneLineAndStaysShort() {
        assertEquals("hello world", draftPreviewFor("  hello\nworld  "))
        assertEquals(null, draftPreviewFor(" \n\t "))
        assertFalse(draftPreviewFor("hi\u202Ethere")!!.contains('\u202E'))
        val ascii = draftPreviewFor("x".repeat(500))!!
        assertEquals(MAX_DRAFT_PREVIEW_SCALARS, ascii.length)
        val emoji = draftPreviewFor("😀".repeat(300))!!
        assertEquals(
            MAX_DRAFT_PREVIEW_SCALARS,
            emoji.codePointCount(0, emoji.length),
        )
    }

    @Test
    fun forwardTargetsExcludeCurrentHiddenAndLeftConversations() {
        val groupId = "cc".repeat(16)
        val leftGroup = "ee".repeat(16)
        val hidden = "ff".repeat(16)
        val state = PersistedState(
            contacts = listOf(
                Contact(bob, "syna:bbb", "Bob"),
                Contact(alice, "syna:aaa", "Alice"),
                Contact(hidden, "syna:fff", "Hidden").copy(hidden = true),
            ),
            groups = listOf(
                StoredGroup(
                    groupIdHex = groupId,
                    name = "Core Team",
                    epoch = 1,
                    revision = 1,
                    membershipHashHex = "dd".repeat(32),
                    ownerIdHex = alice,
                    members = listOf(GroupMemberRecord(alice, "owner")),
                    state = "",
                ),
                StoredGroup(
                    groupIdHex = leftGroup,
                    name = "Old Team",
                    epoch = 1,
                    revision = 1,
                    membershipHashHex = "ee".repeat(32),
                    ownerIdHex = alice,
                    members = emptyList(),
                    state = "",
                    left = true,
                ),
            ),
        )

        val targets = state.forwardTargets(excludeConversationId = bob)
        assertEquals(listOf("Alice", "Core Team"), targets.map { it.name })
        assertEquals(listOf(false, true), targets.map { it.isGroup })
        assertTrue(targets.none { it.conversationId == bob })
        assertTrue(targets.none { it.conversationId == hidden })
        assertTrue(targets.none { it.conversationId == leftGroup })
        assertTrue(
            state.forwardTargets().any { it.conversationId == bob },
        )
    }

    @Test
    fun forwardingIsLimitedToTextAndAttachmentMessages() {
        val text = message("t", bob, outgoing = true)
        assertTrue(text.isForwardable())
        assertFalse(text.copy(text = "   ").isForwardable())
        val attachment = MessageAttachment(
            blobId = "blob",
            key = "key",
            noncePrefix = "nonce",
            plaintextSize = 1,
            ciphertextSize = 17,
            sha256 = "sha",
            mime = "image/png",
            fileName = "photo.png",
        )
        assertTrue(text.copy(kind = "image", text = "", attachment = attachment).isForwardable())
        assertTrue(text.copy(kind = "file", text = "", attachment = attachment).isForwardable())
        assertTrue(
            text.copy(
                kind = "voice",
                text = "",
                attachment = attachment.copy(mime = "audio/mp4"),
            ).isForwardable(),
        )
        assertFalse(text.copy(kind = "image", text = "", attachment = null).isForwardable())
        assertFalse(text.copy(kind = "application").isForwardable())
        assertFalse(text.copy(kind = "profile").isForwardable())
    }

    @Test
    fun contactNicknameKeysAreServerQualified() {
        assertEquals("$alice:$bob", contactNicknameKey(alice, bob))

        val saved = Settings().withContactNickname(alice, bob, "Bobby").getOrThrow()
        assertEquals("Bobby", saved.nicknameFor(alice, bob))
        assertNull(saved.nicknameFor("ee".repeat(16), bob))
        assertNull(saved.nicknameFor(alice, "dd".repeat(16)))
        assertEquals(saved, saved.withContactNickname(alice, bob, "Bobby").getOrThrow())

        val multiServer = saved
            .withContactNickname("ee".repeat(16), bob, "Work Bob")
            .getOrThrow()
        assertEquals("Bobby", multiServer.nicknameFor(alice, bob))
        assertEquals("Work Bob", multiServer.nicknameFor("ee".repeat(16), bob))
        assertNull(multiServer.nicknameFor("ff".repeat(16), bob))
    }

    @Test
    fun contactNicknamesTrimAndEmptyClearsOnlyThatKey() {
        val saved = Settings()
            .withContactNickname(alice, bob, "  Bobby  ")
            .getOrThrow()
        assertEquals("Bobby", saved.nicknameFor(alice, bob))

        val withOther = saved
            .withContactNickname(alice, "dd".repeat(16), "Dana")
            .getOrThrow()
        val cleared = withOther
            .withContactNickname(alice, bob, " \n\t ")
            .getOrThrow()
        assertNull(cleared.nicknameFor(alice, bob))
        assertEquals("Dana", cleared.nicknameFor(alice, "dd".repeat(16)))

        val noChange = Settings()
            .withContactNickname(alice, bob, "")
            .getOrThrow()
        assertTrue(noChange.contactNicknames.isEmpty())
    }

    @Test
    fun contactNicknamesRejectControlAndBidiCharacters() {
        val blank = Settings()
        listOf("Alice\nBob", "tab\there", "\u0000", "\u0085").forEach { value ->
            val result = blank.withContactNickname(alice, bob, value)
            assertTrue(result.isFailure)
            assertTrue(
                result.exceptionOrNull()?.message.orEmpty().contains("control"),
            )
            assertNull(blank.nicknameFor(alice, bob))
        }

        val bidiPoints = listOf(0x061C, 0x200E, 0x200F) +
            (0x202A..0x202E).toList() +
            (0x2066..0x2069).toList()
        bidiPoints.forEach { point ->
            val value = "Al${String(Character.toChars(point))}ce"
            val result = blank.withContactNickname(alice, bob, value)
            assertTrue("U+%04X should be rejected".format(point), result.isFailure)
            assertTrue(
                result.exceptionOrNull()?.message.orEmpty().contains("direction"),
            )
            assertNull(blank.nicknameFor(alice, bob))
        }

        assertTrue(blank.withContactNickname(alice, bob, "\uD83D").isFailure)
        assertNull(blank.nicknameFor(alice, bob))
    }

    @Test
    fun contactNicknamesEnforceScalarAndByteBoundaries() {
        val sixtyScalars = "a".repeat(MAX_CONTACT_NICKNAME_SCALARS)
        assertEquals(
            sixtyScalars,
            Settings().withContactNickname(alice, bob, sixtyScalars).getOrThrow()
                .nicknameFor(alice, bob),
        )
        val tooManyScalars = Settings()
            .withContactNickname(alice, bob, "a".repeat(MAX_CONTACT_NICKNAME_SCALARS + 1))
        assertTrue(tooManyScalars.isFailure)
        assertTrue(
            tooManyScalars.exceptionOrNull()?.message.orEmpty()
                .contains("$MAX_CONTACT_NICKNAME_SCALARS characters"),
        )

        // 40 emoji are 40 scalars and exactly 160 UTF-8 bytes; one more exceeds bytes.
        val fortyEmoji = "😀".repeat(40)
        assertEquals(160, fortyEmoji.toByteArray(Charsets.UTF_8).size)
        assertEquals(
            fortyEmoji,
            Settings().withContactNickname(alice, bob, fortyEmoji).getOrThrow()
                .nicknameFor(alice, bob),
        )
        val fortyOneEmoji = Settings().withContactNickname(alice, bob, "😀".repeat(41))
        assertTrue(fortyOneEmoji.isFailure)
        assertTrue(
            fortyOneEmoji.exceptionOrNull()?.message.orEmpty()
                .contains("$MAX_CONTACT_NICKNAME_BYTES bytes"),
        )

        // Three-byte scalars hit the byte limit before the scalar limit.
        val fiftyThreeCjk = "界".repeat(53)
        assertEquals(159, fiftyThreeCjk.toByteArray(Charsets.UTF_8).size)
        assertTrue(Settings().withContactNickname(alice, bob, fiftyThreeCjk).isSuccess)
        assertTrue(Settings().withContactNickname(alice, bob, "界".repeat(54)).isFailure)

        // Two-byte scalars stay under the byte limit at 60 scalars.
        val sixtyTwoByte = "é".repeat(MAX_CONTACT_NICKNAME_SCALARS)
        assertTrue(Settings().withContactNickname(alice, bob, sixtyTwoByte).isSuccess)
        assertEquals(
            sixtyScalars,
            Settings().withContactNickname(alice, bob, "  $sixtyScalars  ")
                .getOrThrow()
                .nicknameFor(alice, bob),
        )
    }

    @Test
    fun contactNicknamesDefaultToEmptyAndRoundTrip() {
        val legacySettings = Json { ignoreUnknownKeys = true }
            .decodeFromString<Settings>("""{"accent":"TEAL"}""")
        assertTrue(legacySettings.contactNicknames.isEmpty())

        val legacyState = Json { ignoreUnknownKeys = true }
            .decodeFromString<PersistedState>("""{"version":2}""")
        assertTrue(legacyState.settings.contactNicknames.isEmpty())

        val saved = Settings().withContactNickname(alice, bob, "Bobby").getOrThrow()
        val settingsRoundTrip = Json.decodeFromString<Settings>(
            Json.encodeToString(saved),
        )
        assertEquals("Bobby", settingsRoundTrip.nicknameFor(alice, bob))

        val state = PersistedState(settings = saved)
        val stateRoundTrip = Json.decodeFromString<PersistedState>(
            Json.encodeToString(state),
        )
        assertEquals("Bobby", stateRoundTrip.settings.nicknameFor(alice, bob))
    }

    @Test
    fun displayNameForPrefersNicknameForContactsOnly() {
        val groupId = "cc".repeat(16)
        val otherServer = "ee".repeat(16)
        val state = PersistedState(
            serverIdHex = alice,
            contacts = listOf(
                Contact(bob, "syna:bbb", "Bob"),
                Contact("dd".repeat(16), "syna:ddd", "Dana"),
            ),
            groups = listOf(
                StoredGroup(
                    groupIdHex = groupId,
                    name = "Core Team",
                    epoch = 1,
                    revision = 1,
                    membershipHashHex = "ff".repeat(32),
                    ownerIdHex = alice,
                    members = listOf(GroupMemberRecord(alice, "owner")),
                    state = "",
                ),
            ),
            settings = Settings(
                contactNicknames = mapOf(
                    contactNicknameKey(alice, bob) to "Bobby",
                    contactNicknameKey(alice, groupId) to "Not the group name",
                ),
            ),
        )

        assertEquals("Bobby", state.displayNameFor(bob))
        assertEquals("Dana", state.displayNameFor("dd".repeat(16)))
        assertEquals("Core Team", state.displayNameFor(groupId))
        assertEquals("Syna user", state.displayNameFor("aa".repeat(16)))
        assertEquals("Bob", state.copy(serverIdHex = otherServer).displayNameFor(bob))
        assertEquals("Bobby", state.replySenderNameFor(bob, alice, "Mei"))
        assertEquals("Mei", state.replySenderNameFor(alice, alice, "Mei"))
        assertEquals(
            shortSynaId("ff".repeat(16)),
            state.replySenderNameFor("ff".repeat(16), alice, "Mei"),
        )
    }
}
