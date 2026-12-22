package com.example.studyrpg.v5

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.core.backup.BackupRepository
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.feature.tasks.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class V5TaskPersistenceTest {
    @get:Rule val migrations = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), StudyDatabase::class.java)

    @Test fun v4DatabaseMigratesWithoutChangingTasksOrInventingLockUse() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "v5-migration-${UUID.randomUUID()}.db"
        try {
            migrations.createDatabase(name, 1).use { old ->
                old.execSQL("INSERT INTO task_lists(id,name,color,sortOrder,deletedAt) VALUES('list','原有清单',0,0,NULL)")
                old.execSQL("INSERT INTO task_nodes(id,listId,parentId,title,note,priority,planDate,dueDate,sortOrder,revision,createdAt,deletedAt,deletionBatch) VALUES('old','list',NULL,'已有学习任务','旧备注',2,'2026-09-13',NULL,7,9,123,NULL,NULL)")
            }
            migrations.runMigrationsAndValidate(name, 2, true, StudyDatabase.MIGRATION_1_2).close()
            val db = Room.databaseBuilder(context, StudyDatabase::class.java, name).addMigrations(StudyDatabase.MIGRATION_1_2,StudyDatabase.MIGRATION_2_3).build()
            try {
                val old = requireNotNull(db.dao().node("old"))
                assertEquals("已有学习任务", old.title)
                assertEquals("旧备注", old.note)
                assertEquals(9L, old.revision)
                assertEquals(7L, old.sortOrder)
                assertFalse(old.lockRequired)
                assertTrue(old.sendToDevice)
                assertNull(old.projectId)
                assertNull(old.companionId)
                assertNull(old.voyageGoalId)
                assertEquals(25,old.plannedMinutes)
                val repo = TaskRepository(db, queueCompletionRewards = false)
                val id = repo.saveTask(TaskEdit(listId="list",title="新任务",planDate="2026-09-13",projectId="warp",companionId="yaya"))
                assertTrue(requireNotNull(db.dao().node(id)).lockRequired)
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun lockAndSupportPreferencesSurviveMovesCopiesAndFullBackupRestore() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudyDatabase::class.java).build()
        val safety = File(context.cacheDir,"v5-task-backup-${UUID.randomUUID()}")
        try {
            val repo = TaskRepository(db, queueCompletionRewards = false)
            val day = LocalDate.of(2026,9,13)
            repo.initialize(day)
            val list = db.dao().lists().first().id
            val target = repo.createList("物理")
            val id = repo.saveTask(TaskEdit(listId=list,title="动量专题",planDate=day.toString(),projectId="warp",companionId="yaya",voyageGoalId="signal_analysis",plannedMinutes=45))
            repo.moveTask(id,null,target)
            val copy = repo.copyTask(id)
            val queue = repo.deviceQueue(today=day)
            assertEquals(setOf(id,copy),queue.items.map { it.nodeId }.toSet())
            assertTrue(queue.items.all { it.lockRequired && it.projectId=="warp" && it.companionId=="yaya" && it.voyageGoalId=="signal_analysis" && it.plannedMinutes==45 })
            val backup = BackupRepository(db,"expedition-demo",safety)
            val raw = backup.exportBytes()
            val preview = backup.preview(raw)
            repo.softDelete(id)
            backup.importBackup(raw,preview.sha256)
            val restored = repo.deviceQueue(today=day)
            assertEquals(queue.items.map { listOf(it.nodeId,it.lockRequired,it.projectId,it.companionId,it.voyageGoalId,it.plannedMinutes) },restored.items.map { listOf(it.nodeId,it.lockRequired,it.projectId,it.companionId,it.voyageGoalId,it.plannedMinutes) })
        } finally { db.close(); safety.deleteRecursively() }
    }

    @Test fun saveOnlyOverridesDatesAndExplicitQueueRestoresVisibilityWithoutLosingPreferences() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),StudyDatabase::class.java).build()
        try {
            val repo = TaskRepository(db, queueCompletionRewards=false)
            val day = LocalDate.of(2026,9,13)
            repo.initialize(day)
            val list = db.dao().lists().first().id
            val saved = repo.saveTask(TaskEdit(listId=list,title="只记录想法",planDate=day.toString(),dueDate=day.toString(),sendToDevice=false,projectId="greenhouse"))
            val future = repo.saveTask(TaskEdit(listId=list,title="明天学习",planDate=day.plusDays(1).toString()))
            assertTrue(repo.deviceQueue(today=day).items.isEmpty())
            repo.setQueued(TaskRules.occurrenceId(saved),true)
            val first=repo.deviceQueue(today=day).items.single()
            assertEquals(saved,first.nodeId)
            assertEquals("greenhouse",first.projectId)
            assertTrue(first.lockRequired)
            assertTrue(requireNotNull(db.dao().node(saved)).sendToDevice)
            assertEquals(setOf(saved,future),repo.deviceQueue(today=day.plusDays(1)).items.map { it.nodeId }.toSet())
            val node = requireNotNull(db.dao().node(saved))
            repo.saveTask(TaskEdit(node.id,node.listId,title=node.title,planDate=day.toString(),originalRevision=node.revision,lockRequired=node.lockRequired,projectId=node.projectId,sendToDevice=false))
            assertTrue(repo.deviceQueue(today=day).items.isEmpty())
            assertTrue(db.dao().queue().isEmpty())
        } finally { db.close() }
    }

    @Test fun versionOneBackupKeepsOldTasksOrdinaryAndNewFieldsDefaultSafely() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(context,StudyDatabase::class.java).build()
        val safety=File(context.cacheDir,"v5-legacy-backup-${UUID.randomUUID()}")
        try {
            val tasks=TaskRepository(db,queueCompletionRewards=false)
            tasks.initialize()
            val id=tasks.saveTask(TaskEdit(listId=db.dao().lists().first().id,title="旧备份的任务",lockRequired=true,projectId="warp"))
            val backup=BackupRepository(db,"expedition-demo",safety)
            val envelope=JSONObject(backup.exportBytes().toString(Charsets.UTF_8))
            val payload=JSONObject(envelope.getString("payload"))
            val nodes=payload.getJSONArray("nodes")
            for(index in 0 until nodes.length()) listOf("lockRequired","projectId","companionId","sendToDevice").forEach { nodes.getJSONObject(index).remove(it) }
            val oldPayload=payload.toString()
            val rawPayload=oldPayload.toByteArray(Charsets.UTF_8)
            envelope.put("payload",oldPayload)
            envelope.getJSONObject("manifest").put("schemaVersion",1).put("payloadBytes",rawPayload.size).put("sha256",BackupRepository.hash(rawPayload))
            val oldBytes=envelope.toString().toByteArray(Charsets.UTF_8)
            val preview=backup.preview(oldBytes)
            backup.importBackup(oldBytes,preview.sha256)
            val old=requireNotNull(db.dao().node(id))
            assertFalse(old.lockRequired)
            assertNull(old.projectId)
            assertNull(old.companionId)
            assertTrue(old.sendToDevice)
        } finally { db.close();safety.deleteRecursively() }
    }
}
