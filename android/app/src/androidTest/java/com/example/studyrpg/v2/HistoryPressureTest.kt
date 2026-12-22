package com.example.studyrpg.v2

import android.content.Context
import android.os.SystemClock
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.FocusSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class HistoryPressureTest {
    @Test fun tenThousandTasksAndSessionsHaveBoundedPagesAndExactSqlTotals(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudyDatabase::class.java).build()
        val timings = linkedMapOf<String, Long>()
        try {
            val dao = db.dao()
            db.withTransaction {
                dao.putList(TaskListEntity("pressure-list", "压力数据"))
                repeat(10_000) { index ->
                    val node = "node-$index"; val id = "session-$index"
                    dao.putNode(TaskNodeEntity(node, "pressure-list", title = "学习步骤 $index", planDate = "2026-09-12"))
                    val session = FocusSession(id, "pressure-device", "pressure-world", taskId = node, taskTitle = "历史标题 $index", plannedSeconds = 60, effectiveSeconds = 60, listName = "历史清单")
                    dao.putSession(FocusSessionEntity(id, session.deviceId, session.worldId, 1, nodeId = node,
                        titleSnapshot = session.taskTitle, listNameSnapshot = "历史清单", effectiveSeconds = 60,
                        worldRevision = index.toLong(), payload = GameContent.json.encodeToString(session)))
                    val date = if (index % 5 == 0) null else if (index % 2 == 0) "2026-09-12" else "2026-09-11"
                    dao.putSegment(FocusSegmentEntity("segment-$index", id, 0, 60, date,
                        startedAtUtc = index * 60_000L, endedAtUtc = (index + 1) * 60_000L))
                }
            }
            suspend fun <T> measured(name: String, query: suspend () -> T): T {
                val begin = SystemClock.elapsedRealtimeNanos()
                return query().also { timings[name] = (SystemClock.elapsedRealtimeNanos() - begin) / 1_000_000 }
            }
            val taskNodes = measured("taskRead") { dao.nodes() }
            assertEquals(10_000, taskNodes.size)
            val workspace = com.example.studyrpg.feature.tasks.TaskWorkspace(
                lists = dao.lists(), nodes = taskNodes)
            val rows = measured("v3TaskTreeProjection") {
                com.example.studyrpg.feature.tasks.TaskTreePresentation.rows(workspace, 1, "", null,
                    emptySet(), false, false, java.time.LocalDate.of(2026, 9, 12))
            }
            assertEquals(10_000, rows.size)
            assertEquals(taskNodes.map { it.id }.toSet(), rows.map { it.node.id }.toSet())
            assertEquals(10_000, measured("allCount") { dao.observeSessionCount(null, "2026-09-12").first() }.toInt())
            val first = measured("firstPage50") { dao.observeSessionPage(null, "2026-09-12", 50, 0).first() }
            val second = measured("secondPage50") { dao.observeSessionPage(null, "2026-09-12", 50, 50).first() }
            val last = measured("lastPage50") { dao.observeSessionPage(null, "2026-09-12", 50, 9950).first() }
            assertEquals(50, first.size); assertEquals(50, second.size); assertEquals(50, last.size)
            assertTrue(first.map { it.sessionId }.intersect(second.map { it.sessionId }.toSet()).isEmpty())
            assertEquals(3, measured("recent3") { dao.observeRecentSessions(3).first() }.size)
            val days = measured("dayTotals") { dao.observeDayEffort(null, "2026-09-12").first() }
            assertEquals(480_000L, days.sumOf { it.seconds })
            assertTrue(days.all { it.seconds == 240_000L })
            assertEquals(120_000L, measured("unknownTotal") { dao.observeUnknownEffort().first() })
            assertEquals(4000, measured("dateCount") { dao.observeSessionCount("2026-09-12", "2026-09-12").first() }.toInt())
            assertEquals(240_000L, measured("listTotal") { dao.observeListEffort("2026-09-12", "2026-09-12").first() }.single().seconds)
            assertEquals(10_000, measured("taskEffort") { dao.observeTaskEffort().first() }.size)
            val report = File(context.getExternalFilesDir(null), "qa/query-pressure.json")
            report.parentFile!!.mkdirs()
            report.writeText("{\"dataset\":{\"tasks\":10000,\"sessions\":10000},\"storage\":\"Room in-memory\",\"coldQueryMillis\":${GameContent.json.encodeToString(timings)}}")
            android.util.Log.i("StudyPalPressure", report.readText())
        } finally { db.close() }
    }
}
