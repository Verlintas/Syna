package com.syna.app.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressApplyTest {
    private val serverId = "00112233445566778899aabbccddeeff"
    private val pinA = "a".repeat(64)
    private val pinB = "b".repeat(64)
    private val oldUrl = "https://old.example.test"
    private val newUrl = "https://new.example.test"

    private fun state() = PersistedState(
        activeServerId = serverId,
        serverUrl = oldUrl,
        serverName = "Test server",
        serverIdHex = serverId,
        serverFingerprintHex = "aa",
        tlsFingerprintHex = pinA,
        token = "token",
        serverStates = mapOf(
            serverId to PersistedServerState(
                serverUrl = oldUrl,
                serverName = "Test server",
                serverIdHex = serverId,
                serverFingerprintHex = "aa",
                tlsFingerprintHex = pinA,
                token = "token",
            ),
        ),
    )

    private fun preview(
        url: String = newUrl,
        tlsFingerprint: String = pinA,
        tlsChanged: Boolean = false,
    ) = ServerAddressPreview(
        serverUrl = url,
        serverIdHex = serverId,
        storedServerIdHex = serverId,
        serverFingerprintHex = "aa",
        storedServerFingerprintHex = "aa",
        storedTlsFingerprintHex = pinA,
        tlsFingerprintHex = tlsFingerprint,
        tlsChanged = tlsChanged,
        plainHttp = false,
        serverName = "Test server",
    )

    @Test
    fun persistFailureNeverInstallsTheNewAddressOrStopsPolling() {
        var installed = false
        var restartedPolling = false
        var persistedAttempted = false

        // A persist failure happens before install/restartPolling callbacks, so
        // the repository still has its old current/api and live poll loop.
        assertThrows(IOException::class.java) {
            runBlocking {
                applyServerAddressChange(
                    state = state(),
                    preview = preview(),
                    expectedServerUrl = newUrl,
                    expectedServerIdHex = serverId,
                    expectedTlsFingerprintHex = pinA,
                    acceptTlsChange = false,
                    persist = {
                        persistedAttempted = true
                        throw IOException("disk full")
                    },
                    install = { installed = true },
                    restartPolling = { restartedPolling = true },
                    reconnect = { error("reconnect must not run before persist succeeds") },
                    describeError = { "unexpected" },
                )
            }
        }

        assertTrue(persistedAttempted)
        assertFalse(installed)
        assertFalse(restartedPolling)
    }

    @Test
    fun authFailureAfterCommitKeepsTheNewAddressAndRestartsPolling() {
        var persistedUrl: String? = null
        var installedUrl: String? = null
        var restartCount = 0
        var committedCount = 0

        val failure = assertThrows(ServerAddressReconnectFailure::class.java) {
            runBlocking {
                applyServerAddressChange(
                    state = state(),
                    preview = preview(),
                    expectedServerUrl = newUrl,
                    expectedServerIdHex = serverId,
                    expectedTlsFingerprintHex = pinA,
                    acceptTlsChange = false,
                    persist = { next -> persistedUrl = next.serverUrl },
                    install = { next ->
                        installedUrl = next.serverUrl
                        committedCount += 1
                    },
                    restartPolling = { restartCount += 1 },
                    reconnect = {
                        throw ApiException(
                            status = 401,
                            code = "unauthenticated",
                            serverMessage = "auth failed",
                        )
                    },
                    describeError = { "Sign-in with the server failed." },
                )
            }
        }

        assertEquals(newUrl, persistedUrl)
        assertEquals(newUrl, installedUrl)
        assertEquals(1, restartCount)
        assertEquals(1, committedCount)
        assertTrue(failure.message.orEmpty().contains("new address was saved"))
        assertTrue(failure.message.orEmpty().contains("Reconnecting will retry"))
        assertEquals("Sign-in with the server failed.", failure.message.orEmpty()
            .substringAfter("reconnecting failed: ")
            .substringBefore(" Reconnecting will retry."))
    }

    @Test
    fun cancellationAfterCommitRestartsPollingBeforeRethrowing() {
        var restartCount = 0
        var installed = false

        val failure = runCatching {
            runBlocking {
                applyServerAddressChange(
                    state = state(),
                    preview = preview(),
                    expectedServerUrl = newUrl,
                    expectedServerIdHex = serverId,
                    expectedTlsFingerprintHex = pinA,
                    acceptTlsChange = false,
                    persist = {},
                    install = { installed = true },
                    restartPolling = { restartCount += 1 },
                    reconnect = { throw CancellationException("cancelled after commit") },
                    describeError = { "unexpected" },
                )
            }
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals(1, restartCount)
        assertTrue(installed)
    }

    @Test
    fun repeatApplyToTheCurrentAddressIsANoOpWithoutCallbacks() {
        var persistCalled = false
        var installCalled = false
        var restartCalled = false
        val current = state().copy(
            serverUrl = newUrl,
            tlsFingerprintHex = pinA,
        )

        val result = runBlocking {
            applyServerAddressChange(
                state = current,
                preview = preview(),
                expectedServerUrl = newUrl,
                expectedServerIdHex = serverId,
                expectedTlsFingerprintHex = pinA,
                acceptTlsChange = false,
                persist = { persistCalled = true },
                install = { installCalled = true },
                restartPolling = { restartCalled = true },
                reconnect = { error("no-op must not reconnect") },
                describeError = { "unexpected" },
            )
        }

        assertEquals(ServerAddressApplyResult.NoOp, result)
        assertFalse(persistCalled)
        assertFalse(installCalled)
        assertFalse(restartCalled)
    }

    @Test
    fun reviewedUrlMustStillMatchBeforePersisting() {
        var persistCalled = false
        var installCalled = false

        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                applyServerAddressChange(
                    state = state(),
                    preview = preview(url = "https://changed.example.test"),
                    expectedServerUrl = newUrl,
                    expectedServerIdHex = serverId,
                    expectedTlsFingerprintHex = pinA,
                    acceptTlsChange = false,
                    persist = { persistCalled = true },
                    install = { installCalled = true },
                    restartPolling = {},
                    reconnect = { error("must not reconnect") },
                    describeError = { "unexpected" },
                )
            }
        }

        assertFalse(persistCalled)
        assertFalse(installCalled)
    }

    @Test
    fun changedCertificateRequiresConfirmation() {
        var persistCalled = false

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                applyServerAddressChange(
                    state = state(),
                    preview = preview(tlsFingerprint = pinB, tlsChanged = true),
                    expectedServerUrl = newUrl,
                    expectedServerIdHex = serverId,
                    expectedTlsFingerprintHex = pinB,
                    acceptTlsChange = false,
                    persist = { persistCalled = true },
                    install = {},
                    restartPolling = {},
                    reconnect = { error("must not reconnect") },
                    describeError = { "unexpected" },
                )
            }
        }

        assertFalse(persistCalled)
    }
}
