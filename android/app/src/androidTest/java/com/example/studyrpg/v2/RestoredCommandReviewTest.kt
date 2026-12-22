package com.example.studyrpg.v2

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.backup.BackupRepository
import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.debug.deviceSimulator.*
import com.example.studyrpg.feature.device.*
import com.example.studyrpg.feature.tasks.TaskRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.decodeFromJsonElement
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RestoredCommandReviewTest {
    @Test fun cancellationFailureBeforeCommitRecoversOnlyCancellationAndLeavesNextSequenceUsable() = runBlocking {
        val f = fixture()
        try {
            val row = f.enqueuePurchase()
            f.restore()
            assertEquals("COMMAND_REVIEW_REQUIRED", f.sync().syncNow().errorCode)
            val before = f.simulator.world
            // A preflight ACK failure is a separate boundary: user intent has not yet
            // committed, so the restored request must remain unconfirmed and unspent.
            f.requests.clear()
            f.faultAtMessage["ACK_EVENTS"] = SimulatorFault.FAIL_BEFORE_COMMIT
            try { f.sync().resolveRestoredCommand(row.commandId, true); fail("Preflight ACK must fail") }
            catch (failure: IllegalStateException) { assertEquals("注入落盘失败；原档案保持不变", failure.message) }
            assertEquals("RECONFIRM", f.db.dao().command(row.commandId)!!.state)
            assertNull(f.db.dao().meta("commandDecision:${row.commandId}"))
            assertEquals(before, f.simulator.world)
            assertTrue(f.requests.none { it.type == "ABANDON_COMMAND" || it.type == "WORLD_COMMAND" })
            // Arm the economic boundary only as the wrapper receives ABANDON_COMMAND;
            // HELLO, snapshot recovery and their ACKs must not consume this injection.
            f.faultAtMessage["ABANDON_COMMAND"] = SimulatorFault.FAIL_BEFORE_COMMIT
            try { f.sync().resolveRestoredCommand(row.commandId, true); fail("Injected cancellation must fail") }
            catch (failure: ProtocolException) { assertEquals("RESULT_UNKNOWN", failure.code) }
            assertTrue(f.faultAtMessage.isEmpty())
            assertEquals(before, f.simulator.world)
            assertEquals("RECONCILE", f.db.dao().command(row.commandId)!!.state)
            assertEquals("ABANDON", f.db.dao().meta("commandDecision:${row.commandId}"))
            assertEquals(0L, f.simulator.world.commandHighWater)
            SyncStore(f.db).initialize()
            f.requests.clear()
            assertTrue(f.sync().syncNow().success)
            assertTrue(f.requests.any { it.type == "GET_COMMAND_STATUS" })
            val cancellation = f.requests.single { it.type == "ABANDON_COMMAND" }
            assertEquals(StudyPalProtocol.json.decodeFromString<WorldCommand>(row.payload),
                StudyPalProtocol.json.decodeFromJsonElement<WorldCommand>(cancellation.payload))
            assertTrue(f.requests.none { it.type == "WORLD_COMMAND" })
            assertEquals("REJECTED", f.db.dao().command(row.commandId)!!.state)
            assertTrue(f.db.dao().command(row.commandId)!!.result!!.contains("USER_CANCELLED"))
            assertEquals(10L, f.simulator.world.stardust)
            assertEquals(1L, f.simulator.world.commandHighWater)
            val next = f.enqueuePurchase()
            assertEquals(2L, next.commandSeq)
            assertTrue(f.sync().syncNow().success)
            assertEquals("CONFIRMED", f.db.dao().command(next.commandId)!!.state)
            assertEquals(5L, f.simulator.world.stardust)
            assertEquals(1, f.simulator.world.inventory.count { it.itemId == "path_light" })
        } finally { f.db.close() }
    }

    @Test fun cancellationCommittedButResponseLostIsQueriedWithoutExecutingOriginalPurchase() = runBlocking {
        val f = fixture()
        try {
            val row = f.enqueuePurchase()
            f.restore()
            val before = f.simulator.world
            f.faultAtMessage["ABANDON_COMMAND"] = SimulatorFault.DROP_NEXT_RESPONSE
            try { f.sync().resolveRestoredCommand(row.commandId, true); fail("Response must be lost") }
            catch (_: ProtocolException) { }
            assertEquals(before.stardust, f.simulator.world.stardust)
            assertEquals(before.revision, f.simulator.world.revision)
            assertEquals(before.lastEventSeq, f.simulator.world.lastEventSeq)
            assertEquals(1L, f.simulator.world.commandHighWater)
            SyncStore(f.db).initialize()
            f.requests.clear()
            assertTrue(f.sync().syncNow().success)
            assertTrue(f.requests.any { it.type == "GET_COMMAND_STATUS" })
            assertTrue(f.requests.none { it.type == "WORLD_COMMAND" || it.type == "ABANDON_COMMAND" })
            assertEquals("REJECTED", f.db.dao().command(row.commandId)!!.state)
            assertTrue(f.simulator.world.inventory.none { it.itemId == "path_light" })
        } finally { f.db.close() }
    }

    @Test fun explicitConfirmationPreservesOriginalRequestAndLaterRestoreCannotCancelExecutedPurchase() = runBlocking {
        val f = fixture()
        try {
            val row = f.enqueuePurchase()
            val oldBackup = f.backup.exportBytes()
            f.restore(oldBackup)
            f.requests.clear()
            val result = f.sync().resolveRestoredCommand(row.commandId, false)
            assertEquals(CommandStatus.APPLIED, result.status)
            val transmitted = f.requests.single { it.type == "WORLD_COMMAND" }
            assertEquals(row.commandId, transmitted.messageId)
            assertEquals(StudyPalProtocol.json.decodeFromString<WorldCommand>(row.payload),
                StudyPalProtocol.json.decodeFromJsonElement<WorldCommand>(transmitted.payload))
            assertEquals(5L, f.simulator.world.stardust)
            f.restore(oldBackup)
            f.requests.clear()
            val alreadyExecuted = f.sync().resolveRestoredCommand(row.commandId, true)
            assertEquals(CommandStatus.APPLIED, alreadyExecuted.status)
            assertEquals("CONFIRMED", f.db.dao().command(row.commandId)!!.state)
            assertTrue(f.requests.none { it.type == "WORLD_COMMAND" || it.type == "ABANDON_COMMAND" })
            assertEquals(5L, f.simulator.world.stardust)
            assertEquals(1, f.simulator.world.inventory.count { it.itemId == "path_light" })
        } finally { f.db.close() }
    }

    private class Fixture(val db: StudyDatabase, val simulator: DeviceSimulator, val gateway: DeviceGateway,
                          val tasks: TaskRepository, val backup: BackupRepository, val requests: MutableList<ProtocolEnvelope>,
                          val faultAtMessage: MutableMap<String, SimulatorFault>) {
        fun sync() = DeviceSyncCoordinator(gateway, RoomSyncAdapter(db, tasks))
        suspend fun enqueuePurchase() = OutboxRepository(db).enqueueWorldCommand(WorldCommand(
            UUID.randomUUID().toString(), 0, SyncStore(db).controllerId(), simulator.world.worldId,
            worldEpoch = simulator.world.worldEpoch, expectedRevision = simulator.world.revision,
            kind = WorldCommandKind.BUY_DECOR, targetId = "path_light"))
        suspend fun restore(bytes: ByteArray? = null) {
            val contents = bytes ?: backup.exportBytes()
            backup.importBackup(contents, BackupRepository.hash(contents))
            SyncStore(db).initialize()
        }
    }

    private suspend fun fixture(): Fixture {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudyDatabase::class.java).build()
        val content = GameContent.parse(context.assets.open("game_rules.v1.json").bufferedReader().use { it.readText() },
            context.assets.open("game_catalog.v1.json").bufferedReader().use { it.readText() })
        val controller = SyncStore(db).initialize()
        val clock = ManualSimulatorClock()
        val simulator = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = controller)
        simulator.start(600, LockMode.UNLOCKED); clock.advanceMillis(600_000); simulator.poll()
        val underlying = SimulatorGateway(simulator)
        val requests = mutableListOf<ProtocolEnvelope>()
        val faultAtMessage = mutableMapOf<String, SimulatorFault>()
        val gateway = object : DeviceGateway by underlying {
            override suspend fun exchange(request: ProtocolEnvelope): ProtocolEnvelope {
                requests += request
                faultAtMessage.remove(request.type)?.let(simulator::injectFault)
                return underlying.exchange(request)
            }
        }
        gateway.connect(simulator.world.deviceId)
        val hello = gateway.connection.value.hello!!
        SyncStore(db).bind(DeviceBindingEntity(hello.deviceId, hello.worldId, hello.worldEpoch, controller))
        gateway.confirmIdentity(hello.identity)
        val tasks = TaskRepository(db); tasks.initialize()
        val result = Fixture(db, simulator, gateway, tasks,
            BackupRepository(db, "simulator", File(context.cacheDir, "review-backup-${UUID.randomUUID()}")), requests, faultAtMessage)
        assertTrue(result.sync().syncNow().success)
        return result
    }
}
