package com.example.studyrpg.v3

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.backup.BackupRepository
import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.core.model.LockMode
import com.example.studyrpg.core.model.SessionEndReason
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*
import com.example.studyrpg.feature.tasks.TaskEdit
import com.example.studyrpg.feature.tasks.TaskRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Uses real SQLite transactions/files. No accelerated UI clock or actual user profile database is touched. */
@RunWith(AndroidJUnit4::class)
class ExpeditionStorageTest {
    private val profile = "expedition-simulator"
    private lateinit var context: Context
    private lateinit var directory: File
    private lateinit var db: StudyDatabase
    private lateinit var content: ExpeditionContent

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        directory = File(context.cacheDir, "expedition-storage-test-${UUID.randomUUID()}").also { check(it.mkdirs()) }
        db = openMirror()
        content = ExpeditionContent.parse(context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { it.readText() })
    }
    @After fun close() { db.close(); check(directory.deleteRecursively()) }
    private fun openMirror() = Room.databaseBuilder(context, StudyDatabase::class.java, File(directory, "mirror.db").absolutePath).build()
    private fun device(store: ExpeditionStateStore = MemoryExpeditionStore(), clock: ManualExpeditionClock = ManualExpeditionClock(), deferBootRecovery: Boolean = false) =
        ExpeditionDevice(content, store, clock, profile, "test-controller", deferBootRecovery)
    private fun complete(device: ExpeditionDevice, clock: ManualExpeditionClock) {
        device.start(60); clock.advance(60_000); device.poll()
    }
    private suspend fun rejects(block: suspend () -> Unit): Exception {
        try { block() } catch (error: Exception) { return error }
        throw AssertionError("Expected rejection before any commit or ACK")
    }
    private fun raw(state: ExpeditionDeviceState) = expeditionJson.encodeToString(state)
    private suspend fun sync(link: ExpeditionLink): ExpeditionSnapshot {
        // Same ordering as ExpeditionController.synchronizeLocked, with actual production participants.
        val confirmed = ExpeditionMirror(db, profile).accept(link.fetchRaw())
        link.acknowledge(confirmed.revision)
        return confirmed
    }

    @Test fun D04_D05_roomFailureRollsBackWholeMirrorAndAckObservesCommittedRowsFromAnotherConnection(): Unit = runBlocking {
        val underlying = MemoryExpeditionStore()
        var beforeWrite: ((ExpeditionDeviceState) -> Unit)? = null
        val observedStore = object : ExpeditionStateStore {
            override fun read() = underlying.read()
            override fun write(state: ExpeditionDeviceState) { beforeWrite?.invoke(state); underlying.write(state) }
        }
        val clock = ManualExpeditionClock(); val device = device(observedStore, clock)
        complete(device, clock)
        val link = ExpeditionLink(device, 23)
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_expedition_event BEFORE INSERT ON device_events BEGIN SELECT RAISE(ABORT, 'injected Room failure'); END")
        rejects { sync(link) }
        assertEquals(0L, device.durableState().acknowledgedRevision)
        assertTrue(db.dao().sessions().isEmpty()); assertTrue(db.dao().segments().isEmpty()); assertTrue(db.dao().events().isEmpty())
        assertNull(db.dao().meta("expedition.snapshot")); assertNull(db.dao().meta("expedition.device.raw"))
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_expedition_event")
        val reader = openMirror()
        var ackChecks = 0
        try {
            beforeWrite = { next ->
                if (next.acknowledgedRevision > underlying.read()!!.acknowledgedRevision) {
                    // A second SQLite connection can see these rows only after the mirror transaction commits.
                    runBlocking {
                        val saved = expeditionJson.decodeFromString<ExpeditionSnapshot>(reader.dao().meta("expedition.snapshot")!!)
                        assertEquals(next.acknowledgedRevision, saved.revision)
                        assertEquals(60L, reader.dao().sessions().single().effectiveSeconds)
                        assertEquals(60L, reader.dao().segments().sumOf { it.effectiveSeconds })
                        assertEquals(next.journal.size, reader.dao().events().size)
                    }
                    ackChecks++
                }
            }
            val confirmed = sync(link)
            assertEquals(confirmed.revision, device.durableState().acknowledgedRevision)
            assertEquals(1, ackChecks)
            repeat(2) { sync(link) }
            assertEquals(1, db.dao().sessions().size)
            assertEquals(device.state.journal.size, db.dao().events().size)
            assertEquals(1, ackChecks)
        } finally { beforeWrite = null; reader.close() }
        // The mirror survives closing its connection; repeated transfer never re-credits the device ledger.
        db.close(); db = openMirror()
        assertEquals(60L, db.dao().sessions().single().effectiveSeconds)
        assertEquals(60L, device.state.snapshot.focus.totalCreditedSeconds)
    }

    @Test fun D06_allUnknownVersionDimensionsPreserveRawAndCannotReplaceConfirmedMirror(): Unit = runBlocking {
        val clock = ManualExpeditionClock(); val device = device(clock = clock)
        complete(device, clock)
        val mirror = ExpeditionMirror(db, profile); val original = device.durableState()
        mirror.accept(raw(original))
        val confirmed = db.dao().meta("expedition.snapshot")
        val versions = listOf(original.snapshot.copy(gameMode = "FUTURE"), original.snapshot.copy(rulesVersion = 99),
            original.snapshot.copy(contentVersion = 99), original.snapshot.copy(snapshotSchemaVersion = 99),
            original.snapshot.copy(assetVersion = 99), original.snapshot.copy(protocolVersion = "9.9"))
        versions.forEach { snapshot ->
            val unknown = raw(original.copy(snapshot = snapshot))
            rejects { mirror.accept(unknown) }
            assertEquals(unknown, db.dao().meta("expedition.unsupported.raw"))
            assertEquals(confirmed, db.dao().meta("expedition.snapshot"))
            assertEquals(1, db.dao().sessions().size)
        }
        assertEquals(0L, device.durableState().acknowledgedRevision)
    }

    @Test fun staleConflictingAndForeignWorldSnapshotsCannotReplaceConfirmedRows(): Unit = runBlocking {
        val clock = ManualExpeditionClock(); val device = device(clock = clock)
        val old = device.exportBackup(); complete(device, clock)
        val original = device.durableState(); val mirror = ExpeditionMirror(db, profile)
        mirror.accept(raw(original)); val confirmed = db.dao().meta("expedition.device.raw")
        rejects { mirror.accept(old) }
        val alternatives = listOf(original.snapshot.copy(message = "same revision conflict"),
            original.snapshot.copy(worldId = "foreign", revision = original.snapshot.revision + 1),
            original.snapshot.copy(worldEpoch = 2, revision = original.snapshot.revision + 1),
            original.snapshot.copy(controllerId = "foreign", revision = original.snapshot.revision + 1),
            original.snapshot.copy(profile = "expedition-demo", revision = original.snapshot.revision + 1))
        alternatives.forEach { snapshot -> rejects { mirror.accept(raw(original.copy(snapshot = snapshot))) } }
        assertEquals(confirmed, db.dao().meta("expedition.device.raw"))
        assertEquals(1, db.dao().sessions().size)
    }

    @Test fun invalidSecondSessionRollsBackFirstSessionSegmentsAndMetadata(): Unit = runBlocking {
        val clock = ManualExpeditionClock(); val device = device(clock = clock); complete(device, clock)
        val original = device.durableState(); val session = original.sessions.single()
        val malformed = original.copy(sessions = listOf(session, session.copy(sessionId = "invalid", worldId = "foreign")))
        rejects { ExpeditionMirror(db, profile).accept(raw(malformed)) }
        assertTrue(db.dao().sessions().isEmpty()); assertTrue(db.dao().segments().isEmpty()); assertTrue(db.dao().events().isEmpty())
        assertNull(db.dao().meta("expedition.snapshot"))
    }

    @Test fun D08_completeRestoreRetainsSafetyBundleAndReplacesTasksWithoutMerging(): Unit = runBlocking {
        val tasks = TaskRepository(db); tasks.initialize()
        val list = db.dao().lists().single().id
        val originalTask = tasks.saveTask(TaskEdit(listId = list, title = "备份中的任务"))
        val device = device(AtomicExpeditionStore(File(directory, "device")))
        val backups = ExpeditionBackup(profile, File(directory, "restore"), BackupRepository(db, profile), device)
        val source = backups.export()
        tasks.saveTask(TaskEdit(listId = list, title = "备份以后新建"))
        backups.beginRestore(source)
        assertTrue(backups.hasPendingRestore())
        assertEquals(listOf(originalTask), db.dao().nodes().map { it.id })
        assertNotNull(device.durableState().restoreTransactionId)
        val safety = File(directory, "restore").listFiles()!!.single { it.name.startsWith("before-restore-") }
        val safetyBundle = expeditionJson.decodeFromString<ExpeditionProfileBackup>(safety.readText())
        assertEquals(2, BackupRepository(db, profile).preview(safetyBundle.tasks.toByteArray(Charsets.UTF_8)).taskCount)
        assertEquals(expeditionSha(safetyBundle.device.toByteArray(Charsets.UTF_8)), safetyBundle.deviceSha256)
        ExpeditionMirror(db, profile).accept(device.exportBackup())
        backups.finishRestore()
        assertFalse(backups.hasPendingRestore())
    }

    @Test fun D04_completeRestoreResumesAfterDeviceCommitAndRoomFailureWithoutReplayingDevice(): Unit = runBlocking {
        val tasks = TaskRepository(db); tasks.initialize()
        val list = db.dao().lists().single().id
        val first = tasks.saveTask(TaskEdit(listId = list, title = "恢复目标"))
        val deviceDirectory = File(directory, "device")
        val device = device(AtomicExpeditionStore(deviceDirectory))
        val restoreDirectory = File(directory, "restore")
        val backups = ExpeditionBackup(profile, restoreDirectory, BackupRepository(db, profile), device)
        val source = backups.export()
        tasks.saveTask(TaskEdit(listId = list, title = "当前任务"))
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_restored_task BEFORE INSERT ON task_nodes BEGIN SELECT RAISE(ABORT, 'injected restore failure'); END")
        rejects { backups.beginRestore(source) }
        assertTrue(backups.hasPendingRestore())
        assertEquals(2, db.dao().nodes().size)
        val committedDevice = device.durableState()
        assertNotNull(committedDevice.restoreTransactionId)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_restored_task")
        val restartedDevice = device(AtomicExpeditionStore(deviceDirectory))
        val restarted = ExpeditionBackup(profile, restoreDirectory, BackupRepository(db, profile), restartedDevice)
        assertTrue(restarted.recoverPending())
        assertEquals(committedDevice, restartedDevice.durableState())
        assertEquals(listOf(first), db.dao().nodes().map { it.id })
        assertTrue(restarted.recoverPending())
        assertEquals(committedDevice, restartedDevice.durableState())
        assertEquals(1, db.dao().nodes().size)
        ExpeditionMirror(db, profile).accept(restartedDevice.exportBackup())
        restarted.finishRestore()
        assertFalse(restarted.recoverPending())
    }

    @Test fun oldOrCrossProfileCompleteBackupIsRejectedBeforeRestoreIntentOrTaskReplacement(): Unit = runBlocking {
        val tasks = TaskRepository(db); tasks.initialize()
        val list = db.dao().lists().single().id
        tasks.saveTask(TaskEdit(listId = list, title = "旧任务"))
        val clock = ManualExpeditionClock(); val device = device(clock = clock)
        val restoreDirectory = File(directory, "restore")
        val backups = ExpeditionBackup(profile, restoreDirectory, BackupRepository(db, profile), device)
        val old = backups.export(); tasks.saveTask(TaskEdit(listId = list, title = "应保留的新任务"))
        complete(device, clock)
        val latest = device.durableState()
        rejects { backups.beginRestore(old) }
        val foreign = expeditionJson.decodeFromString<ExpeditionProfileBackup>(old).copy(profile = "expedition-demo")
        rejects { backups.beginRestore(expeditionJson.encodeToString(foreign)) }
        assertFalse(backups.hasPendingRestore())
        assertEquals(2, db.dao().nodes().size)
        assertEquals(latest, device.durableState())
    }

    @Test fun focusingRestoreIntentSurvivesPowerLossBeforeDeviceCommitWithoutBecomingStale(): Unit = runBlocking {
        val tasks = TaskRepository(db); tasks.initialize()
        val list = db.dao().lists().single().id
        val savedTask = tasks.saveTask(TaskEdit(listId = list, title = "专注中备份"))
        val deviceDirectory = File(directory, "device")
        val restoreDirectory = File(directory, "restore")
        val clock = ManualExpeditionClock()
        val original = device(AtomicExpeditionStore(deviceDirectory), clock)
        original.start(600); clock.advance(60_000); original.poll()
        val revision = original.durableState().snapshot.revision
        val backups = ExpeditionBackup(profile, restoreDirectory, BackupRepository(db, profile), original)
        val source = backups.export()
        tasks.saveTask(TaskEdit(listId = list, title = "恢复前的额外任务"))
        original.failNextWrite = true
        rejects { backups.beginRestore(source) }
        assertTrue(backups.hasPendingRestore())
        assertNull(AtomicExpeditionStore(deviceDirectory).read()!!.restoreTransactionId)

        clock.advance(86_400_000)
        val restarted = device(AtomicExpeditionStore(deviceDirectory), clock, deferBootRecovery = true)
        assertEquals(DeviceSessionPhase.FOCUSING, restarted.state.phase)
        assertEquals(revision, restarted.state.snapshot.revision)
        val recovery = ExpeditionBackup(profile, restoreDirectory, BackupRepository(db, profile), restarted)
        assertTrue(recovery.recoverPending())
        assertEquals(revision, restarted.state.snapshot.revision)
        assertEquals(listOf(savedTask), db.dao().nodes().map { it.id })
        restarted.completeBootRecovery()
        assertEquals(DeviceSessionPhase.RECOVERY, restarted.state.phase)
        assertEquals(revision + 1, restarted.state.snapshot.revision)
        ExpeditionMirror(db, profile).accept(restarted.exportBackup()); recovery.finishRestore()
        restarted.settleRecovery()
        assertEquals(60L, restarted.state.snapshot.focus.totalCreditedSeconds)
        assertEquals(SessionEndReason.POWER_LOSS, restarted.state.sessions.single().endReason)
        assertFalse(recovery.hasPendingRestore())
    }

    private class SimulatedProcessStop : Error("process stops after fsynced device commit")

    @Test fun focusingRestoreIntentSurvivesPowerLossAfterDeviceCommitWithoutReplayingIt(): Unit = runBlocking {
        val tasks = TaskRepository(db); tasks.initialize()
        val list = db.dao().lists().single().id
        val savedTask = tasks.saveTask(TaskEdit(listId = list, title = "设备已提交的恢复目标"))
        val deviceDirectory = File(directory, "device")
        val durable = AtomicExpeditionStore(deviceDirectory)
        var stopAfterRestoreCommit = false
        val crashingStore = object : ExpeditionStateStore {
            override fun read() = durable.read()
            override fun write(state: ExpeditionDeviceState) {
                durable.write(state)
                if (stopAfterRestoreCommit && state.restoreTransactionId != null) throw SimulatedProcessStop()
            }
        }
        val clock = ManualExpeditionClock()
        val original = device(crashingStore, clock)
        original.start(600); clock.advance(60_000); original.poll()
        val restoreDirectory = File(directory, "restore")
        val backups = ExpeditionBackup(profile, restoreDirectory, BackupRepository(db, profile), original)
        val source = backups.export()
        tasks.saveTask(TaskEdit(listId = list, title = "应被替换"))
        stopAfterRestoreCommit = true
        try { backups.beginRestore(source); fail("Must stop between device commit and recovery transition") }
        catch (_: SimulatedProcessStop) { /* The fsynced image is retained exactly as after a process stop. */ }
        val committed = durable.read()!!
        assertNotNull(committed.restoreTransactionId)
        assertEquals(DeviceSessionPhase.FOCUSING, committed.phase)
        assertTrue(backups.hasPendingRestore())

        clock.advance(86_400_000)
        val restarted = device(AtomicExpeditionStore(deviceDirectory), clock, deferBootRecovery = true)
        val recovery = ExpeditionBackup(profile, restoreDirectory, BackupRepository(db, profile), restarted)
        assertTrue(recovery.recoverPending())
        assertEquals(committed, restarted.durableState())
        assertEquals(listOf(savedTask), db.dao().nodes().map { it.id })
        restarted.completeBootRecovery()
        val recovered = restarted.durableState()
        assertEquals(committed.snapshot.revision + 1, recovered.snapshot.revision)
        assertEquals(60L, recovered.snapshot.focus.totalCreditedSeconds)
        assertEquals(DeviceSessionPhase.RECOVERY, recovered.phase)
        restarted.completeBootRecovery()
        assertEquals(recovered, restarted.durableState())
        ExpeditionMirror(db, profile).accept(restarted.exportBackup()); recovery.finishRestore()
        val older = expeditionJson.decodeFromString<ExpeditionProfileBackup>(source)
        rejects { restarted.validateBackup(older.device, older.deviceSha256) }
    }

    @Test fun noRestoreIntentStillRequiresRecoveryConfirmationAndNeverRelocksOrCreditsOfflineTime(): Unit = runBlocking {
        TaskRepository(db).initialize()
        val clock = ManualExpeditionClock()
        val deviceDirectory = File(directory, "device")
        val original = device(AtomicExpeditionStore(deviceDirectory), clock)
        original.start(600, LockMode.LOCKBOX); original.confirmDrawer()
        clock.advance(60_000); original.poll()
        val saved = original.durableState()
        clock.advance(86_400_000)
        val restarted = device(AtomicExpeditionStore(deviceDirectory), clock, deferBootRecovery = true)
        val backup = ExpeditionBackup(profile, File(directory, "restore"), BackupRepository(db, profile), restarted)
        assertFalse(backup.recoverPending())
        restarted.completeBootRecovery()
        assertEquals(DeviceSessionPhase.RECOVERY, restarted.state.phase)
        assertEquals(saved.snapshot.revision + 1, restarted.state.snapshot.revision)
        assertEquals(LockMode.LOCKBOX, restarted.state.session!!.lockMode)
        assertFalse(restarted.state.session!!.lockFlowEligible)
        val confirmed = restarted.durableState()
        restarted.completeBootRecovery(); clock.advance(60_000); restarted.poll()
        assertEquals(confirmed, restarted.durableState())
        restarted.settleRecovery()
        assertEquals(DeviceSessionPhase.RESULT, restarted.state.phase)
        assertEquals(60L, restarted.state.sessions.single().effectiveSeconds)
        assertEquals(SessionEndReason.POWER_LOSS, restarted.state.sessions.single().endReason)
        assertEquals(60L, restarted.state.snapshot.focus.totalCreditedSeconds)
    }

    @Test fun D07_D08_allFiveProfilesUseDifferentTaskDatabasesControllersAndBackupBoundaries(): Unit = runBlocking {
        val namespace = "${context.packageName}.expeditiontest.${UUID.randomUUID()}"
        val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = namespace
            override fun getDatabasePath(name: String): File = File(directory, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).absolutePath, factory, errorHandler)
        }
        val profiles = listOf("real", "simulator", "demo", "expedition-simulator", "expedition-demo")
        val databases = profiles.associateWith { StudyDatabase.open(isolated, it) }
        try {
            val controllers = mutableListOf<String>()
            val exported = mutableMapOf<String, ByteArray>()
            databases.forEach { (name, database) ->
                val tasks = TaskRepository(database); tasks.initialize()
                controllers += SyncStore(database).initialize()
                tasks.saveTask(TaskEdit(listId = database.dao().lists().single().id, title = "only-$name"))
                exported[name] = BackupRepository(database, name).exportBytes()
            }
            assertEquals(5, controllers.distinct().size)
            assertEquals(5, databases.values.map { it.openHelper.writableDatabase.path }.distinct().size)
            databases.forEach { (name, database) ->
                assertEquals(listOf("only-$name"), database.dao().nodes().map { it.title })
                profiles.filter { it != name }.forEach { other ->
                    rejects { BackupRepository(database, name).preview(exported.getValue(other)) }
                }
            }
        } finally { databases.values.forEach { it.close() } }
    }
}
