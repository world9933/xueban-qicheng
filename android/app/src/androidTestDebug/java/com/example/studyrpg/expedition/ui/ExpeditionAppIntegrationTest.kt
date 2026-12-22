package com.example.studyrpg.expedition.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.MainActivity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.AtomicExpeditionStore
import com.example.studyrpg.expedition.runtime.ExpeditionDeviceState
import com.example.studyrpg.expedition.runtime.expeditionJson
import com.example.studyrpg.expedition.runtime.expeditionSha
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Real Activity -> App task editor -> automatic device queue -> screen input -> authority -> Room. */
@RunWith(AndroidJUnit4::class)
class ExpeditionAppIntegrationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var profile = "expedition-demo"
    private val deviceDirectory get() = File(context.filesDir, "device-$profile")

    @Test fun actualProfileBanksThenExploresAndSurvivesFreshController(): Unit {
        profile = "expedition-demo"
        val guard = ExactDemoNamespaceGuard(context, profile)
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            guard.prepare(); scenario = launchProfile(); waitTag("V5StarChartPage")
            compose.onNodeWithText("演示档案 · 可快进 · 与正常学习记录隔离").assertExists()
            openTerminal()
            compose.onNodeWithTag("V4DeviceTab-BASE").performClick()
            clickOption("skip")
            compose.onNodeWithTag("V4DeviceTab-STUDY").performClick()
            clickInside(hasTestTag("expedition-start-focus"))
            waitDevice { it.session != null && it.phase != DeviceSessionPhase.FOCUSING }
            assertEquals(0L,readDevice().snapshot.v5!!.study.totalEffectiveSeconds)
            closeTerminal()
            compose.onNodeWithText("开发与存档面板", substring = true).performScrollTo().performClick()
            compose.onNodeWithTag("V5Slot-OCCUPIED").performScrollTo().performClick()
            compose.onNodeWithTag("V5Drawer-CLOSED").performScrollTo().performClick()
            waitDevice { it.lockFlow.stage == com.example.studyrpg.expedition.runtime.LockFlowStage.LOCKING }
            assertEquals(0L,readDevice().snapshot.v5!!.lockResources.totalVerifiedSeconds)
            compose.onNodeWithTag("V5Bolt-LOCKED").performScrollTo().performClick()
            waitDevice { it.phase == DeviceSessionPhase.FOCUSING }
            compose.onNodeWithText("演示 +25 分钟").performScrollTo().performClick()
            waitDevice { it.phase == DeviceSessionPhase.RESULT }
            assertEquals(4500L, readDevice().snapshot.v5!!.energy.balanceUnits)
            assertEquals(1500L, readDevice().snapshot.v5!!.study.totalEffectiveSeconds)
            assertEquals(1L, readDevice().snapshot.v5!!.chart.completedCells)
            assertEquals(1L, readDevice().snapshot.v5!!.lockResources.balance)
            assertNull(readDevice().snapshot.active)
            compose.onNodeWithTag("V5Bolt-UNLOCKED").performScrollTo().performClick()
            compose.onNodeWithTag("V4OpenDevice").performScrollTo().performClick(); waitTag("V4DeviceSurface")
            waitStudyPhase(DeviceSessionPhase.RESULT)
            clickInside(hasText("确认结算，进入休息")); waitDevice { it.phase == DeviceSessionPhase.REST }
            waitStudyPhase(DeviceSessionPhase.REST)
            compose.onNodeWithTag("V4DeviceTab-EXPLORE").performClick()
            clickOption("select:1")
            assertEquals(4500L, readDevice().snapshot.v5!!.energy.balanceUnits)
            clickOption("open:1")
            waitDevice { it.snapshot.scene == ExpeditionScene.MAP }
            assertEquals(2100L, readDevice().snapshot.v5!!.energy.balanceUnits)
            assertEquals(1L, readDevice().snapshot.v5!!.chart.completedCells)
            assertTrue(1 in readDevice().snapshot.regionAccess)
            clickInside(hasTestTag("V4Move-RIGHT"))
            waitDevice { it.snapshot.active?.position == GridPoint(2, 1) }
            compose.waitUntil(15_000) { readMirror()?.active?.position == GridPoint(2, 1) }
            val confirmed = readMirror()!!
            closeTerminal()
            compose.onNodeWithText("星图", useUnmergedTree = true).performClick(); waitTag("V5StarChartPage")
            scenario.recreate(); waitTag("V5StarChartPage")
            assertSameProgress(confirmed, readDevice().snapshot)
            scenario.close(); scenario = launchProfile(); waitTag("V5StarChartPage")
            compose.waitUntil(15_000) { readMirror()?.active?.position == GridPoint(2, 1) }
            assertSameProgress(confirmed, readMirror()!!)
            openTerminal(); waitTag("V4GameBoard")
            assertEquals(GridPoint(2, 1), readDevice().snapshot.active!!.position)
        } finally {
            scenario?.close(); InstrumentationRegistry.getInstrumentation().waitForIdleSync(); guard.restore()
        }
    }

    @Test fun actualTaskAutoSyncsAndSixtyRealSecondsCompleteOnlyThatTaskWithoutExtraEnergy(): Unit {
        profile = "expedition-simulator"
        val guard = ExactDemoNamespaceGuard(context, profile)
        var scenario: ActivityScenario<MainActivity>? = null
        val title = "V5 实时学习验证 " + UUID.randomUUID().toString().take(8)
        try {
            guard.prepare(); scenario = launchProfile(); waitTag("V5StarChartPage")
            compose.onNodeWithText("任务", useUnmergedTree = true).performClick(); waitTag("task-workspace")
            compose.onNodeWithTag("task-workspace").performScrollToNode(hasText("添加任务"))
            compose.onNodeWithText("添加任务").performClick()
            compose.onNodeWithText("任务标题").performTextInput(title)
            compose.onNodeWithTag("task-lock-required").performScrollTo().assertIsOn()
            Espresso.closeSoftKeyboard()
            compose.onNodeWithText("保存任务").performClick()
            waitDevice { it.taskQueue.any { task -> task.title == title } }
            val queued = readDevice().taskQueue.single { it.title == title }
            assertTrue(queued.lockRequired)
            val taskNode=runBlocking{StudyDatabase.open(context,profile).dao().nodes().single{it.id==queued.taskId}}
            assertEquals(java.time.LocalDate.now().toString(),taskNode.planDate)
            assertNull("A non-repeating occurrence preserves its unscheduled identity",queued.scheduledDate)
            // No manual queue request, direct device mutation, clock advance, or CREDIT_FOCUS fixture is used here.
            openTerminal()
            compose.onNodeWithTag("V4DeviceTab-STUDY").performClick()
            clickInside(hasText(title))
            waitDevice { it.selectedOccurrenceId == queued.occurrenceId }
            scrollInside(hasTestTag("expedition-minutes"))
            compose.onNodeWithTag("expedition-minutes").performTextReplacement("1")
            Espresso.closeSoftKeyboard(); clickInside(hasText("设定"))
            waitDevice { it.plannedSeconds == 60L }
            clickInside(hasTestTag("expedition-start-focus"))
            waitDevice { it.lockFlow.stage == com.example.studyrpg.expedition.runtime.LockFlowStage.UNSUPPORTED }
            assertEquals(com.example.studyrpg.expedition.runtime.SlotOccupancy.UNKNOWN,readDevice().sensors.occupancy)
            assertEquals(com.example.studyrpg.expedition.runtime.DrawerPosition.UNKNOWN,readDevice().sensors.drawer)
            assertEquals(com.example.studyrpg.expedition.runtime.BoltPosition.UNKNOWN,readDevice().sensors.bolt)
            assertEquals(0L,readDevice().snapshot.v5!!.study.totalEffectiveSeconds)
            assertEquals(0L,readDevice().snapshot.v5!!.lockResources.balance)
            clickInside(hasTestTag("V5SwitchOrdinary"))
            compose.onNodeWithTag("V5ConfirmOrdinary").assertIsDisplayed()
            val startedAt = android.os.SystemClock.elapsedRealtime()
            compose.onNodeWithTag("V5ConfirmOrdinary").performClick()
            waitDevice { it.phase == DeviceSessionPhase.FOCUSING }
            waitStudyPhase(DeviceSessionPhase.FOCUSING)
            assertEquals(queued.occurrenceId, readDevice().session!!.occurrenceId)
            compose.waitUntil(85_000) { readDevice().phase == DeviceSessionPhase.RESULT }
            val endedAt = android.os.SystemClock.elapsedRealtime()
            val settled = readDevice()
            assertTrue("A real minute must elapse", endedAt - startedAt >= 59_500)
            assertEquals(60L, settled.session!!.effectiveSeconds)
            assertEquals(60L, settled.session!!.segments.sumOf { it.effectiveSeconds })
            assertEquals(com.example.studyrpg.core.model.SessionEndReason.TARGET_REACHED, settled.session!!.endReason)
            assertEquals(120L, settled.snapshot.v5!!.energy.balanceUnits)
            assertEquals(60L, settled.snapshot.v5!!.study.totalEffectiveSeconds)
            assertEquals(60L, settled.snapshot.v5!!.chart.liveCellSeconds)
            assertEquals(0L,settled.session!!.verifiedLockSeconds)
            assertEquals(0L,settled.snapshot.v5!!.lockResources.balance)
            assertEquals(queued.occurrenceId, settled.snapshot.v5!!.study.sources.values.single().occurrenceId)
            assertTrue("Ordinary fallback does not rewrite the task preference",readDevice().taskQueue.single{it.occurrenceId==queued.occurrenceId}.lockRequired)
            waitStudyPhase(DeviceSessionPhase.RESULT)
            clickInside(hasText("标记本次任务完成"))
            waitDevice { it.taskCompletions.singleOrNull()?.status == com.example.studyrpg.expedition.runtime.TaskCompletionStatus.APPLIED }
            val after = readDevice()
            assertEquals(settled.snapshot.v5, after.snapshot.v5)
            val occurrence = runBlocking { StudyDatabase.open(context, profile).dao().occurrence(queued.occurrenceId)!! }
            assertEquals("COMPLETED", occurrence.status); assertEquals("NONE", occurrence.rewardState)
            assertEquals(1L, occurrence.completionVersion)
            assertTrue(runBlocking { StudyDatabase.open(context, profile).dao().awards().isEmpty() })
            scrollInside(hasTestTag("V4CompleteStudyTask"))
            // Device and Room commit before the controller's final Compose refresh. Wait for the real UI acknowledgement.
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasText("任务已完成并同步；航能只来自有效学习时间") and hasAnyAncestor(hasTestTag("V4DeviceSurface"))).fetchSemanticsNodes().isNotEmpty() &&
                    runCatching { inside(hasTestTag("V4CompleteStudyTask")).assertIsNotEnabled() }.isSuccess
            }
            inside(hasTestTag("V4CompleteStudyTask")).assertIsNotEnabled()
            compose.waitUntil(15_000) { readMirror()?.v5?.energy?.balanceUnits == 120L }
            val evidence = kotlinx.serialization.json.buildJsonObject {
                put("status", kotlinx.serialization.json.JsonPrimitive("passed"))
                put("profile", kotlinx.serialization.json.JsonPrimitive(profile))
                put("normalClock", kotlinx.serialization.json.JsonPrimitive(true))
                put("elapsedMillis", kotlinx.serialization.json.JsonPrimitive(endedAt - startedAt))
                put("effectiveSeconds", kotlinx.serialization.json.JsonPrimitive(60))
                put("balanceEnergyUnitsAfterCompletion", kotlinx.serialization.json.JsonPrimitive(after.snapshot.v5!!.energy.balanceUnits))
                put("verifiedLockSeconds", kotlinx.serialization.json.JsonPrimitive(after.snapshot.v5!!.study.totalVerifiedLockSeconds))
                put("ordinaryFallbackExplicit", kotlinx.serialization.json.JsonPrimitive(true))
                put("automaticQueue", kotlinx.serialization.json.JsonPrimitive(true))
                put("occurrenceId", kotlinx.serialization.json.JsonPrimitive(queued.occurrenceId))
                put("completionVersion", kotlinx.serialization.json.JsonPrimitive(occurrence.completionVersion))
                put("taskCompletionAddedEnergy", kotlinx.serialization.json.JsonPrimitive(false))
            }
            val evidenceFile = File(context.getExternalFilesDir(null), "qa/v5-normal-study-${UUID.randomUUID()}.json")
            evidenceFile.parentFile!!.mkdirs()
            FileOutputStream(evidenceFile).use { it.write(evidence.toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
            scenario.recreate(); waitTag("V4DeviceSurface")
            assertEquals(120L, readDevice().snapshot.v5!!.energy.balanceUnits)
            assertEquals(1, readDevice().taskCompletions.size)
        } finally {
            scenario?.close(); InstrumentationRegistry.getInstrumentation().waitForIdleSync(); guard.restore()
        }
    }

    private fun openTerminal() {
        compose.onNodeWithText("设备", useUnmergedTree = true).performClick(); waitTag("V4OpenDevice")
        compose.onNodeWithTag("V4OpenDevice").performScrollTo().performClick(); waitTag("V4DeviceSurface")
    }
    private fun closeTerminal() { compose.onNodeWithTag("V4CloseDevice").performClick(); waitTag("V4OpenDevice") }
    private fun inside(matcher: SemanticsMatcher) = compose.onNode(matcher and hasAnyAncestor(hasTestTag("V4DeviceSurface")))
    private fun waitStudyPhase(phase: DeviceSessionPhase) {
        val matcher = if (phase == DeviceSessionPhase.REST) hasText("结束休息，返回准备")
            else hasTestTag("expedition-focus-state") and hasText(phaseTitle(phase))
        scrollInside(matcher)
        inside(matcher).assertIsDisplayed()
    }
    private fun scrollInside(matcher: SemanticsMatcher) {
        // Persistent state can precede the controller projection; wait for the relevant branch to be rendered.
        // Retry semantic scrolling because LazyColumn may not compose its result/rest item until that refresh.
        compose.waitUntil(15_000) {
            if (runCatching { inside(matcher).isDisplayed() }.getOrDefault(false)) true
            else runCatching {
                    compose.onAllNodes(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("V4DeviceSurface"))).onFirst().performScrollToNode(matcher)
                inside(matcher).isDisplayed()
            }.getOrDefault(false)
        }
    }
    private fun clickInside(matcher: SemanticsMatcher) {
        scrollInside(matcher)
        compose.waitUntil(15_000) { runCatching { inside(matcher).assertIsEnabled() }.isSuccess }
        inside(matcher).performClick()
    }
    private fun clickOption(id: String) = clickInside(hasTestTag("V4Option-$id"))
    private fun launchProfile(): ActivityScenario<MainActivity> = ActivityScenario.launch(
        Intent(context, MainActivity::class.java).putExtra("expeditionProfile", profile)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    private fun waitTag(tag: String) { compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle() }
    private fun readDevice(): ExpeditionDeviceState = requireNotNull(AtomicExpeditionStore(deviceDirectory).read())
    private fun readMirror(): ExpeditionSnapshot? = runBlocking {
        StudyDatabase.open(context, profile).dao().meta("expedition.snapshot")?.let { expeditionJson.decodeFromString<ExpeditionSnapshot>(it) }
    }
    private fun waitDevice(predicate: (ExpeditionDeviceState) -> Boolean) { compose.waitUntil(15_000) { runCatching { predicate(readDevice()) }.getOrDefault(false) }; compose.waitForIdle() }
    private fun assertSameProgress(expected: ExpeditionSnapshot, actual: ExpeditionSnapshot) {
        assertEquals(expected.worldId, actual.worldId); assertEquals(expected.controllerId, actual.controllerId)
        assertEquals(expected.active, actual.active); assertEquals(expected.focus, actual.focus)
        assertEquals(expected.v5,actual.v5)
        assertEquals(expected.inventory, actual.inventory); assertEquals(expected.completedExpeditions, actual.completedExpeditions)
    }
}

