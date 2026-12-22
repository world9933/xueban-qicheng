package com.example.studyrpg.v2

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.debug.deviceSimulator.*
import com.example.studyrpg.feature.device.*
import com.example.studyrpg.feature.tasks.TaskRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

/**
 * R25: a real on-disk Room database is closed/reopened and all phone-side coordination
 * objects are recreated. The independent simulated device remains alive across that boundary.
 * This does not am force-stop the instrumentation runner, and does not claim to test an actual
 * Android process kill at each instruction or physical BLE peripheral recovery.
 */
@RunWith(AndroidJUnit4::class)
class OutboxRecoveryTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val json = StudyPalProtocol.json
    private val content by lazy {
        GameContent.parse(context.assets.open("game_rules.v1.json").bufferedReader().use { it.readText() },
            context.assets.open("game_catalog.v1.json").bufferedReader().use { it.readText() })
    }

    @Test fun R25_pendingStatesRecoverOriginalSequenceAndLostResultsNeverSpendTwice() = runBlocking {
        val pending = listOf("QUEUED", "SENDING", "SENT", "AWAITING_RESULT", "RECONCILE")
        for (state in pending) {
            verifyPendingBoundary(state, deviceAlreadyAccepted = false)
            // QUEUED is durably unsent. The other states can straddle device acceptance.
            if (state != "QUEUED") verifyPendingBoundary(state, deviceAlreadyAccepted = true)
        }
    }

    @Test fun R25_terminalStatesStayTerminalAndNextAllocationUsesDeviceHighWater() = runBlocking {
        for (terminal in listOf("CONFIRMED", "REJECTED", "RESULT_EXPIRED", "BUSY_SESSION")) {
            withFixture("terminal-$terminal") { fixture ->
                val row = fixture.enqueue(if (terminal == "REJECTED") "solar_panel" else "path_light")
                if (terminal == "BUSY_SESSION") fixture.simulator.start(600, LockMode.UNLOCKED)
                var result = fixture.execute(row)
                if (terminal == "BUSY_SESSION") fixture.simulator.end()
                if (terminal == "RESULT_EXPIRED") {
                    // Exercise real device result retention: 128 later accepted commands evict
                    // seq 1 while the device's durable high-water remains monotonic.
                    repeat(content.rules.retainedCommandResults) { index ->
                        val world = fixture.simulator.world
                        val rename = WorldCommand(UUID.randomUUID().toString(), world.commandHighWater + 1,
                            world.controllerId, world.worldId, world.worldEpoch, world.revision,
                            kind = WorldCommandKind.RENAME_PARTNER, partnerName = "恢复检验$index")
                        assertEquals(CommandStatus.APPLIED, fixture.simulator.command(rename).status)
                    }
                    result = fixture.simulator.commandStatus(row.controllerId, row.commandSeq)
                    assertEquals("RESULT_EXPIRED", result.code)
                }
                if (terminal == "REJECTED") assertEquals("INSUFFICIENT_RESOURCE", result.code)
                if (terminal == "BUSY_SESSION") assertEquals("BUSY_SESSION", result.code)
                OutboxRepository(fixture.phone.db).updateState(row.commandId, terminal, json.encodeToString(result))
                val dust = fixture.simulator.world.stardust
                val count = fixture.simulator.world.inventory.count { it.itemId == "path_light" }
                val highWater = fixture.simulator.world.commandHighWater

                fixture.reopen()
                assertEquals(terminal, fixture.phone.db.dao().command(row.commandId)!!.state)
                fixture.syncSuccessfully()
                assertEquals(terminal, fixture.phone.db.dao().command(row.commandId)!!.state)
                assertTrue("$terminal must not resend", fixture.phone.gateway.sentCommands().isEmpty())
                assertTrue("$terminal must not re-query a terminal row", fixture.phone.gateway.requests.none { it.type == "GET_COMMAND_STATUS" })
                assertEquals(dust, fixture.simulator.world.stardust)
                assertEquals(highWater, fixture.simulator.world.commandHighWater)

                val next = fixture.enqueue()
                assertEquals("$terminal next sequence", highWater + 1, next.commandSeq)
                fixture.syncSuccessfully()
                assertEquals(highWater + 1, fixture.simulator.world.commandHighWater)
                assertEquals(dust - 5, fixture.simulator.world.stardust)
                assertEquals(count + 1, fixture.simulator.world.inventory.count { it.itemId == "path_light" })
                assertEquals(listOf(next.commandSeq), fixture.phone.gateway.sentCommands().map { it.payload.getValue("commandSeq").jsonPrimitive.long })
                fixture.assertMirrorAndCursor()
            }
        }
    }

    @Test fun R25_reconfirmOnlyQueriesUnknownIntentAndCanReconcileAlreadyExecutedIntent() = runBlocking {
        withFixture("reconfirm-unaccepted") { fixture ->
            val row = fixture.enqueue()
            OutboxRepository(fixture.phone.db).updateState(row.commandId, "RECONFIRM")
            val before = fixture.simulator.world
            fixture.reopen()
            repeat(2) {
                val result = fixture.phone.coordinator.syncNow()
                assertFalse(result.success)
                assertEquals("COMMAND_REVIEW_REQUIRED", result.errorCode)
                assertEquals("RECONFIRM", fixture.phone.db.dao().command(row.commandId)!!.state)
                assertEquals(before, fixture.simulator.world)
            }
            assertTrue(fixture.phone.gateway.sentCommands().isEmpty())
            assertEquals(2, fixture.phone.gateway.requests.count { it.type == "GET_COMMAND_STATUS" })
            assertEquals(0L, fixture.simulator.world.commandHighWater)
            assertEquals(row.payload, fixture.phone.db.dao().command(row.commandId)!!.payload)
        }
        // A restored command already committed on the device may be acknowledged safely;
        // the phone still sends no replacement purchase or new sequence for that intent.
        verifyPendingBoundary("RECONFIRM", deviceAlreadyAccepted = true)
    }

    private suspend fun verifyPendingBoundary(state: String, deviceAlreadyAccepted: Boolean) {
        val label = "$state-accepted=$deviceAlreadyAccepted"
        withFixture(label) { fixture ->
            val row = fixture.enqueue()
            assertEquals(1L, row.commandSeq)
            OutboxRepository(fixture.phone.db).updateState(row.commandId, state)
            if (deviceAlreadyAccepted) {
                fixture.simulator.injectFault(SimulatorFault.DROP_NEXT_RESPONSE)
                val failure = runCatching { fixture.execute(row) }.exceptionOrNull()
                assertTrue("$label result must be lost after device commit", failure is ProtocolException && failure.code == "RESULT_UNKNOWN")
                assertEquals(15L, fixture.simulator.world.stardust)
                assertEquals(1L, fixture.simulator.world.commandHighWater)
            }
            fixture.reopen()
            val recovered = fixture.phone.db.dao().command(row.commandId)!!
            val expectedState = if (state in setOf("SENDING", "SENT", "AWAITING_RESULT")) "RECONCILE" else state
            assertEquals(label, expectedState, recovered.state)
            assertEquals(label, row.payload, recovered.payload)
            assertEquals(label, row.commandId, recovered.commandId)
            assertEquals(label, row.commandSeq, recovered.commandSeq)
            fixture.syncSuccessfully()
            assertEquals(label, "CONFIRMED", fixture.phone.db.dao().command(row.commandId)!!.state)
            assertEquals(label, 15L, fixture.simulator.world.stardust)
            assertEquals(label, 1, fixture.simulator.world.inventory.count { it.itemId == "path_light" })
            assertEquals(label, 1L, fixture.simulator.world.commandHighWater)
            val commands = fixture.phone.gateway.sentCommands()
            assertEquals(label, if (deviceAlreadyAccepted) 0 else 1, commands.size)
            if (commands.isNotEmpty()) assertEquals(row.commandId, commands.single().messageId)
            if (state != "QUEUED") {
                val queryIndex = fixture.phone.gateway.requests.indexOfFirst { it.type == "GET_COMMAND_STATUS" }
                val commandIndex = fixture.phone.gateway.requests.indexOfFirst { it.type == "WORLD_COMMAND" }
                assertTrue("$label must query durable device status first", queryIndex >= 0 && (commandIndex < 0 || queryIndex < commandIndex))
            }
            fixture.assertMirrorAndCursor()
            val next = fixture.enqueue()
            assertEquals(label, 2L, next.commandSeq)
            fixture.syncSuccessfully()
            assertEquals(label, 2L, fixture.simulator.world.commandHighWater)
            assertEquals(label, 10L, fixture.simulator.world.stardust)
            assertEquals(label, 2, fixture.simulator.world.inventory.count { it.itemId == "path_light" })
            val sentBeforeIdleSync = fixture.phone.gateway.sentCommands().size
            fixture.syncSuccessfully()
            assertEquals(label, sentBeforeIdleSync, fixture.phone.gateway.sentCommands().size)
            assertEquals(label, 10L, fixture.simulator.world.stardust)
            fixture.assertMirrorAndCursor()
        }
    }

    private suspend fun withFixture(label: String, block: suspend (Fixture) -> Unit) {
        val name = "outbox-r25-${UUID.randomUUID()}.db"
        val firstDb = Room.databaseBuilder(context, StudyDatabase::class.java, name).build()
        var fixture: Fixture? = null
        try {
            val controller = SyncStore(firstDb).initialize()
            val clock = ManualSimulatorClock()
            val simulator = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = controller)
            simulator.start(1200, LockMode.UNLOCKED)
            clock.advanceMillis(1_200_000); simulator.poll()
            assertEquals(20L, simulator.world.stardust)
            fixture = Fixture(label, name, simulator)
            fixture.attach(firstDb)
            fixture.syncSuccessfully()
            assertTrue("R25 must use a disk-backed database", context.getDatabasePath(name).isFile)
            block(fixture)
        } finally {
            if (fixture != null) fixture.close() else firstDb.close()
            if (firstDb.isOpen) firstDb.close()
            // This name is generated solely for this test; no real/simulator/demo app DB is used.
            context.deleteDatabase(name)
        }
    }

    private data class Phone(val db: StudyDatabase, val gateway: RecordingGateway, val coordinator: DeviceSyncCoordinator)
    private class RecordingGateway(private val delegate: SimulatorGateway) : DeviceGateway by delegate {
        val requests = mutableListOf<ProtocolEnvelope>()
        override suspend fun exchange(request: ProtocolEnvelope): ProtocolEnvelope {
            requests += request
            return delegate.exchange(request)
        }
        fun sentCommands() = requests.filter { it.type == "WORLD_COMMAND" }
    }

    private inner class Fixture(val label: String, val databaseName: String, val simulator: DeviceSimulator) {
        lateinit var phone: Phone
        suspend fun attach(db: StudyDatabase) {
            val store = SyncStore(db)
            val controller = store.initialize()
            assertEquals(label, simulator.world.controllerId, controller)
            val tasks = TaskRepository(db)
            tasks.initialize(LocalDate.of(2026, 9, 12))
            val gateway = RecordingGateway(SimulatorGateway(simulator))
            gateway.connect(simulator.world.deviceId)
            val hello = gateway.connection.value.hello!!
            val binding = store.binding()
            if (binding == null) store.bind(DeviceBindingEntity(hello.deviceId, hello.worldId, hello.worldEpoch, controller))
            else {
                assertEquals(hello.worldId, binding.worldId)
                assertEquals(hello.worldEpoch, binding.worldEpoch)
                assertEquals(controller, binding.controllerId)
            }
            gateway.confirmIdentity(hello.identity)
            phone = Phone(db, gateway, DeviceSyncCoordinator(gateway, RoomSyncAdapter(db, tasks)))
        }
        suspend fun reopen() {
            val closed = phone.db
            phone.gateway.disconnect()
            closed.close()
            assertFalse("$label old Room instance must be closed", closed.isOpen)
            val reopened = Room.databaseBuilder(context, StudyDatabase::class.java, databaseName).build()
            try { attach(reopened) } catch (failure: Throwable) { reopened.close(); throw failure }
            assertNotSame(closed, phone.db)
        }
        suspend fun close() {
            if (this::phone.isInitialized) { phone.gateway.disconnect(); phone.db.close() }
        }
        suspend fun enqueue(targetId: String = "path_light"): OutboxCommandEntity {
            val world = simulator.world
            return OutboxRepository(phone.db).enqueueWorldCommand(WorldCommand(UUID.randomUUID().toString(), 0,
                world.controllerId, world.worldId, world.worldEpoch, world.revision,
                kind = WorldCommandKind.BUY_DECOR, targetId = targetId))
        }
        suspend fun execute(row: OutboxCommandEntity): CommandResult {
            val identity = phone.gateway.connection.value.hello!!.identity
            val reply = phone.gateway.exchange(ProtocolEnvelope(messageId = row.commandId, type = "WORLD_COMMAND",
                payload = json.parseToJsonElement(row.payload).jsonObject).addressedTo(identity))
            assertEquals("COMMAND_RESULT", reply.type)
            return json.decodeFromJsonElement(reply.payload)
        }
        suspend fun syncSuccessfully() {
            val result = phone.coordinator.syncNow()
            assertTrue("$label: ${result.errorCode}; ${phone.coordinator.state.value.detail}", result.success)
        }
        suspend fun assertMirrorAndCursor() {
            val world = simulator.world
            val mirror = json.decodeFromString<WorldSnapshot>(phone.db.dao().world(world.worldId, world.worldEpoch)!!.payload)
            assertEquals(label, world.stardust, mirror.stardust)
            assertEquals(label, world.inventory, mirror.inventory)
            assertEquals(label, world.revision, mirror.revision)
            assertEquals(label, world.lastEventSeq, phone.db.dao().cursors().single().contiguousEventSeq)
            assertEquals(label, world.lastEventSeq, simulator.acknowledgedEventSeq)
        }
    }
}
