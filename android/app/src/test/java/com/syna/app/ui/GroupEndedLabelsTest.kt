package com.syna.app.ui

import com.syna.app.data.StoredGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupEndedLabelsTest {
    private val groupId = "44".repeat(16)

    @Test
    fun endedGroupBannerExplainsTheReadOnlyState() {
        val banner = groupReadOnlyBanner(
            group(owner = "", members = emptyList(), left = true),
        )
        assertTrue(banner.orEmpty().contains("Group ended"))
        assertTrue(banner.orEmpty().contains("read-only"))
        assertTrue(banner.orEmpty().contains("No new messages"))
    }

    @Test
    fun leftActiveGroupAndWritableGroupHaveDistinctBanners() {
        val left = groupReadOnlyBanner(
            group(owner = "11".repeat(16), members = emptyList(), left = true),
        )
        assertTrue(left.orEmpty().contains("You left this group"))
        assertNull(groupReadOnlyBanner(group(owner = "11".repeat(16), members = emptyList())))
    }

    @Test
    fun listAndInfoCopyIdentifyTheEndedState() {
        assertEquals("Group ended — history only", GROUP_ENDED_LIST_PREVIEW)
        assertEquals(
            "Group ended · no owner or members remain",
            GROUP_ENDED_INFO_SUMMARY,
        )
    }

    private fun group(
        owner: String,
        members: List<com.syna.app.data.GroupMemberRecord>,
        left: Boolean = false,
    ) = StoredGroup(
        groupIdHex = groupId,
        name = "Core Team",
        epoch = 1,
        revision = 2,
        membershipHashHex = "dd".repeat(32),
        ownerIdHex = owner,
        members = members,
        state = "",
        left = left,
    )
}
