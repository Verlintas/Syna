package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupInviteLinkTest {
    private val fingerprint = "ab".repeat(32)
    private val groupId = "cd".repeat(16)
    private val ownerId = "ef".repeat(16)

    @Test
    fun parsesEncodedGroupLinkAndNormalizesCode() {
        val link = parseGroupInviteLink(
            "syna://group?v=1&h=https%3A%2F%2Frelay.example.test%3A8443" +
                "&fp=$fingerprint&o=$ownerId&gid=$groupId&c=ABCDE-12345",
        )
        assertNotNull(link)
        assertEquals("https://relay.example.test:8443", link?.serverUrl)
        assertEquals(groupId, link?.groupIdHex)
        assertEquals("abcde12345", link?.code)
        assertEquals(fingerprint, link?.tlsFingerprint)
        assertEquals(ownerId, link?.ownerIdHex)
    }

    @Test
    fun acceptsUppercaseSchemeAndHost() {
        val link = parseGroupInviteLink(
            "SYNA://GROUP?v=1&h=https%3A%2F%2Frelay.example.test" +
                "&gid=${groupId.uppercase()}&c=abcde12345",
        )
        assertEquals(groupId, link?.groupIdHex)
        assertNull(link?.tlsFingerprint)
    }

    @Test
    fun rejectsMalformedOrIncompleteLinks() {
        val base = "syna://group?v=1&h=https%3A%2F%2Frelay.example.test&gid=$groupId&c=abcde12345"
        assertNull(parseGroupInviteLink(""))
        assertNull(parseGroupInviteLink(base.replace("v=1", "v=2")))
        assertNull(parseGroupInviteLink(base.replace("syna://group", "https://relay.example.test")))
        assertNull(parseGroupInviteLink(base.replace("syna://group", "syna://setup")))
        assertNull(parseGroupInviteLink(base.replace("h=https%3A%2F%2Frelay.example.test", "h=ftp%3A%2F%2Frelay")))
        assertNull(parseGroupInviteLink(base.replace("gid=$groupId", "gid=abcd")))
        assertNull(parseGroupInviteLink(base.replace("c=abcde12345", "c=abcde123")))
        assertNull(parseGroupInviteLink(base.replace("c=abcde12345", "c=abcdei2345")))
        assertNull(parseGroupInviteLink("$base&fp=nothex"))
        assertNull(parseGroupInviteLink("$base&o=nothex"))
        assertNull(parseGroupInviteLink("$base&gid=$groupId"))
    }

    @Test
    fun parsesBareCodeAndEntry() {
        assertEquals("abcde12345", parseGroupInviteCode(" ABCDE-12345 "))
        assertNull(parseGroupInviteCode("abcde1234"))
        assertNull(parseGroupInviteCode("abcdei2345"))
        assertNull(parseGroupInviteCode("abcde 12345"))

        val entry = parseGroupInviteEntry("ABCDE-12345")
        assertTrue(entry is GroupInviteEntry.Code)
        assertEquals("abcde12345", (entry as GroupInviteEntry.Code).code)
        assertNull(parseGroupInviteEntry("https://relay.example.test/group"))
        assertNull(parseGroupInviteEntry("syna://group?c=abcde12345"))
    }

    @Test
    fun buildsAndRoundTripsLinkWithEscaping() {
        val link = buildGroupInviteLink(
            serverUrl = "https://relay.example.test:9443/",
            groupIdHex = groupId.uppercase(),
            code = "ABCDE-12345",
            tlsFingerprint = fingerprint.uppercase(),
            ownerIdHex = ownerId.uppercase(),
        )
        val parsed = parseGroupInviteLink(link)
        assertEquals("https://relay.example.test:9443", parsed?.serverUrl)
        assertEquals(groupId, parsed?.groupIdHex)
        assertEquals("abcde12345", parsed?.code)
        assertEquals(fingerprint, parsed?.tlsFingerprint)
        assertEquals(ownerId, parsed?.ownerIdHex)
        assertTrue(link.contains("h=https%3A%2F%2Frelay.example.test%3A9443"))
        assertTrue(link.contains("o=$ownerId"))
    }

    @Test
    fun validatesLinkAgainstConnectedServerAndPin() {
        val link = GroupInviteLink(
            serverUrl = "https://relay.example.test:8443",
            groupIdHex = groupId,
            code = "abcde12345",
            tlsFingerprint = fingerprint,
        )
        assertNull(
            validateGroupInviteForServer(
                link,
                "https://relay.example.test:8443/",
                fingerprint.uppercase(),
            ),
        )
        assertNotNull(
            validateGroupInviteForServer(link, "https://other.example.test", fingerprint),
        )
        assertNotNull(
            validateGroupInviteForServer(link, link.serverUrl, "ff".repeat(32)),
        )
        assertNotNull(validateGroupInviteForServer(link, link.serverUrl, ""))
        assertNull(
            validateGroupInviteForServer(
                link.copy(tlsFingerprint = null),
                link.serverUrl,
                "",
            ),
        )
    }

    @Test
    fun inviteOptionsStayWithinServerBounds() {
        assertEquals(1, GroupInviteOptions.normalizeUses(0))
        assertEquals(1, GroupInviteOptions.normalizeUses(1))
        assertEquals(100, GroupInviteOptions.normalizeUses(101))
        assertEquals(100, GroupInviteOptions.MAX_USES)
        assertEquals(1, GroupInviteOptions.ttlMs(0) / (24L * 60L * 60L * 1_000L))
        assertEquals(30, GroupInviteOptions.ttlMs(99) / (24L * 60L * 60L * 1_000L))
        assertEquals(7, GroupInviteOptions.DEFAULT_TTL_DAYS)
        assertTrue(GroupInviteOptions.USE_COUNTS.all { it in 1..100 })
        assertTrue(GroupInviteOptions.TTL_DAYS.all { it in 1..30 })
    }

    @Test
    fun mapsJoinRequestStates() {
        assertEquals("Waiting for approval", groupJoinRequestStatusLabel("pending"))
        assertEquals("Approved", groupJoinRequestStatusLabel("approved"))
        assertEquals("Rejected", groupJoinRequestStatusLabel("rejected"))
        assertEquals("Expired", groupJoinRequestStatusLabel("expired"))
        assertEquals("Unknown", groupJoinRequestStatusLabel("future"))
        assertTrue(groupJoinRequestCanDecide("pending"))
        assertFalse(groupJoinRequestCanDecide("approved"))
        assertFalse(groupJoinRequestCanDecide("expired"))
    }
}
