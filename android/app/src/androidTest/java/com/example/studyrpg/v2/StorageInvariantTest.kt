package com.example.studyrpg.v2

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.backup.BackupRepository
import com.example.studyrpg.core.database.*
import com.example.studyrpg.feature.tasks.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class StorageInvariantTest {
    private lateinit var db: StudyDatabase
    private lateinit var tasks: TaskRepository
    @Before fun setup() { db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),StudyDatabase::class.java).build();tasks=TaskRepository(db) }
    @After fun close() { db.close() }
    private fun event(seq: Long) = DeviceEventEntity("event-$seq","world",1,seq,seq,"WORLD_CHANGED",payload="{}")
    private fun world(rev: Long) = WorldSnapshotEntity("world",1,rev,rev,payload="{\"revision\":$rev}")

    @Test fun ackWaitsForContiguousCommittedEventsAndDoesNotFollowSnapshot() = runBlocking {
        val store=SyncStore(db)
        assertEquals(0L,store.applyEvent(event(2),world(2)).contiguousEventSeq)
        assertEquals(2L,store.applyEvent(event(1),world(1)).contiguousEventSeq)
        repeat(10) { assertEquals(2L,store.applyEvent(event(2),world(2)).contiguousEventSeq) }
        assertEquals(2,db.dao().events().size);assertEquals(2L,db.dao().world("world",1)?.revision)
    }
    @Test fun failureRollsBackEventWorldAndAckTogether() = runBlocking {
        val store=SyncStore(db)
        try { db.withTransaction { store.applyEvent(event(1),world(1));throw IllegalStateException("injected disk commit failure") } } catch(_:IllegalStateException) { }
        assertEquals(0L,store.cursor("world",1).contiguousEventSeq);assertTrue(db.dao().events().isEmpty());assertNull(db.dao().world("world",1))
        assertEquals(1L,store.applyEvent(event(1),world(1)).contiguousEventSeq)
    }
    @Test fun conflictingEventSequenceCannotAdvanceCursor() = runBlocking {
        val store=SyncStore(db);store.applyEvent(event(1),world(1))
        try { store.applyEvent(event(1).copy(eventId="different"),world(1));fail("sequence collision accepted") } catch(_:IllegalArgumentException) { }
        assertEquals(1,db.dao().events().size);assertEquals(1L,store.cursor("world",1).contiguousEventSeq)
    }
    @Test fun recurrenceRegenerationPreservesCompletedAndSyncedInstances() = runBlocking {
        val today=LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));tasks.initialize(today);val list=db.dao().lists().first().id
        val id=tasks.saveTask(TaskEdit(listId=list,title="每日阅读"))
        tasks.setRecurrence(id,"DAILY",startDate=today.toString());tasks.generateOccurrences(today);tasks.generateOccurrences(today)
        val occurrences=db.dao().occurrences().filter { it.scheduledDate != null && it.deletedAt == null };assertEquals(14,occurrences.size)
        val first=occurrences.first { it.scheduledDate == today.toString() };tasks.completeOccurrence(first.id,true)
        tasks.setRecurrence(id,"WEEKLY",setOf(1),today.toString(),effectiveFrom=today.toString())
        assertEquals("COMPLETED",db.dao().occurrence(first.id)?.status);assertEquals(1,db.dao().occurrence(first.id)?.templateVersion)
    }
    @Test fun subtreeMoveDeletionAndRestorationLeaveSessionSnapshotsUntouched() = runBlocking {
        tasks.initialize();val source=db.dao().lists().first().id;val target=tasks.createList("数学")
        val parent=tasks.saveTask(TaskEdit(listId=source,title="章节"));val child=tasks.saveTask(TaskEdit(listId=source,parentId=parent,title="练习"))
        val session=FocusSessionEntity("session","device","world",1,child,TaskRules.occurrenceId(child),"旧练习","原清单","章节",600,1,"{}")
        db.dao().putSession(session);tasks.moveTask(parent,null,target);tasks.softDelete(parent);tasks.restore(child)
        assertTrue(db.dao().nodes().all { it.listId == target && it.deletedAt == null });assertEquals(session,db.dao().session("session"))
    }
    @Test fun queueCapacityIsExplicitAndContainersAreExcluded() = runBlocking {
        val today=LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));tasks.initialize(today);val list=db.dao().lists().first().id
        val parent=tasks.saveTask(TaskEdit(listId=list,title="章节",planDate=today.toString()))
        repeat(3) { tasks.saveTask(TaskEdit(listId=list,parentId=parent,title="子项 $it",planDate=today.toString())) }
        try { tasks.deviceQueue(2,today);fail("overflow silently truncated") } catch(e:QueueCapacityException) { assertEquals(3,e.selectedCount) }
        assertEquals(3,tasks.deviceQueue(3,today).items.size)
    }
    @Test fun outboxAllocatesOnceAndRecoversUncertainSend() = runBlocking {
        val outbox=OutboxRepository(db);val a=outbox.enqueue("controller","world",1,0,"{}","a")
        outbox.updateState(a.commandId,"SENDING");SyncStore(db).initialize()
        assertEquals("RECONCILE",db.dao().command("a")?.state)
        assertEquals(1L,outbox.enqueue("controller","world",1,0,"{}","a").commandSeq)
        assertEquals(2L,outbox.enqueue("controller","world",1,0,"{}","b").commandSeq)
    }
    @Test fun simulatedBackupsRejectedByRealProfileWithoutMutation() = runBlocking {
        tasks.initialize();val bytes=BackupRepository(db,"simulator").exportBytes()
        val before=db.dao().lists()
        try { BackupRepository(db,"real").preview(bytes);fail("simulation imported") } catch(_:IllegalArgumentException) { }
        assertEquals(before,db.dao().lists())
    }
    @Test fun tamperedBackupRejectedBeforeReplacement() = runBlocking {
        tasks.initialize();val repo=BackupRepository(db,"real");val bytes=repo.exportBytes()
        val corrupt=bytes.toString(Charsets.UTF_8).replace("学习收件箱","损坏收件箱").toByteArray(Charsets.UTF_8)
        try { repo.preview(corrupt);fail("checksum ignored") } catch(_:IllegalArgumentException) { }
        assertEquals("学习收件箱",db.dao().lists().first().name)
    }
    @Test fun confirmedImportCreatesSafetyBackupAndQuarantinesOldCommands(): Unit = runBlocking {
        tasks.initialize();val list=db.dao().lists().first().id
        val original=tasks.saveTask(TaskEdit(listId=list,title="备份内任务"))
        OutboxRepository(db).enqueue("controller","world",1,0,"{}","old-command")
        val directory=java.io.File(ApplicationProvider.getApplicationContext<Context>().cacheDir,"import-test-${java.util.UUID.randomUUID()}")
        val repo=BackupRepository(db,"real",directory);val exported=repo.exportBytes();val preview=repo.preview(exported)
        tasks.saveTask(TaskEdit(listId=list,title="导入前新增"))
        val result=repo.importBackup(exported,preview.sha256)
        assertEquals(listOf(original),db.dao().nodes().map { it.id });assertEquals("RECONFIRM",db.dao().command("old-command")?.state)
        assertTrue(java.io.File(result.safetyBackupPath).isFile);assertEquals(2,repo.preview(result.currentBackup).taskCount)
        directory.listFiles()?.forEach { it.delete() };directory.delete()
    }
    @Test fun invalidRecurrenceRollsBackEntireEditorSave() = runBlocking {
        tasks.initialize();val list=db.dao().lists().first().id;val id=tasks.saveTask(TaskEdit(listId=list,title="原标题"))
        val old=requireNotNull(db.dao().node(id));val beforeRevision=tasks.taskRevision()
        try { tasks.saveTaskWithRecurrence(TaskEdit(id,list,title="不得部分保存",originalRevision=old.revision),"WEEKLY",emptySet(),null,LocalDate.now().toString());fail("invalid rule accepted") } catch(_:IllegalArgumentException) { }
        assertEquals(old,db.dao().node(id));assertEquals(beforeRevision,tasks.taskRevision());assertTrue(db.dao().templates().isEmpty())
    }
    @Test fun selectedOccurrenceEditAndFutureRuleKeepEarlierHistory() = runBlocking {
        val today=LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));tasks.initialize(today);val list=db.dao().lists().first().id
        val id=tasks.saveTaskWithRecurrence(TaskEdit(listId=list,title="每日词汇",planDate=today.toString()),"DAILY",emptySet(),null,today.toString())
        val first=TaskRules.occurrenceId(id,today.toString());val tomorrow=TaskRules.occurrenceId(id,today.plusDays(1).toString())
        val originalTomorrow=requireNotNull(db.dao().occurrence(tomorrow))
        tasks.editOccurrence(first,"今天只复习单元一","仅本次备注",db.dao().node(id)?.revision,0)
        assertEquals("每日词汇",db.dao().node(id)?.title);assertEquals(originalTomorrow,db.dao().occurrence(tomorrow))
        tasks.completeOccurrence(first,true);val frozen=requireNotNull(db.dao().occurrence(first));val node=requireNotNull(db.dao().node(id))
        tasks.saveTaskWithRecurrence(TaskEdit(id,list,title="新计划",planDate=today.toString(),originalRevision=node.revision),"DAILY",emptySet(),null,today.plusDays(1).toString())
        assertEquals(frozen,db.dao().occurrence(first));assertEquals("新计划",db.dao().occurrence(tomorrow)?.titleSnapshot)
    }
    @Test fun siblingReorderSwapsEvenWhenExistingOrdersTie() = runBlocking {
        tasks.initialize();val list=db.dao().lists().first().id
        repeat(3) { tasks.saveTask(TaskEdit(listId=list,title="任务 $it",sortOrder=0)) }
        val initial=db.dao().nodes().sortedWith(compareBy<TaskNodeEntity> { it.sortOrder }.thenBy { it.createdAt }.thenBy { it.id })
        tasks.shiftSibling(initial.last().id,-1)
        val reordered=db.dao().nodes().sortedBy { it.sortOrder }
        assertEquals(listOf(initial[0].id,initial[2].id,initial[1].id),reordered.map { it.id });assertEquals(3,reordered.map { it.sortOrder }.distinct().size)
    }
}
