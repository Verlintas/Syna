package dev.syna.servergui.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StartupOutputParserTest {
    private val serverId = "f270d4cc23c61803e653237e09c4c32c"

    @Test
    fun `parses unclaimed server startup`() {
        val parser = StartupOutputParser()

        parser.feed("Syna server database: /tmp/syna/syna.db")
        parser.feed("Server ID: $serverId")
        val info = parser.feed("Setup code: r6rq105hzm")

        assertEquals("/tmp/syna/syna.db", info.databasePath)
        assertEquals(serverId, info.serverId)
        assertEquals(false, info.claimed)
        assertEquals("r6rq105hzm", info.setupCode)
        assertEquals(null, info.inviteCode)
        assertFalse(info.listening)
    }

    @Test
    fun `parses claimed server with invite`() {
        val parser = StartupOutputParser()

        parser.feed("Syna server database: /var/lib/syna.db")
        parser.feed("Server ID: $serverId")
        parser.feed("Server is claimed by its owner.")
        parser.feed("Invite code: a1b2c3d4e5")

        val info = parser.snapshot()
        assertEquals(true, info.claimed)
        assertEquals(null, info.setupCode)
        assertEquals("a1b2c3d4e5", info.inviteCode)
        assertFalse(info.inviteAlreadyUsed)
    }

    @Test
    fun `parses claimed server whose invite was used`() {
        val parser = StartupOutputParser()

        parser.feed("Server is claimed by its owner.")
        parser.feed("Invite code: already used")

        val info = parser.snapshot()
        assertEquals(true, info.claimed)
        assertEquals(null, info.inviteCode)
        assertTrue(info.inviteAlreadyUsed)
    }

    @Test
    fun `parses tls certificate and fingerprint`() {
        val parser = StartupOutputParser()
        val fingerprint = "a".repeat(64)

        parser.feed("TLS certificate: /var/lib/syna/tls/cert.pem")
        parser.feed("TLS fingerprint: $fingerprint")

        val info = parser.snapshot()
        assertEquals("/var/lib/syna/tls/cert.pem", info.tlsCertificate)
        assertEquals(fingerprint, info.tlsFingerprint)
    }

    @Test
    fun `parses tracing line with ansi colors and bind`() {
        val parser = StartupOutputParser()
        val line =
            "\u001B[2m2026-11-29T19:46:56.939904Z\u001B[0m \u001B[32m INFO\u001B[0m " +
                "\u001B[2msyna_server\u001B[0m\u001B[2m:\u001B[0m Syna server listening " +
                "\u001B[3mbind\u001B[0m\u001B[2m=\u001B[0m127.0.0.1:8443"

        val info = parser.feed(line)

        assertTrue(info.listening)
        assertEquals("127.0.0.1:8443", info.listenBind)
    }

    @Test
    fun `does not treat a quoted listening phrase as readiness`() {
        val parser = StartupOutputParser()

        val quoted = parser.feed(
            "2026-11-29T19:46:56Z ERROR syna_server: failed before Syna server listening bind=127.0.0.1:8443",
        )
        assertFalse(quoted.listening)

        val prefixed = parser.feed("note: Syna server listening bind=127.0.0.1:8443")
        assertFalse(prefixed.listening)

        val actual = parser.feed("Syna server listening with TLS 1.3")
        assertTrue(actual.listening)
        assertEquals(null, actual.listenBind)
    }

    @Test
    fun `ignores unrelated or malformed lines`() {
        val parser = StartupOutputParser()

        parser.feed("Server ID: not-a-server-id")
        parser.feed("Invite code: only-one-field")
        parser.feed("2026-11-29 INFO some other log line")

        assertEquals(StartupInfo(), parser.snapshot())
    }
}

class OutputTextTest {
    @Test
    fun `redacts both pairing code forms`() {
        assertEquals(
            "Setup code: <hidden; see Pairing>",
            SecretRedaction.redactPairingCodes("Setup code: r6rq105hzm"),
        )
        assertEquals(
            "Invite code: <hidden; see Pairing>",
            SecretRedaction.redactPairingCodes("Invite code: a1b2c3d4e5"),
        )
        assertEquals(
            "Setup link: <hidden; see Pairing>",
            SecretRedaction.redactPairingCodes(
                "Setup link: syna://setup?url=https%3A%2F%2Frelay.test&code=secret",
            ),
        )
    }

    @Test
    fun `keeps non-secret invite state readable`() {
        assertEquals(
            "Invite code: already used",
            SecretRedaction.redactPairingCodes("Invite code: already used"),
        )
        assertEquals("Server is claimed by its owner.", SecretRedaction.redactPairingCodes("Server is claimed by its owner."))
    }

    @Test
    fun `grouping is display only and preserves case`() {
        assertEquals("r6rq1 05hzm", CodeFormatting.forDisplay("r6rq105hzm"))
        assertEquals("••••• •••••", CodeFormatting.masked("r6rq105hzm"))
        assertEquals("A1B2C 3D4E5", CodeFormatting.forDisplay("A1B2C3D4E5"))
    }
}
