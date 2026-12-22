package com.example.studyrpg.v4

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.database.*
import com.example.studyrpg.feature.tasks.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class TaskQueueIntegrationTest {
    @Test fun expeditionCheckboxOnlyRecordsCompletionAndNeverQueuesLegacyAwards(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudyDatabase::class.java).build()
        try {
            val tasks = TaskRepository(db, queueCompletionRewards = false)
            tasks.initialize()
            val nodeId = tasks.saveTask(TaskEdit(listId = db.dao().lists().first().id, title = "阅读一节"))
            val occurrenceId = TaskRules.occurrenceId(nodeId)
            tasks.setQueued(occurrenceId, true)
            tasks.setCompleted(nodeId, true)
            val completed = requireNotNull(db.dao().occurrence(occurrenceId))
            assertEquals("COMPLETED", completed.status)
            assertEquals("NONE", completed.rewardState)
            assertTrue(db.dao().queue().none { it.occurrenceId == occurrenceId })
            tasks.setCompleted(nodeId, true)
            assertEquals(completed.completionVersion, db.dao().occurrence(occurrenceId)?.completionVersion)
            tasks.completeOccurrence(occurrenceId, false)
            tasks.completeOccurrence(occurrenceId, true)
            assertEquals("NONE", db.dao().occurrence(occurrenceId)?.rewardState)
        } finally { db.close() }
    }

    @Test fun overdueInstancesRemainDistinctAndContainersCannotReachDevice(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudyDatabase::class.java).build()
        try {
            val dao = db.dao()
            db.withTransaction {
                dao.putList(TaskListEntity("list", "数学"))
                dao.putNode(TaskNodeEntity("group", "list", title = "复习", planDate = "2026-09-12"))
                dao.putNode(TaskNodeEntity("leaf", "list", parentId = "group", title = "练习", planDate = "2026-09-12"))
                dao.putTemplate(RecurrenceTemplateEntity("rule", "leaf", 1, "DAILY", startDate = "2026-09-11",
                    effectiveFrom = "2026-09-11", endDate = "2026-09-14"))
                dao.putOccurrence(TaskOccurrenceEntity("parent-occ", "group", titleSnapshot = "历史父任务", listNameSnapshot = "数学"))
                dao.putOccurrence(TaskOccurrenceEntity(TaskRules.occurrenceId("leaf", "2026-09-12"), "leaf", scheduledDate = "2026-09-12", titleSnapshot = "练习", listNameSnapshot = "数学"))
                dao.putOccurrence(TaskOccurrenceEntity(TaskRules.occurrenceId("leaf", "2026-09-13"), "leaf", scheduledDate = "2026-09-13", titleSnapshot = "练习", listNameSnapshot = "数学"))
                dao.putOccurrence(TaskOccurrenceEntity(TaskRules.occurrenceId("leaf", "2026-09-14"), "leaf", scheduledDate = "2026-09-14", titleSnapshot = "练习", listNameSnapshot = "数学"))
                dao.putOccurrence(TaskOccurrenceEntity(TaskRules.occurrenceId("leaf", "2026-09-11"), "leaf", scheduledDate = "2026-09-11", status = "COMPLETED", titleSnapshot = "练习", listNameSnapshot = "数学"))
            }
            val queue = TaskRepository(db).deviceQueue(50, LocalDate.of(2026, 9, 13))
            assertEquals(setOf(TaskRules.occurrenceId("leaf", "2026-09-12"), TaskRules.occurrenceId("leaf", "2026-09-13")), queue.items.map { it.occurrenceId }.toSet())
            assertEquals(setOf("2026-09-12", "2026-09-13"), queue.items.map { it.scheduledDate }.toSet())
            assertTrue(queue.items.all { it.nodeId == "leaf" && it.ancestorPath == "复习" })
        } finally { db.close() }
    }
}
