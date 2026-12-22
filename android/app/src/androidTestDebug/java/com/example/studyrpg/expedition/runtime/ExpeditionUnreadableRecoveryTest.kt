package com.example.studyrpg.expedition.runtime

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.backup.BackupRepository
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.expedition.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ExpeditionUnreadableRecoveryTest {
    private lateinit var db: StudyDatabase
    private lateinit var root: File
    private lateinit var content: ExpeditionContent
    private lateinit var tasks: BackupRepository
    private lateinit var deviceDirectory: File
    private lateinit var backupDirectory: File
    private lateinit var original: ExpeditionDeviceState
    private lateinit var bundle: String
    private val profile = "expedition-simulator"
    private fun writeCheckedSlot(state: ExpeditionDeviceState, slot: Int, generation: Long) {
        val payload = expeditionJson.encodeToString(state)
        File(deviceDirectory, "expedition.slot$slot.json").writeText(buildJsonObject {
            put("generation", generation); put("sha256", expeditionSha(payload.toByteArray(Charsets.UTF_8))); put("payload", payload)
        }.toString())
    }
    @Before fun prepare() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        root = File(context.cacheDir, "qa-v4-recovery-${UUID.randomUUID()}").apply { check(mkdirs()) }
        deviceDirectory = File(root, "device"); backupDirectory = File(root, "backup")
        content = context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { ExpeditionContent.parse(it.readText()) }
        db = Room.inMemoryDatabaseBuilder(context, StudyDatabase::class.java).build()
        tasks = BackupRepository(db, profile, File(root, "task-safety"))
        val clock = ManualExpeditionClock()
        val device = ExpeditionDevice(content, AtomicExpeditionStore(deviceDirectory), clock, profile, "controller")
        device.start(61); clock.advance(61_000); device.poll()
        ExpeditionMirror(db, profile).accept(device.exportBackup())
        original = device.durableState()
        bundle = ExpeditionBackup(profile, backupDirectory, tasks, device).export()
        File(deviceDirectory, "expedition.slot0.json").writeText("corrupt-generation-zero")
        File(deviceDirectory, "expedition.slot1.json").writeText("corrupt-generation-one")
    }
    @After fun close() {
        db.close()
        val cache = ApplicationProvider.getApplicationContext<Context>().cacheDir.canonicalFile
        check(root.canonicalFile.parentFile == cache && root.name.startsWith("qa-v4-recovery-"))
        check(root.deleteRecursively())
    }
    @Test fun twoCorruptSlotsRecoverFromVerifiedBundleWithoutLosingOrRepeatingProgress() = runBlocking {
        val store = AtomicExpeditionStore(deviceDirectory)
        assertTrue(runCatching { store.read() }.isFailure)
        ExpeditionBackup.stageUnreadableRestore(bundle, profile, backupDirectory, deviceDirectory, tasks, content, original.snapshot)
        assertEquals("corrupt-generation-zero", File(deviceDirectory, "expedition.slot0.json").readText())
        assertEquals("corrupt-generation-one", File(deviceDirectory, "expedition.slot1.json").readText())
        assertTrue(File(backupDirectory, "restore-intent.json").isFile)
        // Recreate all runtime objects after staging, as if the process had stopped before writing its first valid generation.
        ExpeditionBackup.seedUnreadableDeviceFromPending(profile, backupDirectory, deviceDirectory, tasks, content, AtomicExpeditionStore(deviceDirectory))
        val seeded = AtomicExpeditionStore(deviceDirectory).read()!!
        assertEquals(original.snapshot, seeded.snapshot)
        ExpeditionBackup.seedUnreadableDeviceFromPending(profile, backupDirectory, deviceDirectory, tasks, content, AtomicExpeditionStore(deviceDirectory))
        assertEquals(seeded, AtomicExpeditionStore(deviceDirectory).read())
        val device = ExpeditionDevice(content, AtomicExpeditionStore(deviceDirectory), ManualExpeditionClock(), profile, "controller", deferBootRecovery = true)
        val recovery = ExpeditionBackup(profile, backupDirectory, tasks, device)
        assertTrue(recovery.recoverPending()); device.completeBootRecovery()
        ExpeditionMirror(db, profile).accept(device.exportBackup()); recovery.finishRestore()
        assertFalse(recovery.hasPendingRestore())
        assertEquals(61L, device.state.snapshot.v5!!.study.totalEffectiveSeconds)
        assertEquals(original.sessions, device.state.sessions)
        assertEquals(1, db.dao().sessions().size)
        assertTrue(db.dao().awards().isEmpty())
        val archive = backupDirectory.listFiles()!!.single { it.name.startsWith("unreadable-device-") }
        assertEquals("corrupt-generation-zero", File(archive, "expedition.slot0.json").readText())
        assertEquals("corrupt-generation-one", File(archive, "expedition.slot1.json").readText())
        assertTrue(File(archive, "ARCHIVE_COMPLETE").isFile)
    }
    @Test fun invalidOrOlderBundleDoesNotWriteIntentOrModifyCorruptOriginals() = runBlocking {
        val decoded = expeditionJson.decodeFromString<ExpeditionProfileBackup>(bundle)
        val invalid = expeditionJson.encodeToString(decoded.copy(deviceSha256 = "bad-sha"))
        assertTrue(runCatching { ExpeditionBackup.stageUnreadableRestore(invalid, profile, backupDirectory, deviceDirectory, tasks, content, original.snapshot) }.isFailure)
        assertTrue(runCatching { ExpeditionBackup.stageUnreadableRestore(bundle, profile, backupDirectory, deviceDirectory, tasks, content,
            original.snapshot.copy(revision = original.snapshot.revision + 1)) }.isFailure)
        assertTrue(runCatching { ExpeditionBackup.stageUnreadableRestore(expeditionJson.encodeToString(decoded.copy(profile = "expedition-demo")),
            profile, backupDirectory, deviceDirectory, tasks, content, original.snapshot) }.isFailure)
        assertFalse(File(backupDirectory, "restore-intent.json").exists())
        assertEquals("corrupt-generation-zero", File(deviceDirectory, "expedition.slot0.json").readText())
        assertEquals("corrupt-generation-one", File(deviceDirectory, "expedition.slot1.json").readText())
    }
    @Test fun survivingNewerOrDifferentWorldSlotBlocksOldBundleEvenWithNoAppMirror() = runBlocking {
        val memory = MemoryExpeditionStore().apply { value = original }
        val live = ExpeditionDevice(content, memory, ManualExpeditionClock(), profile, "controller")
        live.idle()
        val snapshot = live.state.snapshot
        assertTrue(live.applyHardwareAction(ExpeditionAction("new-progress", snapshot.lastActionSeq + 1,
            snapshot.worldId, snapshot.worldEpoch, ExpeditionActionKind.SKIP_TUTORIAL)).result.accepted)
        assertTrue(live.state.snapshot.revision > original.snapshot.revision)
        writeCheckedSlot(live.durableState(), 1, 100)
        val validOriginal = File(deviceDirectory, "expedition.slot1.json").readText()
        assertTrue(runCatching { AtomicExpeditionStore(deviceDirectory).read() }.isFailure)
        assertTrue(runCatching { ExpeditionBackup.stageUnreadableRestore(bundle, profile, backupDirectory, deviceDirectory, tasks, content, null) }.isFailure)
        assertFalse(File(backupDirectory, "restore-intent.json").exists())
        assertEquals(validOriginal, File(deviceDirectory, "expedition.slot1.json").readText())
        writeCheckedSlot(original.copy(snapshot = original.snapshot.copy(worldId = "different-world")), 1, 100)
        assertTrue(runCatching { ExpeditionBackup.stageUnreadableRestore(bundle, profile, backupDirectory, deviceDirectory, tasks, content, null) }.isFailure)
        assertFalse(File(backupDirectory, "restore-intent.json").exists())
    }
    @Test fun oneDamagedSlotRecoversAndInterruptedDualSeedResumesOnlyFromArchivedOriginals() = runBlocking {
        writeCheckedSlot(original, 1, 100)
        ExpeditionBackup.stageUnreadableRestore(bundle, profile, backupDirectory, deviceDirectory, tasks, content, null)
        ExpeditionBackup.seedUnreadableDeviceFromPending(profile, backupDirectory, deviceDirectory, tasks, content, AtomicExpeditionStore(deviceDirectory))
        val seeded = AtomicExpeditionStore(deviceDirectory).read()!!
        assertEquals(original.snapshot, seeded.snapshot)
        // Reproduce the byte-level state after only one of the two replacement generations committed.
        File(deviceDirectory, "expedition.slot0.json").writeText("corrupt-generation-zero")
        assertTrue(runCatching { AtomicExpeditionStore(deviceDirectory).read() }.isFailure)
        ExpeditionBackup.seedUnreadableDeviceFromPending(profile, backupDirectory, deviceDirectory, tasks, content, AtomicExpeditionStore(deviceDirectory))
        assertEquals(seeded, AtomicExpeditionStore(deviceDirectory).read())
        assertEquals(2, AtomicExpeditionStore(deviceDirectory).survivingStatesForRecovery().size)
        val archive = backupDirectory.listFiles()!!.single { it.name.startsWith("unreadable-device-") }
        assertEquals("corrupt-generation-zero", File(archive, "expedition.slot0.json").readText())
    }
    @Test fun checksumValidUnknownFutureEnumCannotBeOverwrittenThroughCorruptSlotRecovery() = runBlocking {
        val rawState = expeditionJson.parseToJsonElement(expeditionJson.encodeToString(original)).jsonObject
        val future = JsonObject(rawState + ("snapshot" to JsonObject(rawState.getValue("snapshot").jsonObject + mapOf(
            "rulesVersion" to JsonPrimitive(99), "scene" to JsonPrimitive("FUTURE_SCENE")))))
        val payload = future.toString()
        val raw = buildJsonObject { put("generation", 101); put("sha256", expeditionSha(payload.toByteArray())); put("payload", payload) }.toString()
        File(deviceDirectory, "expedition.slot1.json").writeText(raw)
        val error = runCatching { ExpeditionBackup.stageUnreadableRestore(bundle, profile, backupDirectory, deviceDirectory, tasks, content, null) }.exceptionOrNull()
        assertTrue(error is UnsupportedExpeditionStoreVersion)
        assertFalse(File(backupDirectory, "restore-intent.json").exists())
        assertEquals(raw, File(deviceDirectory, "expedition.slot1.json").readText())
    }
}
