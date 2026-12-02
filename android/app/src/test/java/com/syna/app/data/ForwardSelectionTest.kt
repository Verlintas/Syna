package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardSelectionTest {
    private val alice = "aa".repeat(16)
    private val bob = "bb".repeat(16)
    private val carol = "cc".repeat(16)

    private fun outcome(
        id: String,
        name: String = id,
        success: Boolean,
    ) = ForwardOutcome(targetIdHex = id, targetName = name, success = success)

    @Test
    fun selectionStopsAtTheTenConversationCap() {
        var selected = emptyList<String>()
        repeat(MAX_FORWARD_TARGETS) { index ->
            selected = toggleForwardTargetId(selected, "target-$index")
        }

        assertEquals(MAX_FORWARD_TARGETS, selected.size)
        assertEquals(selected, toggleForwardTargetId(selected, "one-more"))
        assertEquals(selected, toggleForwardTargetId(selected, alice))
        assertEquals(MAX_FORWARD_TARGETS, selected.distinct().size)
    }

    @Test
    fun togglingIsIdempotentAndRemovesDuplicates() {
        var selected = toggleForwardTargetId(emptyList(), bob)
        assertEquals(listOf(bob), selected)

        selected = toggleForwardTargetId(selected, bob)
        assertTrue(selected.isEmpty())

        val deduped = toggleForwardTargetId(listOf(bob, bob, alice), carol)
        assertEquals(listOf(bob, alice, carol), deduped)
        assertEquals(deduped, toggleForwardTargetId(listOf(bob, alice), carol))
    }

    @Test
    fun currentConversationCanNeverJoinTheSelection() {
        assertEquals(
            emptyList<String>(),
            toggleForwardTargetId(
                selectedIds = emptyList(),
                targetId = bob,
                excludedConversationId = bob,
            ),
        )
        assertEquals(
            listOf(alice),
            toggleForwardTargetId(
                selectedIds = listOf(bob, alice),
                targetId = bob,
                excludedConversationId = bob,
            ),
        )
        assertEquals(
            listOf(alice),
            toggleForwardTargetId(
                selectedIds = listOf(alice),
                targetId = bob,
                excludedConversationId = bob,
            ),
        )
    }

    @Test
    fun blankTargetsAreIgnored() {
        assertEquals(
            listOf(alice),
            toggleForwardTargetId(listOf(alice, ""), "   "),
        )
    }

    @Test
    fun batchSummaryReportsFullSuccess() {
        assertEquals(
            "Forwarded to 3.",
            forwardBatchSummary(
                listOf(
                    outcome(alice, "Alice", success = true),
                    outcome(bob, "Bob", success = true),
                    outcome(carol, "Carol", success = true),
                ),
            ),
        )
        assertEquals(
            "Forwarded to 1.",
            forwardBatchSummary(listOf(outcome(alice, "Alice", success = true))),
        )
    }

    @Test
    fun batchSummaryNamesOnlyFailedTargetsOnPartialFailure() {
        assertEquals(
            "Forwarded to 2 of 3. Failed: Carol.",
            forwardBatchSummary(
                listOf(
                    outcome(alice, "Alice", success = true),
                    outcome(bob, "Bob", success = true),
                    outcome(carol, "Carol", success = false),
                ),
            ),
        )
        assertEquals(
            "Forwarded to 1 of 4. Failed: Bob, Carol and 1 more.",
            forwardBatchSummary(
                listOf(
                    outcome(alice, "Alice", success = true),
                    outcome(bob, "Bob", success = false),
                    outcome(carol, "Carol", success = false),
                    outcome("dd".repeat(16), "Dave", success = false),
                ),
            ),
        )
    }

    @Test
    fun batchSummaryReportsTotalFailureAndEmptySelection() {
        assertEquals(
            "Forwarding failed for all 3 conversations.",
            forwardBatchSummary(
                listOf(
                    outcome(alice, "Alice", success = false),
                    outcome(bob, "Bob", success = false),
                    outcome(carol, "Carol", success = false),
                ),
            ),
        )
        assertEquals(
            "Forwarding failed.",
            forwardBatchSummary(listOf(outcome(alice, "Alice", success = false))),
        )
        assertEquals("Nothing was forwarded.", forwardBatchSummary(emptyList()))
    }

    @Test
    fun batchSummaryContainsNoMessageOrAttachmentText() {
        // The summary API only receives target names and outcomes, so message
        // content cannot leak even when a target fails.
        val summary = forwardBatchSummary(
            listOf(
                outcome(alice, "Alice", success = false),
                outcome(bob, "Bob", success = true),
            ),
        )
        assertEquals("Forwarded to 1 of 2. Failed: Alice.", summary)
    }
}