/**
 * A precise backup of this one demo namespace, not an import (which deliberately rewrites outbox
 * states). All original rows retain SQLite value types and serialized payload bytes. The original
 * device and restore directories are atomically moved aside and restored after the Activity closes.
 * If restoration fails the fsynced backup remains in files/qa-expedition-integration-* for recovery.
 */
internal class ExactDemoNamespaceGuard(private val context: Context, private val profile: String) {
    private val db = StudyDatabase.open(context, profile)
    private val safety = File(context.filesDir, "qa-expedition-integration-${UUID.randomUUID()}")
    private val databaseBackup = File(safety, "room-exact.bin")
    private val originalDirectories = listOf("device-$profile", "backup-$profile")
    private val moved = mutableListOf<String>()
    private var databaseSaved = false
    private var prepared = false

    fun prepare() {
        require(profile in setOf("expedition-demo", "expedition-simulator"))
        check(safety.mkdirs())
        writeDatabase(databaseBackup)
        databaseSaved = true
        originalDirectories.forEach { name ->
            val source = guardedDirectory(name)
            if (source.exists()) {
                check(source.renameTo(File(safety, name))) { "Cannot safely isolate $name; original data retained" }
                moved += name
            }
        }
        db.clearAllTables()
        prepared = true
    }

    fun restore() {
        if (!databaseSaved) return
        // Restoration reads the durable safety file itself, ensuring the backup is usable.
        db.runInTransaction {
            val sql = db.openHelper.writableDatabase
            sql.execSQL("PRAGMA defer_foreign_keys=ON")
            val tables = tableNames(sql)
            tables.reversed().forEach { sql.execSQL("DELETE FROM `$it`") }
            DataInputStream(databaseBackup.inputStream().buffered()).use { input ->
                check(input.readInt() == 0x45585033)
                repeat(input.readInt().also { check(it in 0..64) }) {
                    val name = input.text()
                    check(name in tables)
                    val columns = List(input.readInt().also { check(it in 1..128) }) { input.text() }
                    repeat(input.readInt().also { check(it in 0..2_000_000) }) {
                        val values = ContentValues()
                        columns.forEach { column ->
                            when (input.readByte().toInt()) {
                                Cursor.FIELD_TYPE_NULL -> values.putNull(column)
                                Cursor.FIELD_TYPE_INTEGER -> values.put(column, input.readLong())
                                Cursor.FIELD_TYPE_FLOAT -> values.put(column, input.readDouble())
                                Cursor.FIELD_TYPE_STRING -> values.put(column, input.text())
                                Cursor.FIELD_TYPE_BLOB -> values.put(column, input.bytes())
                                else -> error("Invalid SQLite backup value")
                            }
                        }
                        check(sql.insert(name, SQLiteDatabase.CONFLICT_ABORT, values) != -1L)
                    }
                }
            }
        }
        val verification = File(safety, "room-restored.bin")
        writeDatabase(verification)
        check(expeditionSha(databaseBackup.readBytes()) == expeditionSha(verification.readBytes())) {
            "Demo Room restoration differs; exact safety backup retained at ${safety.absolutePath}"
        }
        originalDirectories.forEach { name ->
            val target = guardedDirectory(name)
            if (prepared && target.exists()) check(target.deleteRecursively()) { "Cannot remove test-created $name" }
            if (name in moved) check(File(safety, name).renameTo(target)) { "Original $name remains in ${safety.absolutePath}" }
        }
        check(safety.canonicalFile.parentFile == context.filesDir.canonicalFile)
        check(safety.name.startsWith("qa-expedition-integration-"))
        check(safety.deleteRecursively())
    }

