package com.syna.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A mailbox or MLS fetch can run without the repository mutex only while the
 * active server scope it started under is still current. These cases mirror
 * the changes a local operation can make during the network window.
 */
class PollFetchScopeTest {
    private val api = Any()
    private val rebuiltApi = Any()

    private fun isCurrent(
        currentServerId: String = "server-a",
        currentIdentityId: String = "identity-a",
        currentApi: Any? = api,
        activeServerId: String = "server-a",
        backgroundSyncing: Boolean = false,
    ): Boolean = pollFetchScopeIsCurrent(
        expectedServerId = "server-a",
        expectedIdentityId = "identity-a",
        expectedApi = api,
        currentServerId = currentServerId,
        currentIdentityId = currentIdentityId,
        currentApi = currentApi,
        activeServerId = activeServerId,
        backgroundSyncing = backgroundSyncing,
    )

    @Test
    fun unchangedActiveScopeMayMergeFetchedPage() {
        assertTrue(isCurrent())
        assertTrue(isCurrent(activeServerId = ""))
    }

    @Test
    fun inactiveServerSweepNeverMergesFetchedPage() {
        assertFalse(isCurrent(backgroundSyncing = true))
    }

    @Test
    fun serverSwitchDropsFetchedPage() {
        assertFalse(isCurrent(currentServerId = "server-b", activeServerId = "server-b"))
        assertFalse(isCurrent(currentServerId = "server-b", activeServerId = "server-a"))
    }

    @Test
    fun rebuiltApiOrDifferentIdentityDropsFetchedPage() {
        assertFalse(isCurrent(currentApi = rebuiltApi))
        assertFalse(isCurrent(currentApi = null))
        assertFalse(isCurrent(currentIdentityId = "identity-b"))
        assertFalse(isCurrent(currentIdentityId = ""))
    }
}
