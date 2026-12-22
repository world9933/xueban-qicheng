package com.example.studyrpg.v3

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.app.AppController
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.core.model.SessionEndReason
import com.example.studyrpg.expedition.core.ExpeditionContent
import com.example.studyrpg.expedition.core.ExpeditionAction
import com.example.studyrpg.expedition.core.ExpeditionActionKind
import com.example.studyrpg.expedition.core.ExpeditionStatus
import com.example.studyrpg.expedition.runtime.*
import com.example.studyrpg.feature.tasks.TaskEdit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

private class ExpeditionTestContext(base: Context, private val root: File) : ContextWrapper(base) {
    private val namespace = "${base.packageName}.runtime.${UUID.randomUUID()}"
    override fun getApplicationContext(): Context = this
    override fun getPackageName(): String = namespace
    override fun getFilesDir(): File = File(root, "files").also { check(it.isDirectory || it.mkdirs()) }
    override fun getDatabasePath(name: String): File = File(File(root, "databases").also { check(it.isDirectory || it.mkdirs()) }, name)
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).absolutePath, factory, errorHandler)
}

@RunWith(AndroidJUnit4::class)
class ExpeditionTaskCompletionTest {
    private suspend fun awaitState(condition: () -> Boolean) {
        withTimeout(15_000) { while (!withContext(Dispatchers.Main) { condition() }) delay(25) }
    }

    @Test fun F10_appCompletionAndQueueSyncNeverCreditExpeditionFocus(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = File(app.cacheDir, "expedition-completion-test-${UUID.randomUUID()}").also { check(it.mkdirs()) }
        val context = ExpeditionTestContext(app, root)
        val host = withContext(Dispatchers.Main) { AppController(context, "expedition-simulator") }
        var controller: ExpeditionController? = null
        try {
            awaitState { host.state.loaded || host.state.error != null }
            assertNull(host.state.error)
            val active = withContext(Dispatchers.Main) { ExpeditionController(host) }.also { controller = it }
            awaitState { active.error != null || (active.deviceState != null && active.mirror != null) }
            assertNull(active.error)
            assertEquals(DeviceSessionPhase.IDLE, active.deviceState!!.phase)
            val before = active.deviceState!!.snapshot.focus

            val listId = host.db.dao().lists().single { it.deletedAt == null }.id
            val nodeId = host.tasks.saveTask(TaskEdit(listId = listId, title = "只勾选，不计专注", planDate = AppController.today()))
            val occurrence = host.db.dao().occurrences().single { it.nodeId == nodeId }
            host.tasks.setQueued(occurrence.id, true)
            withContext(Dispatchers.Main) { active.syncQueue() }
            awaitState { !active.busy && active.deviceState!!.taskQueue.any { it.occurrenceId == occurrence.id } }
            assertEquals(before, active.deviceState!!.snapshot.focus)

            // Use the actual App completion entry point, not a direct database update.
            withContext(Dispatchers.Main) { host.complete(nodeId, true) }
            awaitState { !host.state.busy && host.state.tasks.isCompleted(nodeId) }
            assertEquals("COMPLETED", host.db.dao().occurrence(occurrence.id)!!.status)
            withContext(Dispatchers.Main) { active.syncQueue() }
            awaitState { !active.busy && active.deviceState!!.taskQueue.isEmpty() }
            withContext(Dispatchers.Main) { active.sync() }
            awaitState { !active.busy }

            val after = active.deviceState!!
            assertEquals(DeviceSessionPhase.IDLE, after.phase)
            assertNull(after.session)
            assertTrue(after.sessions.isEmpty())
            assertEquals(before.totalCreditedSeconds, after.snapshot.focus.totalCreditedSeconds)
            assertEquals(before.reserveSeconds, after.snapshot.focus.reserveSeconds)
            assertEquals(before.netAllocatedSeconds, after.snapshot.focus.netAllocatedSeconds)
            assertEquals(before, after.snapshot.focus)
            assertEquals(before, active.mirror!!.focus)
            assertTrue(host.db.dao().sessions().isEmpty())
            val durable = AtomicExpeditionStore(File(context.filesDir, "device-expedition-simulator")).read()!!
            assertEquals(before, durable.snapshot.focus)
            assertEquals(DeviceSessionPhase.IDLE, durable.phase)
        } finally {
            withContext(Dispatchers.Main) {
                controller?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
                host.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
            host.db.close()
            check(root.deleteRecursively())
        }
    }
}

@RunWith(AndroidJUnit4::class)
class ExpeditionControllerLifecycleTest {
    private suspend fun awaitState(condition: () -> Boolean) {
        withTimeout(15_000) { while (!withContext(Dispatchers.Main) { condition() }) delay(25) }
    }