    private fun guardedDirectory(name: String): File {
        require(name in originalDirectories)
        val path = File(context.filesDir, name).canonicalFile
        check(path.parentFile == context.filesDir.canonicalFile && path.name == name)
        return path
    }

    private fun tableNames(sql: SupportSQLiteDatabase): List<String> = sql.query(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table') ORDER BY name"
    ).use { cursor -> buildList { while (cursor.moveToNext()) { val name = cursor.getString(0); check(name.matches(Regex("[A-Za-z0-9_]+"))); add(name) } } }

    private fun writeDatabase(file: File) {
        db.runInTransaction {
            FileOutputStream(file).use { stream ->
                val output = DataOutputStream(stream.buffered())
                val sql = db.openHelper.writableDatabase
                val tables = tableNames(sql)
                output.writeInt(0x45585033); output.writeInt(tables.size)
                tables.forEach { table ->
                    output.text(table)
                    sql.query("SELECT * FROM `$table` ORDER BY rowid").use { cursor ->
                        output.writeInt(cursor.columnCount)
                        cursor.columnNames.forEach { output.text(it) }
                        output.writeInt(cursor.count)
                        while (cursor.moveToNext()) for (column in 0 until cursor.columnCount) {
                            val type = cursor.getType(column)
                            output.writeByte(type)
                            when (type) {
                                Cursor.FIELD_TYPE_INTEGER -> output.writeLong(cursor.getLong(column))
                                Cursor.FIELD_TYPE_FLOAT -> output.writeDouble(cursor.getDouble(column))
                                Cursor.FIELD_TYPE_STRING -> output.text(cursor.getString(column))
                                Cursor.FIELD_TYPE_BLOB -> output.bytes(cursor.getBlob(column))
                            }
                        }
                    }
                }
                output.flush(); stream.fd.sync()
            }
        }
    }
    private fun DataOutputStream.text(value: String) = bytes(value.toByteArray(Charsets.UTF_8))
    private fun DataOutputStream.bytes(value: ByteArray) { writeInt(value.size); write(value) }
    private fun DataInputStream.text(): String = bytes().toString(Charsets.UTF_8)
    private fun DataInputStream.bytes(): ByteArray = ByteArray(readInt().also { check(it in 0..268_435_456) }).also { readFully(it) }
}
