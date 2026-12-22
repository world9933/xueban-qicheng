package com.example.studyrpg.feature.device

import com.example.studyrpg.core.database.TaskNodeEntity
import com.example.studyrpg.core.database.TaskOccurrenceEntity
import com.example.studyrpg.core.model.ClockQuality
import com.example.studyrpg.core.protocol.FocusTaskCompletionReceipt
import com.example.studyrpg.core.protocol.FocusTaskCompletionRequest
import com.example.studyrpg.core.protocol.FocusTaskCompletionStatus
import com.example.studyrpg.core.protocol.ProtocolException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class FocusTaskCompletionInboxTest {
    private val node = TaskNodeEntity("node", "list", title = "数学复习", revision = 7)
    private val occurrence = TaskOccurrenceEntity("occ:2026-09-24", "node", scheduledDate = "2026-09-24",
        titleSnapshot = "数学复习", listNameSnapshot = "数学")

    private fun request(index: Int = 1, completionVersion: Long = 0) = FocusTaskCompletionRequest(
        schemaVersion = 1,
        eventId = UUID.nameUUIDFromBytes("completion-$index".toByteArray()).toString(),
        deviceId = "11111111-1111-4111-8111-111111111111",
        worldId = "22222222-2222-4222-8222-222222222222",
        worldEpoch = 1,
        taskId = node.id,
        occurrenceId = occurrence.id,
        taskRevision = node.revision,
        completionVersion = completionVersion,
        createdAtUtc = null,
        clockQuality = ClockQuality.UNKNOWN,
        bootId = "33333333-3333-4333-8333-333333333333",
    )

    @Test fun openOccurrenceProducesOneTaskOnlyMutationWithoutInventingHistoryOrReward() {
        val decision = FocusTaskCompletionRules.decide(request(), node, occurrence,
            hasActiveChildren = false, completedAt = 1_000)
        assertEquals(FocusTaskCompletionStatus.APPLIED, decision.receipt.status)
        val updated = decision.updatedOccurrence!!
        assertEquals("COMPLETED", updated.status)
        assertEquals(1L, updated.completionVersion)
        assertEquals(1_000L, updated.completedAt)
        assertEquals("NONE", updated.rewardState)
        assertFalse(updated.hasHistory)
    }

    @Test fun deletedEditedContainerAlreadyCompletedAndReopenedMapToFrozenStatuses() {
        assertEquals(FocusTaskCompletionStatus.DELETED,
            FocusTaskCompletionRules.decide(request(1), node.copy(deletedAt = 5), occurrence, false, 1).receipt.status)
        assertEquals(FocusTaskCompletionStatus.CONFLICT,
            FocusTaskCompletionRules.decide(request(2), node.copy(revision = 8), occurrence, false, 1).receipt.status)
        assertEquals(FocusTaskCompletionStatus.CONFLICT,
            FocusTaskCompletionRules.decide(request(3), node, occurrence, true, 1).receipt.status)
        assertEquals(FocusTaskCompletionStatus.ALREADY_COMPLETED,
            FocusTaskCompletionRules.decide(request(4), node,
                occurrence.copy(status = "COMPLETED", completionVersion = 1), false, 1).receipt.status)
        val reopened = occurrence.copy(status = "OPEN", completionVersion = 2, rewardState = "AWARDED", hasHistory = true)
        val stale = FocusTaskCompletionRules.decide(request(5), node, reopened, false, 1)
        assertEquals(FocusTaskCompletionStatus.CONFLICT, stale.receipt.status)
        assertNull(stale.updatedOccurrence)

        val current = FocusTaskCompletionRules.decide(request(6, completionVersion = 2), node, reopened, false, 2)
        assertEquals(FocusTaskCompletionStatus.APPLIED, current.receipt.status)
        assertEquals("AWARDED", current.updatedOccurrence!!.rewardState)
        assertTrue(current.updatedOccurrence.hasHistory)
        assertEquals(3L, current.updatedOccurrence.completionVersion)
    }

    @Test fun identicalEventReplaysReceiptButChangedContentIsAnIdentityConflict() {
        val event = request()
        val receipt = FocusTaskCompletionReceipt(event.eventId, FocusTaskCompletionStatus.APPLIED, "任务已完成并同步")
        val record = FocusTaskCompletionRecord(request = event, receipt = receipt)
        assertEquals(receipt, FocusTaskCompletionRules.replay(record, event.copy()))
        val conflict = assertThrows(ProtocolException::class.java) {
            FocusTaskCompletionRules.replay(record, event.copy(completionVersion = 1))
        }
        assertEquals("TASK_COMPLETION_ID_CONFLICT", conflict.code)
        val unsupported = assertThrows(ProtocolException::class.java) {
            FocusTaskCompletionRules.replay(record.copy(schemaVersion = 2), event)
        }
        assertEquals("INVALID_TASK_COMPLETION_RECEIPT", unsupported.code)
    }
}
