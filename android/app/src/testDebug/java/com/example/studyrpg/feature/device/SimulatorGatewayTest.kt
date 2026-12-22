package com.example.studyrpg.feature.device

import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.debug.deviceSimulator.*
import com.example.studyrpg.feature.tasks.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SimulatorGatewayTest {
    private val content = GameContent.parse(javaClass.classLoader!!.getResource("game_rules.v1.json")!!.readText(), javaClass.classLoader!!.getResource("game_catalog.v1.json")!!.readText())
    private fun simulator(clock: ManualSimulatorClock = ManualSimulatorClock()) = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")

    @Test fun R23_databaseFailureDoesNotAckAndReconnectionRecovers() = runBlocking {
        val clock = ManualSimulatorClock(); val device = simulator(clock)
        device.start(plannedSeconds = 60, lockMode = LockMode.UNLOCKED)
        clock.advanceMillis(60_000); device.poll()
        val gateway = SimulatorGateway(device)
        gateway.connect(device.world.deviceId); gateway.confirmIdentity(gateway.connection.value.hello!!.identity)
        val store = MemorySyncStore().apply { failCommit = true }
        val sync = DeviceSyncCoordinator(gateway, store)
        assertFalse(sync.syncNow().success)
        assertEquals(0L, device.acknowledgedEventSeq); assertEquals(0L, store.sequence)
        store.failCommit = false
        assertTrue(sync.syncNow().success)
        assertEquals(device.world.lastEventSeq, device.acknowledgedEventSeq)
        assertEquals(1L, store.snapshot!!.stardust)
    }

    @Test fun fiftyChineseSummariesStageAtomicallyAtMtu23() = runBlocking {
        val device = simulator(); val gateway = SimulatorGateway(device)
        gateway.connect(device.world.deviceId); gateway.confirmIdentity(gateway.connection.value.hello!!.identity)
        val summaries = List(50) { index -> DeviceTaskSummary("occ-$index", "node-$index", "高数学习🌱".repeat(6), "学习清单", "本科 / 高数 / 第二章", 0, false, 1, 0) }
        val store = MemorySyncStore().apply { queue = TaskQueueSnapshot(1, summaries, 50, 50) }
        assertTrue(DeviceSyncCoordinator(gateway, store).syncNow().success)
        assertEquals(50, device.taskQueue.size); assertEquals(1L, device.taskRevision)
        val partial = ProtocolEnvelope(type = "TASK_QUEUE_STAGE", payload = buildJsonObject { put("taskRevision", 2); put("partIndex", 0); put("partCount", 2); put("items", JsonArray(emptyList())) }).addressedTo(gateway.connection.value.hello!!.identity)
        gateway.exchange(partial)
        assertEquals(50, device.taskQueue.size); assertEquals(1L, device.taskRevision)
    }

    @Test fun manyPauseSegmentsUseChunkedEventPagesWithoutLosingHistory() = runBlocking {
        val clock = ManualSimulatorClock(); val device = simulator(clock)
        device.start(plannedSeconds = 120, lockMode = LockMode.UNLOCKED)
        repeat(60) {
            clock.advanceMillis(1_000); device.pause()
            clock.advanceMillis(10); device.resume()
        }
        clock.advanceMillis(60_000); device.poll()
        assertTrue(StudyPalProtocol.json.encodeToJsonElement(device.events.last()).toString().toByteArray().size > 8192)
        val gateway = SimulatorGateway(device)
        gateway.connect(device.world.deviceId); gateway.confirmIdentity(gateway.connection.value.hello!!.identity)
        val store = MemorySyncStore()
        assertTrue(DeviceSyncCoordinator(gateway, store).syncNow().success)
        assertEquals(120L, store.snapshot!!.totalEffectiveSeconds)
        assertEquals(device.world.lastEventSeq, device.acknowledgedEventSeq)
    }

    @Test fun R25_lostResponseQueriesOriginalSequenceWithoutDoubleCommand() = runBlocking {
        val device = simulator(); val gateway = SimulatorGateway(device)
        gateway.connect(device.world.deviceId); val identity = gateway.connection.value.hello!!.identity; gateway.confirmIdentity(identity)
        val command = WorldCommand("same-id", 1, "controller", identity.worldId, expectedRevision = 0, kind = WorldCommandKind.RENAME_PARTNER, partnerName = "启启")
        val store = MemorySyncStore().apply { outbox += SyncOutboxCommand(command.commandId, 1, "controller", StudyPalProtocol.json.encodeToJsonElement(command).jsonObject, "QUEUED") }
        device.injectFault(SimulatorFault.DROP_NEXT_RESPONSE)
        val sync = DeviceSyncCoordinator(gateway, store)
        assertFalse(sync.syncNow().success); assertEquals(1L, device.world.commandHighWater)
        assertEquals("RECONCILE", store.outbox.single().state)
        assertTrue(sync.syncNow().success)
        assertTrue(store.outbox.isEmpty()); assertEquals(1L, device.world.commandHighWater); assertEquals("启启", store.snapshot!!.partnerName)
    }

    @Test fun restoredUnexecutedCommandRequiresReviewAndNeverReplays() = runBlocking {
        val device = simulator(); val gateway = SimulatorGateway(device)
        gateway.connect(device.world.deviceId); val identity = gateway.connection.value.hello!!.identity; gateway.confirmIdentity(identity)
        val command = WorldCommand("restored-id", 1, "controller", identity.worldId, expectedRevision = 0,
            kind = WorldCommandKind.RENAME_PARTNER, partnerName = "旧备份的名字")
        val store = MemorySyncStore().apply { outbox += SyncOutboxCommand(command.commandId, 1, "controller",
            StudyPalProtocol.json.encodeToJsonElement(command).jsonObject, "RECONFIRM") }
        val result = DeviceSyncCoordinator(gateway, store).syncNow()
        assertFalse(result.success); assertEquals("COMMAND_REVIEW_REQUIRED", result.errorCode)
        assertEquals(0L, device.world.commandHighWater); assertEquals("芽芽", device.world.partnerName)
        assertEquals("RECONFIRM", store.outbox.single().state)
    }

    @Test fun brightnessSettingValidatesCapabilityAndPersistsWithoutEconomicRevision() = runBlocking {
        val persisted = MemoryDeviceStateStore(); val clock = ManualSimulatorClock()
        val device = DeviceSimulator(content, persisted, clock, controllerId = "controller")
        val gateway = SimulatorGateway(device)
        gateway.connect(device.world.deviceId); val identity = gateway.connection.value.hello!!.identity; gateway.confirmIdentity(identity)
        suspend fun setting(value: Int) = gateway.exchange(ProtocolEnvelope(type = "SETTINGS_UPDATE",
            payload = buildJsonObject { put("brightness", value) }).addressedTo(identity))
        assertEquals("SETTINGS_RESULT", setting(65).type)
        assertEquals("ERROR", setting(9).type)
        assertEquals(65, device.snapshot().brightness)
        assertEquals(0L, device.world.revision); assertEquals(0L, device.world.lastEventSeq)
        assertEquals(65, DeviceSimulator(content, persisted, clock, controllerId = "controller").snapshot().brightness)
    }

    private class MemorySyncStore : TransactionalSyncStore {
        var failCommit = false; var sequence = 0L; var snapshot: WorldSnapshot? = null
        var queue = TaskQueueSnapshot(1, emptyList(), 0, 50)
        val outbox = mutableListOf<SyncOutboxCommand>()
        override suspend fun cursor(identity: DeviceIdentity) = sequence
        override suspend fun applyEventPage(identity: DeviceIdentity, page: DeviceEventPage, snapshot: WorldSnapshot?): Long {
            if (failCommit) error("injected database failure")
            check(snapshot != null)
            this.snapshot = snapshot; sequence = page.toSeq
            return sequence
        }
        override suspend fun saveSnapshot(identity: DeviceIdentity, snapshot: WorldSnapshot) { if (failCommit) error("injected database failure"); if (this.snapshot == null || snapshot.revision >= this.snapshot!!.revision) this.snapshot = snapshot }
        override suspend fun recordHistoryGap(identity: DeviceIdentity, firstAvailableSeq: Long) = Unit
        override suspend fun pendingCommands(identity: DeviceIdentity) = outbox.toList()
        override suspend fun markCommandSending(command: SyncOutboxCommand) { val i = outbox.indexOfFirst { it.commandId == command.commandId }; outbox[i] = command.copy(state = "SENDING") }
        override suspend fun markCommandUnknown(command: SyncOutboxCommand) { val i = outbox.indexOfFirst { it.commandId == command.commandId }; outbox[i] = command.copy(state = "RECONCILE") }
        override suspend fun saveCommandResult(command: SyncOutboxCommand, result: CommandResult) { outbox.removeAll { it.commandId == command.commandId } }
        override suspend fun alignControllerHighWater(identity: DeviceIdentity, highWater: Long) = Unit
        override suspend fun taskQueue(capacity: Int) = queue
        override suspend fun markTaskQueueSynced(queue: TaskQueueSnapshot) = Unit
        override suspend fun handleTaskCompletionRequest(payload: JsonObject) = false
        override suspend fun syncCompleted(identity: DeviceIdentity, timestamp: Long) = Unit
    }
}
