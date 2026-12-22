package com.example.studyrpg.expedition.runtime

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.model.*
import com.example.studyrpg.expedition.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpeditionCompletionInboxTest {
    private lateinit var db: StudyDatabase
    private lateinit var inbox: ExpeditionTaskCompletionInbox
    private val event = TaskCompletionEvent("complete:session", "session", "occ:2026-09-13", "node", 7, 0, "数学复习")
    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StudyDatabase::class.java).build()
        inbox = ExpeditionTaskCompletionInbox(db) { 1000 }
        val dao = db.dao()
        dao.putList(TaskListEntity("list", "数学"))
        dao.putNode(TaskNodeEntity("node", "list", title = "数学复习", revision = 7))
        dao.putOccurrence(TaskOccurrenceEntity("occ:2026-09-13", "node", scheduledDate = "2026-09-13", titleSnapshot = "数学复习", listNameSnapshot = "数学"))
        dao.putOccurrence(TaskOccurrenceEntity("occ:2026-09-14", "node", scheduledDate = "2026-09-14", titleSnapshot = "数学复习", listNameSnapshot = "数学"))
        dao.putQueue(QueuedTaskEntity(event.occurrenceId, 0))
        val session = FocusSession("session", "device", "world", occurrenceId = event.occurrenceId, taskId = "node",
            taskTitle = "数学复习", taskRevision = 7, plannedSeconds = 60, effectiveSeconds = 60,
            committedEffectiveSeconds = 60, settled = true, rulesVersion = 4)
        dao.putSession(FocusSessionEntity("session", "device", "world", 1, "node", event.occurrenceId,
            "数学复习", "数学", "", 60, 9, expeditionJson.encodeToString(session)))
    }
    @After fun close() { db.close() }

    @Test fun repeatedCompletionChangesOnlyTheFrozenOccurrenceAndNeverAwardsGrowth() = runBlocking {
        val first = inbox.accept(event)
        assertEquals(TaskCompletionStatus.APPLIED, first.status)
        repeat(3) { assertEquals(first, inbox.accept(event)) }
        assertEquals("COMPLETED", db.dao().occurrence(event.occurrenceId)!!.status)
        assertEquals(1L, db.dao().occurrence(event.occurrenceId)!!.completionVersion)
        assertEquals("OPEN", db.dao().occurrence("occ:2026-09-14")!!.status)
        assertEquals("NONE", db.dao().occurrence(event.occurrenceId)!!.rewardState)
        assertTrue(db.dao().queue().isEmpty())
        assertTrue(db.dao().awards().isEmpty()); assertTrue(db.dao().outbox().isEmpty())
        assertEquals(60L, db.dao().session("session")!!.effectiveSeconds)
    }

    @Test fun deletionAndEditConflictsKeepLearningAndDoNotChangeTaskState() = runBlocking {
        val node = db.dao().node("node")!!
        db.dao().putNode(node.copy(revision = 8, title = "新标题"))
        assertEquals(TaskCompletionStatus.CONFLICT, inbox.accept(event).status)
        assertEquals("OPEN", db.dao().occurrence(event.occurrenceId)!!.status)
        assertEquals(60L, db.dao().session("session")!!.effectiveSeconds)
        // A persisted conflict receipt remains deterministic even after the task is edited again.
        db.dao().putNode(node.copy(deletedAt = 99))
        assertEquals(TaskCompletionStatus.CONFLICT, inbox.accept(event).status)
    }

    @Test fun deletedTaskReceivesDurableDeletedReceiptWithoutRemovingHistory() = runBlocking {
        db.dao().putNode(db.dao().node("node")!!.copy(deletedAt = 99))
        val result = inbox.accept(event)
        assertEquals(TaskCompletionStatus.DELETED, result.status)
        assertEquals(result, inbox.accept(event))
        assertNotNull(db.dao().session("session")); assertTrue(db.dao().awards().isEmpty())
    }

    @Test fun manualCompletionBeforeReconnectIsAcknowledgedButReopenedVersionConflicts() = runBlocking {
        val occurrence = db.dao().occurrence(event.occurrenceId)!!
        db.dao().putOccurrence(occurrence.copy(status = "COMPLETED", completionVersion = 1))
        assertEquals(TaskCompletionStatus.ALREADY_COMPLETED, inbox.accept(event).status)
        assertEquals(1L, db.dao().occurrence(event.occurrenceId)!!.completionVersion)
    }

    @Test fun completionVersionConflictNeverClosesAReopenedTask() = runBlocking {
        db.dao().putOccurrence(db.dao().occurrence(event.occurrenceId)!!.copy(completionVersion = 2))
        assertEquals(TaskCompletionStatus.CONFLICT, inbox.accept(event).status)
        assertEquals("OPEN", db.dao().occurrence(event.occurrenceId)!!.status)
    }

    @Test fun lostDeviceAcknowledgementReplaysOneRoomCommit() = runBlocking {
        val content = ExpeditionContent.parse(ApplicationProvider.getApplicationContext<android.content.Context>().assets
            .open(ExpeditionContent.ASSET_PATH).bufferedReader().use { it.readText() })
        val clock = ManualExpeditionClock(); val device = ExpeditionDevice(content, MemoryExpeditionStore(), clock, "expedition-simulator", "controller")
        device.setQueue(listOf(ExpeditionTask(event.occurrenceId, event.taskId, event.title, revision = 7)), 1)
        device.start(60, taskId = event.occurrenceId); clock.advance(60_000); device.poll()
        val pending = device.confirmTaskCompleted()
        ExpeditionMirror(db, "expedition-simulator").accept(device.exportBackup())
        val link = ExpeditionLink(device)
        val result = inbox.accept(pending)
        link.dropNextResponse = true
        assertTrue(runCatching { link.acknowledgeTaskCompletion(result) }.isFailure)
        assertEquals(TaskCompletionStatus.PENDING, device.state.taskCompletions.single().status)
        link.acknowledgeTaskCompletion(inbox.accept(pending))
        assertEquals(TaskCompletionStatus.APPLIED, device.state.taskCompletions.single().status)
        assertEquals(1L, db.dao().occurrence(event.occurrenceId)!!.completionVersion)
        assertEquals(60L, device.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }
}
