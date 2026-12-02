package com.syna.app.data

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentUploadCancellationTest {
    @Test
    fun chunkedPendingUploadsAreCancelledOnDiscardFailureAndStaleness() {
        val upload = pending(mode = "chunk")
        assertEquals(
            PendingUploadCancelPlan.Cancel,
            planPendingUploadCancellation(upload, PendingUploadCancelReason.Discarded),
        )
        assertEquals(
            PendingUploadCancelPlan.Cancel,
            planPendingUploadCancellation(upload, PendingUploadCancelReason.Failed),
        )
        assertEquals(
            PendingUploadCancelPlan.Cancel,
            planPendingUploadCancellation(upload, PendingUploadCancelReason.Stale),
        )
    }

    @Test
    fun completedAndCommittedUploadsAreNeverCancelled() {
        val upload = pending(mode = "chunk")
        assertEquals(
            PendingUploadCancelPlan.Skip,
            planPendingUploadCancellation(upload, PendingUploadCancelReason.Completed),
        )
        assertEquals(
            PendingUploadCancelPlan.Skip,
            planPendingUploadCancellation(
                upload.copy(serverCommitted = true),
                PendingUploadCancelReason.Stale,
            ),
        )
        assertEquals(
            PendingUploadCancelPlan.Skip,
            planPendingUploadCancellation(
                upload,
                PendingUploadCancelReason.Discarded,
                confirmedState = "committed",
            ),
        )
    }

    @Test
    fun legacyUploadsRequireAStatusConfirmationBeforeCancellation() {
        val upload = pending(mode = "legacy")
        assertEquals(
            PendingUploadCancelPlan.Reconcile,
            planPendingUploadCancellation(upload, PendingUploadCancelReason.Discarded),
        )
        assertEquals(
            PendingUploadCancelPlan.Cancel,
            planPendingUploadCancellation(
                upload,
                PendingUploadCancelReason.Discarded,
                confirmedState = "reserved",
            ),
        )
        assertEquals(
            PendingUploadCancelPlan.Skip,
            planPendingUploadCancellation(
                upload,
                PendingUploadCancelReason.Discarded,
                confirmedState = "committed",
            ),
        )
    }

    @Test
    fun cancellationUsesTheBlobAndTokenAndAlwaysCleansUpLocally() = runBlocking {
        val upload = pending(mode = "chunk")
        var cancelledBlob: String? = null
        var cancelledToken: String? = null
        var cleaned = false
        val outcome = cancelPendingUploadReservation(
            upload = upload,
            reason = PendingUploadCancelReason.Failed,
            cancel = { blobId, uploadToken ->
                cancelledBlob = blobId
                cancelledToken = uploadToken
            },
            cleanup = { cleaned = true },
        )
        assertEquals(PendingUploadCancelOutcome.Cancelled, outcome)
        assertEquals(upload.blobId, cancelledBlob)
        assertEquals(upload.uploadToken, cancelledToken)
        assertTrue(cleaned)
    }

    @Test
    fun completedUploadsSkipTheNetworkButStillRemoveLocalState() = runBlocking {
        var calls = 0
        var cleaned = false
        val outcome = cancelPendingUploadReservation(
            upload = pending(mode = "chunk"),
            reason = PendingUploadCancelReason.Completed,
            cancel = { _, _ -> calls += 1 },
            cleanup = { cleaned = true },
        )
        assertEquals(PendingUploadCancelOutcome.Skipped, outcome)
        assertEquals(0, calls)
        assertTrue(cleaned)
    }

    @Test
    fun legacyUploadIsCancelledOnlyAfterStatusSaysReserved() = runBlocking {
        var statusCalls = 0
        var cancelCalls = 0
        var cleaned = false
        val outcome = cancelPendingUploadReservation(
            upload = pending(mode = "legacy"),
            reason = PendingUploadCancelReason.Stale,
            lookupStatus = {
                statusCalls += 1
                "reserved"
            },
            cancel = { _, _ -> cancelCalls += 1 },
            cleanup = { cleaned = true },
        )
        assertEquals(PendingUploadCancelOutcome.Cancelled, outcome)
        assertEquals(1, statusCalls)
        assertEquals(1, cancelCalls)
        assertTrue(cleaned)
    }

    @Test
    fun legacyUploadIsNotCancelledWhenStatusIsCommittedOrUnavailable() = runBlocking {
        for (state in listOf("committed", null)) {
            var cancelCalls = 0
            var cleaned = false
            val outcome = cancelPendingUploadReservation(
                upload = pending(mode = "legacy"),
                reason = PendingUploadCancelReason.Stale,
                lookupStatus = { state },
                cancel = { _, _ -> cancelCalls += 1 },
                cleanup = { cleaned = true },
            )
            assertEquals(PendingUploadCancelOutcome.Skipped, outcome)
            assertEquals(0, cancelCalls)
            assertTrue(cleaned)
        }
    }

    @Test
    fun absentAndCommittedResponsesAreIgnoredButCleanupRuns() = runBlocking {
        for (status in listOf(404, 409)) {
            var cleaned = false
            val outcome = cancelPendingUploadReservation(
                upload = pending(mode = "chunk"),
                reason = PendingUploadCancelReason.Stale,
                cancel = { _, _ -> throw ApiException(status, "not_found", "") },
                cleanup = { cleaned = true },
            )
            assertEquals(PendingUploadCancelOutcome.Ignored, outcome)
            assertTrue(cleaned)
        }
    }

    @Test
    fun networkFailuresNeverBlockLocalCleanup() = runBlocking {
        var cleaned = false
        val outcome = cancelPendingUploadReservation(
            upload = pending(mode = "chunk"),
            reason = PendingUploadCancelReason.Failed,
            cancel = { _, _ -> throw IOException("relay unreachable") },
            cleanup = { cleaned = true },
        )
        assertEquals(PendingUploadCancelOutcome.Ignored, outcome)
        assertTrue(cleaned)
        assertTrue(isIgnorablePendingUploadCancelFailure(IOException("offline")))
        assertFalse(isIgnorablePendingUploadCancelFailure(ApiException(403, "forbidden", "")))
        assertFalse(isIgnorablePendingUploadCancelFailure(IllegalStateException("bug")))
    }

    @Test
    fun unexpectedServerRejectionStillRemovesLocalState() = runBlocking {
        var cleaned = false
        val outcome = cancelPendingUploadReservation(
            upload = pending(mode = "chunk"),
            reason = PendingUploadCancelReason.Discarded,
            cancel = { _, _ -> throw ApiException(403, "invalid_upload_token", "") },
            cleanup = { cleaned = true },
        )
        assertEquals(PendingUploadCancelOutcome.Failed, outcome)
        assertTrue(cleaned)
    }

    @Test
    fun cancelBlobSendsBothTokenHeadersAndAccepts204() = runBlocking {
        OneShotHttpServer(204).use { server ->
            SynaApi(server.baseUrl).cancelBlob(BLOB_ID, UPLOAD_TOKEN)

            assertEquals("DELETE /v1/blobs/$BLOB_ID HTTP/1.1", server.requestLine)
            assertEquals("Blob $UPLOAD_TOKEN", server.headers["authorization"])
            assertEquals(UPLOAD_TOKEN, server.headers["x-syna-upload-token"])
        }
    }

    @Test
    fun cancelBlobSurfaces404And409ForCallersToIgnore() {
        for (status in listOf(404, 409)) {
            OneShotHttpServer(status).use { server ->
                val failure = assertThrows(ApiException::class.java) {
                    runBlocking { SynaApi(server.baseUrl).cancelBlob(BLOB_ID, UPLOAD_TOKEN) }
                }
                assertEquals(status, failure.status)
                assertTrue(isIgnorablePendingUploadCancelFailure(failure))
            }
        }
    }

    private fun pending(mode: String): PendingAttachmentUpload = PendingAttachmentUpload(
        uploadId = "upload-1",
        sourceKey = "content://attachment/1",
        chatKey = "peer",
        peerIdHex = "peer",
        blobId = BLOB_ID,
        uploadToken = UPLOAD_TOKEN,
        plaintextSize = 1024,
        ciphertextSize = 1040,
        plaintextSha256 = "00",
        ciphertextSha256 = "11",
        key = "key",
        noncePrefix = "nonce",
        ciphertextPath = "/tmp/ciphertext",
        mime = "image/jpeg",
        fileName = "photo.jpg",
        mode = mode,
        createdAt = 0,
    )

    private companion object {
        const val BLOB_ID = "00112233445566778899aabbccddeeff"
        const val UPLOAD_TOKEN = "c2VjcmV0LXVwbG9hZC10b2tlbg"
    }
}

