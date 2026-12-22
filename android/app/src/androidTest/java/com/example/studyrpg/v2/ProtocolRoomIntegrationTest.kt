package com.example.studyrpg.v2

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.StudyPalProtocol
import com.example.studyrpg.core.protocol.ProtocolEnvelope
import com.example.studyrpg.debug.deviceSimulator.*
import com.example.studyrpg.feature.device.*
import com.example.studyrpg.feature.tasks.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ProtocolRoomIntegrationTest {
    @Test fun compactedPrefixRestoresSnapshotAndOnlyAcksDurableRetainedEvents() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudyDatabase::class.java).build()
        try {
            val content = GameContent.parse(context.assets.open("game_rules.v1.json").bufferedReader().use { it.readText() }, context.assets.open("game_catalog.v1.json").bufferedReader().use { it.readText() })
            val clock = ManualSimulatorClock()
            val store = SyncStore(db); val controller = store.initialize()
            val simulator = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = controller)
            repeat(2) { simulator.start(60, LockMode.UNLOCKED); clock.advanceMillis(60_000); simulator.poll() }
            // Simulate a prior acknowledged owner database that has since been lost. Device
            // compaction is allowed only after that prior durable ACK; no new ACK is invented.
            simulator.acknowledgeEvents(simulator.world.lastEventSeq)
            simulator.compactAcknowledgedEvents(simulator.world.lastEventSeq)
            val underlying = SimulatorGateway(simulator)
            val acknowledged = mutableListOf<Long>()
            val gateway = object : DeviceGateway by underlying {
                override suspend fun exchange(request: ProtocolEnvelope): ProtocolEnvelope {
                    if (request.type == "ACK_EVENTS") acknowledged += request.payload.getValue("throughSeq").toString().toLong()
                    return underlying.exchange(request)
                }
            }
            gateway.connect(simulator.world.deviceId)
            val hello = gateway.connection.value.hello!!
            store.bind(DeviceBindingEntity(hello.deviceId, hello.worldId, hello.worldEpoch, controller))
            gateway.confirmIdentity(hello.identity)
            val tasks = TaskRepository(db); tasks.initialize()
            val adapter = RoomSyncAdapter(db, tasks)
            val sync = DeviceSyncCoordinator(gateway, adapter)
            assertTrue(sync.syncNow().success)
            assertTrue(sync.state.value.historyIncomplete)
            assertTrue(db.dao().cursors().single().historyIncomplete)
            assertEquals(0L, db.dao().cursors().single().contiguousEventSeq)
            assertEquals(2L, adapter.cursor(hello.identity))
            assertTrue(acknowledged.isEmpty())
            assertTrue(db.dao().events().isEmpty()); assertTrue(db.dao().sessions().isEmpty())
            assertEquals(120L, StudyPalProtocol.json.decodeFromString<WorldSnapshot>(db.dao().worlds().single().payload).totalEffectiveSeconds)
            simulator.start(60, LockMode.UNLOCKED); clock.advanceMillis(60_000); simulator.poll()
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_event BEFORE INSERT ON device_events BEGIN SELECT RAISE(ABORT, 'injected persistence failure'); END")
            assertFalse(sync.syncNow().success)
            assertEquals(2L, adapter.cursor(hello.identity)); assertTrue(acknowledged.isEmpty())
            assertTrue(db.dao().events().isEmpty())
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_event")
            assertTrue(sync.syncNow().success)
            assertEquals(listOf(3L, 3L), acknowledged)
            assertEquals(listOf(3L), db.dao().events().map { it.eventSeq })
            assertEquals(1, db.dao().sessions().size)
            assertEquals(0L, db.dao().cursors().single().contiguousEventSeq)
            assertEquals(3L, adapter.cursor(hello.identity)); assertEquals(3L, simulator.acknowledgedEventSeq)
            assertTrue(db.dao().cursors().single().historyIncomplete)
            assertTrue(sync.syncNow().success)
            assertEquals(1, db.dao().sessions().size)
        } finally { db.close() }
    }

    @Test fun taskSessionRewardAndLostPurchaseUseOneDurableLedger() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudyDatabase::class.java).build()
        try {
            val content = GameContent.parse(context.assets.open("game_rules.v1.json").bufferedReader().use { it.readText() }, context.assets.open("game_catalog.v1.json").bufferedReader().use { it.readText() })
            val clock = ManualSimulatorClock()
            val store = SyncStore(db); val controller = store.initialize()
            val tasks = TaskRepository(db) { clock.utcMillis() }
            tasks.initialize(LocalDate.of(2026, 9, 12))
            val node = tasks.saveTask(TaskEdit(listId = db.dao().lists().single().id, title = "高数第二章练习"))
            val occurrence = db.dao().occurrences().single { it.nodeId == node }
            val simulator = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = controller)
            val gateway = SimulatorGateway(simulator)
            gateway.connect(simulator.world.deviceId)
            val hello = gateway.connection.value.hello!!
            store.bind(DeviceBindingEntity(hello.deviceId, hello.worldId, hello.worldEpoch, controller))
            gateway.confirmIdentity(hello.identity)
            val sync = DeviceSyncCoordinator(gateway, RoomSyncAdapter(db, tasks))
            assertTrue(sync.syncNow().success)
            simulator.start(600, LockMode.UNLOCKED, occurrence.id, node, occurrence.titleSnapshot)
            clock.advanceMillis(600_000); simulator.poll()
            assertTrue(sync.syncNow().success)
            assertEquals(600L, db.dao().sessions().single().effectiveSeconds)
            assertEquals(simulator.world.lastEventSeq, db.dao().cursors().single().contiguousEventSeq)
            assertEquals(simulator.world.lastEventSeq, simulator.acknowledgedEventSeq)
            tasks.completeOccurrence(occurrence.id, true, occurrence.completionVersion)
            assertTrue(sync.syncNow().success)
            assertEquals(1, db.dao().awards().size)
            assertEquals(11L, simulator.world.stardust)
            assertTrue(sync.syncNow().success)
            assertEquals(11L, simulator.world.stardust)
            val command = WorldCommand(UUID.randomUUID().toString(), 0, controller, hello.worldId,
                expectedRevision = simulator.world.revision, kind = WorldCommandKind.BUY_DECOR, targetId = "path_light")
            val queued = OutboxRepository(db).enqueueWorldCommand(command)
            simulator.injectFault(SimulatorFault.DROP_NEXT_RESPONSE)
            assertFalse(sync.syncNow().success)
            assertEquals("RECONCILE", db.dao().command(queued.commandId)!!.state)
            assertEquals(6L, simulator.world.stardust)
            try { store.unbind(hello.deviceId); fail("Pending purchase must block unbinding") }
            catch (_: IllegalArgumentException) { assertEquals(1, db.dao().bindings().size) }
            // Models a fresh app coordinator after process death, using the same durable DB.
            store.initialize()
            val restarted = DeviceSyncCoordinator(gateway, RoomSyncAdapter(db, tasks))
            assertTrue(restarted.syncNow().success)
            assertEquals("CONFIRMED", db.dao().command(queued.commandId)!!.state)
            val mirror = StudyPalProtocol.json.decodeFromString<WorldSnapshot>(db.dao().world(hello.worldId, hello.worldEpoch)!!.payload)
            assertEquals(6L, mirror.stardust)
            assertEquals(1, mirror.inventory.count { it.itemId == "path_light" })
            assertEquals(simulator.world.lastEventSeq, db.dao().cursors().single().contiguousEventSeq)
            val rejected = OutboxRepository(db).enqueueWorldCommand(command.copy(commandId = UUID.randomUUID().toString(),
                expectedRevision = mirror.revision, targetId = "bench"))
            assertTrue(restarted.syncNow().success)
            assertEquals("REJECTED", db.dao().command(rejected.commandId)!!.state)
            val draft = db.dao().previews().single { it.id == rejected.commandId }
            assertEquals("bench", StudyPalProtocol.json.decodeFromString<WorldCommand>(draft.payload).targetId)
            assertEquals(6L, simulator.world.stardust)
            val beforeUnbind = simulator.world
            store.unbind(hello.deviceId)
            gateway.disconnect(); gateway.clearIdentityConfirmation()
            assertTrue(db.dao().bindings().isEmpty())
            assertEquals(1, db.dao().nodes().size); assertEquals(1, db.dao().sessions().size)
            assertEquals(1, db.dao().awards().size); assertEquals(1, db.dao().worlds().size)
            assertEquals(beforeUnbind, simulator.world)
            gateway.connect(hello.deviceId)
            assertEquals(ConnectionPhase.AWAITING_CONFIRMATION, gateway.connection.value.phase)
            assertFalse(gateway.connection.value.identityConfirmed)
        } finally { db.close() }
    }
}
