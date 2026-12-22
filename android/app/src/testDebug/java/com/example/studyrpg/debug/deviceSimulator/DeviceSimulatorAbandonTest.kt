package com.example.studyrpg.debug.deviceSimulator

import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.game.GameEngine
import com.example.studyrpg.core.model.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class DeviceSimulatorAbandonTest {
    private val content = GameContent.parse(javaClass.classLoader!!.getResource("game_rules.v1.json")!!.readText(), javaClass.classLoader!!.getResource("game_catalog.v1.json")!!.readText())
    private fun purchase(world: WorldSnapshot) = WorldCommand("purchase-${world.commandHighWater + 1}", world.commandHighWater + 1,
        world.controllerId, world.worldId, world.worldEpoch, world.revision, kind = WorldCommandKind.BUY_DECOR, targetId = "path_light")
    private fun device(store: DeviceStateStore, clock: ManualSimulatorClock = ManualSimulatorClock()) =
        DeviceSimulator(content, store, clock, controllerId = "controller")
    private fun withDiskStore(test: (AtomicJsonDeviceStore) -> Unit) {
        val directory = Files.createTempDirectory("studypal-abandon-test").toFile()
        try {
            val store = AtomicJsonDeviceStore(directory)
            store.write(SimulatorPersistentState(GameEngine(content.rules, content.catalog)
                .newWorld("world", "device", "controller", WorldEnvironment.SIMULATION).copy(stardust = 10)))
            test(store)
        } finally { directory.deleteRecursively() }
    }

    @Test fun cancellationWhileFocusingDoesNotAdvanceTimeOrRejectBusySession() {
        val clock = ManualSimulatorClock()
        val simulator = device(MemoryDeviceStateStore(), clock)
        simulator.start(600, LockMode.UNLOCKED)
        val before = simulator.snapshot()
        val command = purchase(before.world).copy(expectedRevision = -1)
        clock.advanceMillis(60_000)
        val result = simulator.abandonCommand(command)
        assertEquals("USER_CANCELLED", result.code)
        assertEquals(before, simulator.snapshot().copy(world = before.world))
        assertEquals(before.world, simulator.world.copy(commandHighWater = before.world.commandHighWater, commandReceipts = before.world.commandReceipts))
        assertEquals(DeviceSessionPhase.FOCUSING, simulator.phase)
        simulator.poll()
        assertEquals(60L, simulator.world.totalEffectiveSeconds)
        assertEquals(result, simulator.commandStatus("controller", command.commandSeq))
    }

    @Test fun droppedCancellationResponseAndDiskRecreationCannotResurrectPurchase(): Unit = withDiskStore { store ->
        val simulator = device(store)
        val original = simulator.world
        val command = purchase(original)
        simulator.injectFault(SimulatorFault.DROP_NEXT_RESPONSE)
        assertTrue(runCatching { simulator.abandonCommand(command) }.isFailure)
        assertEquals("USER_CANCELLED", simulator.commandStatus("controller", 1).code)
        assertEquals(simulator.snapshot(), store.read())
        val rebooted = device(store)
        assertEquals(1L, rebooted.world.commandHighWater)
        assertEquals(10L, rebooted.world.stardust)
        assertEquals("USER_CANCELLED", rebooted.abandonCommand(command).code)
        assertEquals("USER_CANCELLED", rebooted.command(command).code)
        assertEquals(original.revision, rebooted.world.revision)
        assertEquals(original.lastEventSeq, rebooted.world.lastEventSeq)
        assertEquals(CommandStatus.APPLIED, rebooted.command(purchase(rebooted.world)).status)
        assertEquals(2L, rebooted.world.commandHighWater)
        assertEquals(5L, rebooted.world.stardust)
        assertEquals(1, rebooted.world.inventory.count { it.itemId == "path_light" })
    }

    @Test fun failedCancellationCommitRecoversPreviousGenerationAndRetriesOriginalSequence(): Unit = withDiskStore { store ->
        val simulator = device(store)
        val before = simulator.snapshot()
        val command = purchase(simulator.world)
        simulator.injectFault(SimulatorFault.FAIL_BEFORE_COMMIT)
        assertTrue(runCatching { simulator.abandonCommand(command) }.isFailure)
        assertEquals(before, simulator.snapshot())
        assertEquals(before, store.read())
        val rebooted = device(store)
        assertEquals("COMMAND_NOT_FOUND", rebooted.commandStatus("controller", 1).code)
        assertEquals("USER_CANCELLED", rebooted.abandonCommand(command).code)
        assertEquals(1L, rebooted.world.commandHighWater)
        assertEquals(10L, rebooted.world.stardust)
        assertEquals(rebooted.snapshot(), store.read())
    }

    @Test fun cancellationAfterLostSuccessAndRebootReturnsOriginalAppliedResult(): Unit = withDiskStore { store ->
        val simulator = device(store)
        val command = purchase(simulator.world)
        simulator.injectFault(SimulatorFault.DROP_NEXT_RESPONSE)
        assertTrue(runCatching { simulator.command(command) }.isFailure)
        val committed = simulator.snapshot()
        val expected = simulator.commandStatus("controller", 1)
        val rebooted = device(store)
        assertEquals(expected, rebooted.abandonCommand(command))
        assertEquals(CommandStatus.APPLIED, expected.status)
        assertEquals(committed, rebooted.snapshot())
        assertEquals(5L, rebooted.world.stardust)
        assertEquals(1, rebooted.world.inventory.count { it.itemId == "path_light" })
    }
}
