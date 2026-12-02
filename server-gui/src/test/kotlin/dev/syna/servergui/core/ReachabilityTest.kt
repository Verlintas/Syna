package dev.syna.servergui.core

import dev.syna.servergui.ui.UiStrings
import dev.syna.servergui.ui.reachabilityNotes
import kotlin.test.Test
import kotlin.test.assertTrue

class ReachabilityTest {
    private val english = UiStrings.of(UiLanguage.ENGLISH)

    @Test
    fun `loopback and missing URL are reported`() {
        val notes = reachabilityNotes(english, "127.0.0.1:8443", "", true).joinToString(" ")
        assertTrue(notes.contains("Loopback only"))
        assertTrue(notes.contains("No advertised URL"))
        assertTrue(notes.contains("no built-in NAT traversal"))
    }

    @Test
    fun `TLS and advertised scheme mismatch is rejected in copy`() {
        val notes = reachabilityNotes(
            english,
            "0.0.0.0:8443",
            "http://relay.example.test:8443",
            true,
        ).joinToString(" ")
        assertTrue(notes.contains("Android rejects"))
        assertTrue(notes.contains("use https://"))
    }

    @Test
    fun `public bind and plaintext HTTP are called out`() {
        val notes = reachabilityNotes(
            english,
            "0.0.0.0:8443",
            "http://192.168.1.20:8443",
            false,
        ).joinToString(" ")
        assertTrue(notes.contains("Listening beyond loopback"))
        assertTrue(notes.contains("TLS is off"))
        assertTrue(notes.contains("TLS-terminating HTTP proxies are not supported"))
    }

    @Test
    fun `reachability copy is localized`() {
        val chinese = UiStrings.of(UiLanguage.SIMPLIFIED_CHINESE)
        val notes = reachabilityNotes(chinese, "127.0.0.1:8443", "", true).joinToString(" ")

        assertTrue(notes.contains("仅回环地址"))
        assertTrue(notes.contains("未设置对外地址"))
        assertTrue(notes.contains("没有内置的 NAT 穿透"))
    }
}
