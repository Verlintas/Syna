package com.syna.app.data

import java.io.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendFailurePolicyTest {
    @Test
    fun onlyTransportAndServerFailuresStayQueued() {
        assertTrue(isQueueableSendFailure(IOException("offline")))
        assertTrue(isQueueableSendFailure(ApiException(500, "internal", "retry")))
        assertTrue(isQueueableSendFailure(ApiException(503, "unavailable", "retry")))
        assertFalse(isQueueableSendFailure(ApiException(400, "bad_request", "invalid")))
        assertFalse(isQueueableSendFailure(ApiException(403, "forbidden", "blocked")))
        assertFalse(isQueueableSendFailure(ApiException(409, "conflict", "stale")))
    }
}