/**
 * Minimal one-request HTTP server for exercising [SynaApi] without adding a
 * MockWebServer dependency. It records the request line and headers and answers
 * with a fixed status and an empty/JSON error body.
 */
private class OneShotHttpServer(private val status: Int) : Closeable {
    private val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val baseUrl: String = "http://127.0.0.1:${socket.localPort}"

    @Volatile
    var requestLine: String? = null
        private set

    @Volatile
    var headers: Map<String, String> = emptyMap()
        private set

    private val worker = thread(start = true, isDaemon = true, name = "cancel-test-http") {
        try {
            socket.accept().use { connection ->
                connection.soTimeout = 5_000
                val reader = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
                requestLine = reader.readLine()
                val parsed = mutableMapOf<String, String>()
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) break
                    val separator = header.indexOf(':')
                    if (separator > 0) {
                        parsed[header.substring(0, separator).trim().lowercase()] =
                            header.substring(separator + 1).trim()
                    }
                }
                headers = parsed
                val reason = when (status) {
                    204 -> "No Content"
                    404 -> "Not Found"
                    409 -> "Conflict"
                    else -> "OK"
                }
                val body = if (status == 204) {
                    ByteArray(0)
                } else {
                    """{"code":"terminal","message":"terminal state"}"""
                        .toByteArray(Charsets.UTF_8)
                }
                val output = connection.getOutputStream()
                output.write(
                    (
                        "HTTP/1.1 $status $reason\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                output.write(body)
                output.flush()
            }
        } catch (_: IOException) {
            // The test closes the socket after the assertion or on failure.
        }
    }

    override fun close() {
        runCatching { socket.close() }
        runCatching { worker.join(2_000) }
    }
}
