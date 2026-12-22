package com.example.studyrpg.first

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.database.DeviceBindingEntity
import com.example.studyrpg.core.database.QueuedTaskEntity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.core.database.TaskListEntity
import com.example.studyrpg.core.database.TaskNodeEntity
import com.example.studyrpg.core.database.TaskOccurrenceEntity
import com.example.studyrpg.core.model.ClockQuality
import com.example.studyrpg.core.protocol.DeviceIdentity
import com.example.studyrpg.core.protocol.FocusTaskCompletionRequest
import com.example.studyrpg.core.protocol.FocusTaskCompletionStatus
import com.example.studyrpg.core.protocol.ProtocolException
import com.example.studyrpg.feature.device.FocusTaskCompletionInbox
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FocusTaskCompletionInboxTest {
    private lateinit var db: StudyDatabase
    private lateinit var inbox: FocusTaskCompletionInbox
    private val identity = DeviceIdentity(
        "11111111-1111-4111-8111-111111111111",
        "22222222-2222-4222-8222-222222222222",
        1,
    )

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StudyDatabase::class.java).build()
        inbox = FocusTaskCompletionInbox(db, now = { 1_000L })
        val dao = db.dao()
        dao.putBinding(DeviceBindingEntity(identity.deviceId, identity.worldId, identity.worldEpoch, "controller"))
        dao.putList(TaskListEntity("list", "数学"))
        dao.putNode(TaskNodeEntity("node", "list", title = "数学复习", revision = 7))
        dao.putOccurrence(TaskOccurrenceEntity("occ:2026-09-24", "node", scheduledDate = "2026-09-24",
            titleSnapshot = "数学复习", listNameSnapshot = "数学"))
        dao.putQueue(QueuedTaskEntity("occ:2026-09-24", 0))
    }

    @After fun close() { db.close() }

    private fun request(index: Int, completionVersion: Long = 0) = FocusTaskCompletionRequest(
        schemaVersion = 1,
        eventId = UUID.nameUUIDFromBytes("completion-$index".toByteArray()).toString(),
        deviceId = identity.deviceId,
        worldId = identity.worldId,
        worldEpoch = identity.worldEpoch,
        taskId = "node",
        occurrenceId = "occ:2026-09-24",
        taskRevision = 7,
        completionVersion = completionVersion,
        createdAtUtc = null,
        clockQuality = ClockQuality.UNKNOWN,
        bootId = "33333333-3333-4333-8333-333333333333",
    )

    private suspend fun expectProtocol(code: String, action: suspend () -> Unit) {
        try {
            action()
            throw AssertionError("Expected $code")
        } catch (failure: ProtocolException) {
            assertEquals(code, failure.code)
        }
    }

    @Test fun noSessionAppliesExactlyOnceWithoutLearningHistoryOrReward() = runBlocking {
        val event = request(1)
        val first = inbox.accept(identity, event)
        assertEquals(FocusTaskCompletionStatus.APPLIED, first.status)
        repeat(3) { assertEquals(first, inbox.accept(identity, event)) }

        val occurrence = db.dao().occurrence(event.occurrenceId)!!
        assertEquals("COMPLETED", occurrence.status)
        assertEquals(1L, occurrence.completionVersion)
        assertEquals("NONE", occurrence.rewardState)
        assertFalse(occurrence.hasHistory)
        assertTrue(db.dao().queue().isEmpty())
        assertEquals("1", db.dao().meta("taskRevision"))
        assertTrue(db.dao().sessions().isEmpty())
        assertTrue(db.dao().segments().isEmpty())
        assertTrue(db.dao().awards().isEmpty())
        assertTrue(db.dao().outbox().isEmpty())
        assertEquals(1, db.dao().metadata().count { it.key.startsWith("focus.task-completion.v1.") })
    }

    @Test fun sameEventIdWithChangedImmutableContentIsRejected() = runBlocking {
        val event = request(1)
        inbox.accept(identity, event)
        expectProtocol("TASK_COMPLETION_ID_CONFLICT") {
            inbox.accept(identity, event.copy(taskRevision = 8))
        }
        assertEquals(1L, db.dao().occurrence(event.occurrenceId)!!.completionVersion)
        assertEquals("1", db.dao().meta("taskRevision"))
    }

    @Test fun deletedEditedAlreadyCompletedAndReopenedStatesAreDeterministic() = runBlocking {
        val dao = db.dao()
        val originalNode = dao.node("node")!!
        val originalOccurrence = dao.occurrence("occ:2026-09-24")!!

        dao.putNode(originalNode.copy(deletedAt = 99))
        assertEquals(FocusTaskCompletionStatus.DELETED, inbox.accept(identity, request(1)).status)

        dao.putNode(originalNode.copy(revision = 8))
        assertEquals(FocusTaskCompletionStatus.CONFLICT, inbox.accept(identity, request(2)).status)

        dao.putNode(originalNode)
        dao.putOccurrence(originalOccurrence.copy(status = "COMPLETED", completionVersion = 1, completedAt = 500))
        assertEquals(FocusTaskCompletionStatus.ALREADY_COMPLETED, inbox.accept(identity, request(3)).status)

        dao.putOccurrence(originalOccurrence.copy(status = "OPEN", completionVersion = 2,
            rewardState = "AWARDED", hasHistory = true))
        assertEquals(FocusTaskCompletionStatus.CONFLICT, inbox.accept(identity, request(4)).status)
        assertEquals("OPEN", dao.occurrence(originalOccurrence.id)!!.status)

        assertEquals(FocusTaskCompletionStatus.APPLIED, inbox.accept(identity, request(5, completionVersion = 2)).status)
        val reopened = dao.occurrence(originalOccurrence.id)!!
        assertEquals("COMPLETED", reopened.status)
        assertEquals(3L, reopened.completionVersion)
        assertEquals("AWARDED", reopened.rewardState)
        assertTrue(reopened.hasHistory)
        assertTrue(dao.awards().isEmpty())
    }

    @Test fun invalidAndUnboundIdentityNeverWritesAReceipt() = runBlocking {
        expectProtocol("INVALID_TASK_COMPLETION_REQUEST") {
            inbox.accept(identity, request(1).copy(eventId = "not-a-uuid"))
        }
        val other = DeviceIdentity("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
            "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", 1)
        expectProtocol("IDENTITY_MISMATCH") {
            inbox.accept(other, request(2).copy(deviceId = other.deviceId, worldId = other.worldId))
        }
        assertTrue(db.dao().metadata().none { it.key.startsWith("focus.task-completion.v1.") })
        assertEquals("OPEN", db.dao().occurrence("occ:2026-09-24")!!.status)
    }

    @Test fun receiptWriteFailureRollsBackTaskQueueAndRevision() = runBlocking {
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER fail_focus_completion_receipt
            BEFORE INSERT ON metadata
            WHEN NEW.`key` LIKE 'focus.task-completion.v1.%'
            BEGIN SELECT RAISE(ABORT, 'injected receipt failure'); END
        """.trimIndent())
        try {
            inbox.accept(identity, request(1))
            throw AssertionError("Expected injected Room failure")
        } catch (_: android.database.SQLException) {
            // The task mutation, queue removal, revision and receipt share this transaction.
        }
        val occurrence = db.dao().occurrence("occ:2026-09-24")!!
        assertEquals("OPEN", occurrence.status)
        assertEquals(0L, occurrence.completionVersion)
        assertEquals(1, db.dao().queue().size)
        assertNull(db.dao().meta("taskRevision"))
        assertTrue(db.dao().metadata().none { it.key.startsWith("focus.task-completion.v1.") })
    }
}
