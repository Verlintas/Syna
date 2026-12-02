package com.syna.app

import com.syna.app.data.Contact
import com.syna.app.data.ChatMessage
import com.syna.app.data.MessageStatus
import com.syna.app.data.PersistedState
import com.syna.app.data.Phase
import com.syna.app.data.Settings
import com.syna.app.data.StoredGroup
import com.syna.app.data.UiSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherShortcutsTest {
    private val server = "11".repeat(16)
    private val otherServer = "22".repeat(16)
    private val alice = "aa".repeat(16)
    private val bob = "bb".repeat(16)
    private val carol = "cc".repeat(16)
    private val dave = "dd".repeat(16)
    private val erin = "ee".repeat(16)
    private val frank = "ff".repeat(16)
    private val groupId = "12".repeat(16)
    private val leftGroupId = "13".repeat(16)

    private fun contact(
        id: String,
        name: String,
        hidden: Boolean = false,
    ) = Contact(
        synaIdHex = id,
        synaIdHuman = id.take(12),
        displayName = name,
        hidden = hidden,
    )

    private fun group(
        id: String,
        name: String,
        left: Boolean = false,
    ) = StoredGroup(
        groupIdHex = id,
        name = name,
        epoch = 1,
        revision = 1,
        membershipHashHex = "",
        ownerIdHex = "",
        members = emptyList(),
        state = "active",
        left = left,
    )

    private fun message(
        id: String,
        peerId: String,
        timestamp: Long,
        expiresAt: Long = 0,
    ) = ChatMessage(
        id = id,
        peerIdHex = peerId,
        outgoing = false,
        text = "hello",
        timestamp = timestamp,
        status = MessageStatus.RECEIVED,
        expiresAt = expiresAt,
    )

    private fun snapshot(
        contacts: List<Contact> = emptyList(),
        groups: List<StoredGroup> = emptyList(),
        messages: List<ChatMessage> = emptyList(),
        archived: List<String> = emptyList(),
        settings: Settings = Settings(),
    ) = UiSnapshot(
        phase = Phase.READY,
        state = PersistedState(
            serverIdHex = server,
            contacts = contacts,
            groups = groups,
            messages = messages,
            archivedPeerIds = archived,
            settings = settings,
        ),
    )

    @Test
    fun selectsNewestVisibleConversationsAndIncludesGroups() {
        val snapshot = snapshot(
            contacts = listOf(
                contact(alice, "Alice"),
                contact(bob, "Bob"),
                contact(carol, "Carol"),
                contact(dave, "Dave"),
                contact(erin, "Erin"),
                contact(frank, "Hidden", hidden = true),
            ),
            groups = listOf(
                group(groupId, "Team"),
                group(leftGroupId, "Old team", left = true),
            ),
            messages = listOf(
                message("m-alice", alice, 100),
                message("m-bob", bob, 200),
                message("m-carol", carol, 300),
                message("m-dave", dave, 400),
                message("m-erin", erin, 500),
                message("m-group", groupId, 600),
                message("m-hidden", frank, 900),
                message("m-left", leftGroupId, 1_000),
            ),
        )

        val selected = recentShortcutConversations(snapshot, now = 2_000)

        assertEquals(MAX_DYNAMIC_SHORTCUTS, selected.size)
        assertEquals(listOf(groupId, erin, dave, carol), selected.map { it.peerIdHex })
        assertEquals("Team", selected.first().label)
        assertTrue(selected.first().isGroup)
        assertEquals(
            selected.size,
            selected.map { it.shortcutId }.distinct().size,
        )
        assertFalse(selected.any { it.peerIdHex == frank })
        assertFalse(selected.any { it.peerIdHex == leftGroupId })
    }

    @Test
    fun skipsArchivedExpiredAndEmptyConversations() {
        val snapshot = snapshot(
            contacts = listOf(
                contact(alice, "Alice"),
                contact(bob, "Bob"),
                contact(carol, "Carol"),
                contact(dave, "Dave"),
            ),
            groups = listOf(group(groupId, "Live group")),
            messages = listOf(
                message("m-alice", alice, 100),
                message("m-bob", bob, 200, expiresAt = 500),
                message("m-carol", carol, 300),
                message("m-group", groupId, 400),
            ),
            archived = listOf(alice),
        )

        val selected = recentShortcutConversations(snapshot, now = 1_000)

        assertEquals(listOf(groupId, carol), selected.map { it.peerIdHex })
        assertFalse(selected.any { it.peerIdHex == bob })
        assertFalse(selected.any { it.peerIdHex == dave })
    }

    @Test
    fun appliesNicknameAndRespectsLimit() {
        val nickname = "Ally"
        val snapshot = snapshot(
            contacts = listOf(
                contact(alice, "Alice"),
                contact(bob, "Bob"),
            ),
            messages = listOf(
                message("m-alice", alice, 200),
                message("m-bob", bob, 100),
            ),
            settings = Settings(
                contactNicknames = mapOf("$server:$alice" to nickname),
            ),
        )

        val selected = recentShortcutConversations(snapshot, now = 1_000, limit = 1)

        assertEquals(1, selected.size)
        assertEquals(alice, selected.single().peerIdHex)
        assertEquals(nickname, selected.single().label)
    }

    @Test
    fun shortcutIdsAreStableAndServerQualified() {
        val id = shortcutIdFor(server, alice)

        assertEquals(32, id.length)
        assertTrue(id.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(id, shortcutIdFor(server.uppercase(), alice.uppercase()))
        assertNotEquals(id, shortcutIdFor(otherServer, alice))
        assertNotEquals(id, shortcutIdFor(server, bob))
    }

    @Test
    fun sanitizesLabelsAndBoundsThemByCodePoint() {
        assertEquals("Alice Smith", sanitizeShortcutLabel("  Alice \n\t Smith  "))
        assertEquals("Bob", sanitizeShortcutLabel("\u202EBob\u202C"))
        assertEquals(DEFAULT_SHORTCUT_LABEL, sanitizeShortcutLabel(" \n\u202E "))
        assertEquals("…", sanitizeShortcutLabel("abcdef", maxScalars = 1))

        val emoji = "😀".repeat(30)
        val bounded = sanitizeShortcutLabel(emoji, maxScalars = 5)
        assertEquals(5, bounded.codePointCount(0, bounded.length))
        assertTrue(bounded.startsWith("😀"))
        assertTrue(bounded.endsWith("…"))
        assertEquals("😀…", sanitizeShortcutLabel("😀😀😀", maxScalars = 2))
    }

    @Test
    fun parsesOnlyTheChatActionWithValidIds() {
        val target = parseShortcutOpenIntent(
            action = ShortcutContract.ACTION_OPEN_CHAT,
            serverIdHex = "  ${server.uppercase()}  ",
            peerIdHex = alice.uppercase(),
        )

        assertEquals(server, target?.serverIdHex)
        assertEquals(alice, target?.peerIdHex)
        assertNull(
            parseShortcutOpenIntent(
                action = "android.intent.action.VIEW",
                serverIdHex = server,
                peerIdHex = alice,
            ),
        )
        assertNull(
            parseShortcutOpenIntent(
                action = null,
                serverIdHex = server,
                peerIdHex = alice,
            ),
        )
        assertNull(
            parseShortcutOpenIntent(
                action = ShortcutContract.ACTION_OPEN_CHAT,
                serverIdHex = "not-a-server",
                peerIdHex = alice,
            ),
        )
        assertNull(
            parseShortcutOpenIntent(
                action = ShortcutContract.ACTION_OPEN_CHAT,
                serverIdHex = server,
                peerIdHex = "abc",
            ),
        )
        assertNull(
            parseShortcutOpenIntent(
                action = ShortcutContract.ACTION_OPEN_CHAT,
                serverIdHex = null,
                peerIdHex = alice,
            ),
        )
    }

    @Test
    fun parsesOnlyKnownStaticTabs() {
        assertEquals(
            ShortcutTab.CHATS,
            parseShortcutTabIntent(ShortcutContract.ACTION_OPEN_TAB, "chats"),
        )
        assertEquals(
            ShortcutTab.CONTACTS,
            parseShortcutTabIntent(ShortcutContract.ACTION_OPEN_TAB, " Contacts "),
        )
        assertNull(parseShortcutTabIntent(ShortcutContract.ACTION_OPEN_CHAT, "chats"))
        assertNull(parseShortcutTabIntent(ShortcutContract.ACTION_OPEN_TAB, "profile"))
        assertNull(parseShortcutTabIntent(ShortcutContract.ACTION_OPEN_TAB, null))
    }

    @Test
    fun normalizesOnlyValidHexIds() {
        assertEquals(alice, normalizeShortcutId("  ${alice.uppercase()} "))
        assertNull(normalizeShortcutId(null))
        assertNull(normalizeShortcutId(""))
        assertNull(normalizeShortcutId("zz".repeat(16)))
        assertNull(normalizeShortcutId("aa".repeat(15)))
    }
}