    private suspend fun verifyRetry(initialDeviceUnavailable: Boolean) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = File(app.cacheDir, "expedition-controller-test-${UUID.randomUUID()}").also { check(it.mkdirs()) }
        val context = ExpeditionTestContext(app, root)
        val host = withContext(Dispatchers.Main) { AppController(context, "expedition-simulator") }
        var controller: ExpeditionController? = null
        try {
            awaitState { host.state.loaded || host.state.error != null }
            assertNull(host.state.error)
            val blocker = File(context.filesDir, "device-expedition-simulator")
            if (initialDeviceUnavailable) blocker.writeText("injected path obstruction")
            else host.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_initial_mirror BEFORE INSERT ON metadata WHEN NEW.`key` = 'expedition.snapshot' BEGIN SELECT RAISE(ABORT, 'injected initial mirror failure'); END")
            val active = withContext(Dispatchers.Main) { ExpeditionController(host) }.also { controller = it }
            awaitState { active.error != null }
            if (initialDeviceUnavailable) {
                assertNull(active.deviceState)
                check(blocker.delete())
            } else host.db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_initial_mirror")
            withContext(Dispatchers.Main) { active.retryRestore() }
            awaitState { active.error == null && active.deviceState != null && !active.busy }
            assertNotNull(active.mirror)
            // Retry again to exercise idempotent ticker startup; the first timer must not be replaced or duplicated.
            withContext(Dispatchers.Main) { active.retryRestore() }
            awaitState { !active.busy && active.error == null }
            withContext(Dispatchers.Main) { active.start(1, false, null) }
            awaitState { active.deviceState?.phase == DeviceSessionPhase.FOCUSING }
            awaitState { (active.deviceState?.session?.effectiveSeconds ?: 0) >= 1 }
            assertTrue(active.deviceState!!.session!!.effectiveSeconds < 60)
        } finally {
            withContext(Dispatchers.Main) {
                controller?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
                host.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
            host.db.close()
            check(root.deleteRecursively())
        }
    }

