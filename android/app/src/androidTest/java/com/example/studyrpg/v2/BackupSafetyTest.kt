package com.example.studyrpg.v2

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.backup.BackupRepository
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.feature.tasks.TaskEdit
import com.example.studyrpg.feature.tasks.TaskRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BackupSafetyTest {
    @Test fun safetyCopyCanBeListedReadAndRestoredAfterRepositoryRecreation(): Unit = runBlocking {
        withFixture { db,directory ->
            val tasks=TaskRepository(db);tasks.initialize()
            val list=db.dao().lists().first().id
            tasks.saveTask(TaskEdit(listId=list,title="较早备份内任务"))
            val original=BackupRepository(db,"real",directory).exportBytes()
            val additional=tasks.saveTask(TaskEdit(listId=list,title="导入前需要保护的任务"))
            BackupRepository(db,"real",directory).importBackup(original,BackupRepository.hash(original))
            assertNull(db.dao().node(additional))

            val reopened=BackupRepository(db,"real",directory)
            val safety=reopened.listSafetyBackups().single()
            val bytes=reopened.readSafetyBackup(safety.name)
            val preview=reopened.preview(bytes)
            assertEquals(2,preview.taskCount)
            reopened.importBackup(bytes,preview.sha256)
            assertNotNull(db.dao().node(additional))
            assertEquals(2,reopened.listSafetyBackups().size)
        }
    }

    @Test fun safetySelectionFiltersProfilesAndRejectsTraversalAndChangedContents(): Unit = runBlocking {
        withFixture { db,directory ->
            TaskRepository(db).initialize()
            assertTrue(directory.mkdirs())
            val real=BackupRepository(db,"real",directory)
            val realName="before_import_1_real.studypal"
            File(directory,realName).writeBytes(real.exportBytes())
            File(directory,"before_import_2_simulator.studypal").writeBytes(BackupRepository(db,"simulator",directory).exportBytes())
            assertEquals(listOf(realName),real.listSafetyBackups().map { it.name })
            assertTrue(runCatching { real.readSafetyBackup("../before_import_1_real.studypal") }.exceptionOrNull() is IllegalArgumentException)
            val corrupt=File(directory,realName).readText().replace("学习收件箱","损坏收件箱")
            File(directory,realName).writeText(corrupt)
            assertTrue(runCatching { real.readSafetyBackup(realName) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals("学习收件箱",db.dao().lists().single().name)
        }
    }

    private suspend fun withFixture(block:suspend (StudyDatabase,File)->Unit) {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(context,StudyDatabase::class.java).build()
        val directory=File(context.cacheDir,"safety-test-${UUID.randomUUID()}")
        try { block(db,directory) }
        finally {
            db.close()
            directory.listFiles().orEmpty().forEach { it.delete() }
            directory.delete()
        }
    }
}