    @Test fun initialMirrorFailureCanRecoverAndStartNormalTicker(): Unit = runBlocking { verifyRetry(false) }
    @Test fun initialDeviceFailureRetriesConstructionWithoutLateinitCrash(): Unit = runBlocking { verifyRetry(true) }
}

@RunWith(AndroidJUnit4::class)
class AndroidRealTimeTest {
    /** Defaults to one actual minute. A separate argument can request up to 25 actual minutes. */
    @Test fun normalTimerUsesSystemClockAndSettlesExactlyPlannedSeconds(): Unit = runBlocking {
        val configured = InstrumentationRegistry.getArguments().getString("expeditionRealTimeSeconds")
        val plannedSeconds = configured?.toLongOrNull() ?: if (configured == null) 60L else error("expeditionRealTimeSeconds must be an integer")
        require(plannedSeconds in 60..1500) { "expeditionRealTimeSeconds must be in 60..1500" }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.cacheDir, "expedition-real-clock-${UUID.randomUUID()}").also { check(it.mkdirs()) }
        try {
            val content = ExpeditionContent.parse(context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { it.readText() })
            val clock = AndroidExpeditionClock()
            val device = ExpeditionDevice(content, AtomicExpeditionStore(directory), clock, "expedition-simulator", "real-clock-test")
            if (plannedSeconds > 60) {
                fun action(kind: ExpeditionActionKind, expeditionId: Int? = null) {
                    val snapshot = device.state.snapshot
                    val result = device.applyHardwareAction(ExpeditionAction("real-time-${snapshot.lastActionSeq + 1}",
                        snapshot.lastActionSeq + 1, snapshot.worldId, snapshot.worldEpoch, kind, expeditionId = expeditionId))
                    assertTrue(result.result.accepted)
                }
                action(ExpeditionActionKind.SKIP_TUTORIAL)
                action(ExpeditionActionKind.SELECT_EXPEDITION, 1)
            }
            device.start(plannedSeconds)
            val started = SystemClock.elapsedRealtime()
            val timeoutMillis = plannedSeconds * 1000 + 15_000
            val progressFile = File(context.getExternalFilesDir(null), "qa/expedition-real-time-$plannedSeconds-progress.json")
            check(progressFile.parentFile!!.isDirectory || progressFile.parentFile!!.mkdirs())
            var reportedMinute = -1L
            withTimeout(timeoutMillis) {
                while (device.state.phase == DeviceSessionPhase.FOCUSING) {
                    delay(100); device.poll()
                    val elapsedSeconds = (SystemClock.elapsedRealtime() - started) / 1000
                    if (elapsedSeconds / 60 != reportedMinute) {
                        reportedMinute = elapsedSeconds / 60
                        progressFile.writeText("{\"plannedSeconds\":$plannedSeconds,\"elapsedSeconds\":$elapsedSeconds,\"committedSeconds\":${device.state.session?.committedEffectiveSeconds ?: 0},\"phase\":\"${device.state.phase}\"}")
                    }
                }
            }
            val elapsed = SystemClock.elapsedRealtime() - started
            assertTrue("Must observe actual elapsed time; planned=$plannedSeconds elapsed=$elapsed", elapsed >= plannedSeconds * 1000 - 100)
            assertTrue("Normal poll should settle within its timeout; elapsed=$elapsed", elapsed < timeoutMillis)
            assertEquals(DeviceSessionPhase.RESULT, device.state.phase)
            val session = device.state.sessions.single()
            assertEquals(SessionEndReason.TARGET_REACHED, session.endReason)
            assertEquals(plannedSeconds, session.effectiveSeconds)
            assertEquals(plannedSeconds, session.committedEffectiveSeconds)
            assertEquals(plannedSeconds, session.segments.sumOf { it.effectiveSeconds })
            assertEquals(plannedSeconds, device.state.snapshot.focus.totalCreditedSeconds)
            val allocatedSeconds = if (plannedSeconds > 60) minOf(plannedSeconds, 1200L) else 0L
            val reserveSeconds = plannedSeconds - allocatedSeconds
            assertEquals(allocatedSeconds, device.state.snapshot.focus.netAllocatedSeconds)
            assertEquals(reserveSeconds, device.state.snapshot.focus.reserveSeconds)
            if (plannedSeconds > 60) {
                assertEquals(allocatedSeconds, device.state.snapshot.active!!.allocatedSeconds)
                assertEquals(if (plannedSeconds >= 1200) ExpeditionStatus.READY else ExpeditionStatus.PREPARING, device.state.snapshot.active!!.status)
            }
            delay(250); device.poll()
            assertEquals(plannedSeconds, device.state.snapshot.focus.totalCreditedSeconds)
            val reopened = ExpeditionDevice(content, AtomicExpeditionStore(directory), clock, "expedition-simulator", "real-clock-test")
            assertEquals(device.durableState(), reopened.durableState())
            val report = File(context.getExternalFilesDir(null), "qa/expedition-real-time-$plannedSeconds.json")
            check(report.parentFile!!.isDirectory || report.parentFile!!.mkdirs())
            report.writeText("{\"clock\":\"SystemClock\",\"profile\":\"expedition-simulator\",\"plannedSeconds\":$plannedSeconds,\"elapsedMillis\":$elapsed,\"effectiveSeconds\":${session.effectiveSeconds},\"allocatedSeconds\":$allocatedSeconds,\"reserveSeconds\":$reserveSeconds,\"phase\":\"RESULT\",\"api\":${android.os.Build.VERSION.SDK_INT}}")
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("stream", "\nEXPEDITION_REALTIME plannedSeconds=$plannedSeconds elapsedMs=$elapsed effectiveSeconds=${session.effectiveSeconds} allocatedSeconds=$allocatedSeconds reserveSeconds=$reserveSeconds phase=RESULT clock=SystemClock profile=expedition-simulator\n")
            })
        } finally { check(directory.deleteRecursively()) }
    }
}
