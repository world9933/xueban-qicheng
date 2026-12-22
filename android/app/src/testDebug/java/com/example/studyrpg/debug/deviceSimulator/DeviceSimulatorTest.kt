package com.example.studyrpg.debug.deviceSimulator

import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class DeviceSimulatorTest {
    private val content = GameContent.parse(javaClass.classLoader!!.getResource("game_rules.v1.json")!!.readText(), javaClass.classLoader!!.getResource("game_catalog.v1.json")!!.readText())
    @Test fun monotonicClockIgnoresUtcJumpAndPauseAccruesNoProgress() {
        val clock = ManualSimulatorClock()
        val device = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        device.start(1500, LockMode.UNLOCKED)
        clock.advanceMillis(60_000); clock.utc += 3_600_000; device.poll()
        assertEquals(60, device.world.totalEffectiveSeconds)
        device.pause(); clock.advanceMillis(120_000); device.poll(); assertEquals(60, device.world.totalEffectiveSeconds)
        device.resume(); clock.advanceMillis(30_000); device.end(); assertEquals(90, device.world.totalEffectiveSeconds)
    }
    @Test fun rebootRetainsOnlyLastCommittedCheckpointAndNoLockBonus() {
        val clock = ManualSimulatorClock(); val store = MemoryDeviceStateStore()
        val device = DeviceSimulator(content, store, clock, controllerId = "controller")
        device.start(1500); clock.advanceMillis(60_000); device.poll()
        clock.advanceMillis(29_000); device.poll(); clock.advanceMillis(8 * 3_600_000)
        val rebooted = DeviceSimulator(content, store, clock, controllerId = "controller")
        assertEquals(60, rebooted.world.totalEffectiveSeconds); assertEquals(1, rebooted.world.stardust)
        assertEquals(SessionEndReason.POWER_LOSS, rebooted.world.sessions.single().endReason)
        assertEquals(0, rebooted.world.sessions.single().lockBonusStardust)
    }
    @Test fun accumulatedPauseLimitEndsWithoutGrowthOrBonus() {
        val clock = ManualSimulatorClock(); val device = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        device.start(1500); clock.advanceMillis(60_000); device.pause(); clock.advanceMillis(200_000); device.resume()
        clock.advanceMillis(60_000); device.pause(); clock.advanceMillis(100_000); device.poll()
        assertEquals(DeviceSessionPhase.RESULT, device.phase); assertEquals(120, device.world.totalEffectiveSeconds)
        assertEquals(SessionEndReason.PAUSE_LIMIT, device.world.sessions.single().endReason)
    }
    @Test fun droppedResponseRetriesSameCommandWithoutSecondPurchase() {
        val clock = ManualSimulatorClock(); val device = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        device.start(600, LockMode.UNLOCKED); clock.advanceMillis(600_000); device.poll()
        val command = WorldCommand("buy", 1, "controller", device.world.worldId, expectedRevision = device.world.revision, kind = WorldCommandKind.BUY_DECOR, targetId = "path_light")
        device.injectFault(SimulatorFault.DROP_NEXT_RESPONSE)
        assertTrue(runCatching { device.command(command) }.isFailure)
        assertEquals(CommandStatus.DUPLICATE, device.command(command).status)
        assertEquals(5, device.world.stardust); assertEquals(1, device.world.inventory.count { it.itemId == "path_light" })
    }
    @Test fun failedCommitDoesNotPartiallySpendAndCanRecoverOriginalIntent() {
        val clock = ManualSimulatorClock(); val device = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        device.start(600, LockMode.UNLOCKED); clock.advanceMillis(600_000); device.poll()
        val before = device.world
        val command = WorldCommand("buy", 1, "controller", before.worldId, expectedRevision = before.revision, kind = WorldCommandKind.BUY_DECOR, targetId = "path_light")
        device.injectFault(SimulatorFault.FAIL_BEFORE_COMMIT)
        assertTrue(runCatching { device.command(command) }.isFailure); assertEquals(before, device.world)
        assertEquals(CommandStatus.APPLIED, device.command(command).status)
    }
    @Test fun simulationCannotSkipTimeButDemoCanAndStoresRemainSeparate() {
        val clock = ManualSimulatorClock()
        val simulation = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        simulation.start(600)
        assertTrue(runCatching { simulation.advanceDemo(600) }.isFailure)
        val demo = DeviceSimulator(content, MemoryDeviceStateStore(), clock, WorldEnvironment.DEMO, "controller")
        demo.start(600); demo.advanceDemo(600)
        assertEquals(600, demo.world.totalEffectiveSeconds); assertEquals(0, simulation.world.totalEffectiveSeconds)
    }
    @Test fun alternatingStoreRecoversPreviousGenerationAfterCorruptNewest() {
        val directory = Files.createTempDirectory("studypal-simulator-test").toFile()
        try {
            val store = AtomicJsonDeviceStore(directory)
            val device = DeviceSimulator(content, store, ManualSimulatorClock(), controllerId = "controller")
            device.start(600, drawerClosed = false)
            val files = directory.listFiles()!!.filter { it.name.endsWith(".json") }
            val latest = files.maxBy { file -> Regex("\"generation\":(\\d+)").find(file.readText())!!.groupValues[1].toLong() }
            latest.writeText("interrupted write")
            val recovered = store.read()!!
            assertEquals(device.world.worldId, recovered.world.worldId)
            assertTrue(recovered.phase == DeviceSessionPhase.PREPARING || recovered.phase == DeviceSessionPhase.IDLE)
        } finally { directory.deleteRecursively() }
    }
    @Test fun repeatedHundredSessionsKeepExactLedger() {
        val clock = ManualSimulatorClock(); val device = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        repeat(100) { index ->
            device.start(60, LockMode.LOCKBOX); clock.advanceMillis(if (index % 2 == 0) 60_000 else 30_000)
            if (index % 2 == 0) device.poll() else device.end()
        }
        assertEquals(4500, device.world.totalEffectiveSeconds); assertEquals(85, device.world.stardust)
        assertEquals(100, device.world.sessions.size)
    }
    @Test fun resetDemoCreatesNewWorldAtomicallyWithoutTouchingSimulation() {
        val clock = ManualSimulatorClock(); val demoStore = MemoryDeviceStateStore()
        val demo = DeviceSimulator(content, demoStore, clock, WorldEnvironment.DEMO, "controller")
        demo.start(600); demo.advanceDemo(600)
        val old = demo.world
        demo.resetDemo()
        assertNotEquals(old.worldId, demo.world.worldId)
        assertEquals(old.deviceId, demo.world.deviceId); assertEquals(old.controllerId, demo.world.controllerId)
        assertEquals(0, demo.world.totalEffectiveSeconds); assertEquals(0, demo.world.stardust)
        assertTrue(demo.events.isEmpty()); assertNull(demo.currentSession); assertEquals(DeviceSessionPhase.IDLE, demo.phase)
        assertEquals(demo.world, demoStore.read()!!.world)
        val simulation = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        assertTrue(runCatching { simulation.resetDemo() }.isFailure)
    }
    @Test fun failedDemoResetPreservesOldWorldAndHistory() {
        val clock = ManualSimulatorClock(); val demo = DeviceSimulator(content, MemoryDeviceStateStore(), clock, WorldEnvironment.DEMO, "controller")
        demo.start(600); demo.advanceDemo(600)
        val before = demo.snapshot()
        demo.injectFault(SimulatorFault.FAIL_BEFORE_COMMIT)
        assertTrue(runCatching { demo.resetDemo() }.isFailure)
        assertEquals(before, demo.snapshot())
    }
    @Test fun concurrentPollAndReadUseCoherentPublishedGenerations() {
        val clock = ManualSimulatorClock(); val device = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        device.start(600, LockMode.UNLOCKED)
        val failures = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val readers = List(3) { Thread { repeat(1000) { val state = device.snapshot(); if ((state.events.lastOrNull()?.eventSeq ?: 0) != state.world.lastEventSeq) failures.add("torn state") } } }
        readers.forEach { it.start() }
        repeat(10) { clock.advanceMillis(60_000); device.poll() }
        readers.forEach { it.join() }
        assertTrue(failures.toString(), failures.isEmpty()); assertEquals(600, device.world.totalEffectiveSeconds)
    }
    @Test fun restReturnsToIdleAfterFiveMinutesWithoutEconomicProgress() {
        val clock = ManualSimulatorClock(); val device = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        device.start(60); clock.advanceMillis(60_000); device.poll(); device.rest()
        val before = device.world
        clock.advanceMillis(180_000); device.poll()
        assertEquals(DeviceSessionPhase.REST, device.phase); assertEquals(120, device.restRemainingSeconds)
        assertEquals(before, device.world)
        clock.advanceMillis(120_000); device.poll()
        assertEquals(DeviceSessionPhase.IDLE, device.phase); assertEquals(before, device.world)
    }
    @Test fun checkpointWriteFailureStopsFurtherClockGrowthUntilRecovery() {
        val clock = ManualSimulatorClock(); val device = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        device.start(600); clock.advanceMillis(60_000); device.poll()
        val before = device.world
        device.injectFault(SimulatorFault.FAIL_BEFORE_COMMIT); clock.advanceMillis(60_000)
        assertTrue(runCatching { device.poll() }.isFailure)
        assertEquals(DeviceSessionPhase.RECOVERY, device.phase); assertNotNull(device.lastFailureMessage)
        clock.advanceMillis(300_000); device.poll(); assertEquals(before, device.world)
        device.reboot(); assertEquals(60, device.world.totalEffectiveSeconds)
        assertEquals(SessionEndReason.POWER_LOSS, device.world.sessions.single().endReason)
    }
    @Test fun simulatorMidnightCheckpointPublishesFrozenDayFragments() {
        val clock = ManualSimulatorClock(utc = java.time.Instant.parse("2026-09-12T15:59:30Z").toEpochMilli())
        val device = DeviceSimulator(content, MemoryDeviceStateStore(), clock, controllerId = "controller")
        device.start(120, LockMode.UNLOCKED)
        clock.advanceMillis(30_000); device.poll()
        assertEquals(30, device.world.totalEffectiveSeconds)
        clock.advanceMillis(30_000); device.poll(); device.pause()
        clock.advanceMillis(30_000); device.resume(); clock.advanceMillis(60_000); device.poll()
        assertEquals(listOf(30L, 30L, 60L), device.world.sessions.single().segments.map { it.effectiveSeconds })
        assertEquals(listOf("2026-09-12", "2026-09-13", "2026-09-13"), device.world.sessions.single().segments.map { it.localDate })
        assertEquals(120, device.world.totalEffectiveSeconds)
    }
    @Test fun brightnessPersistsAcrossRebootAndRejectsInvalidRangeWithoutWorldChange() {
        val clock = ManualSimulatorClock(); val store = MemoryDeviceStateStore()
        val device = DeviceSimulator(content, store, clock, controllerId = "controller")
        val world = device.world
        device.updateSettings(42)
        val rebooted = DeviceSimulator(content, store, clock, controllerId = "controller")
        assertEquals(42, rebooted.snapshot().brightness); assertEquals(world, rebooted.world)
        val before = rebooted.snapshot()
        listOf(0, 9, 101).forEach { value -> assertTrue(runCatching { rebooted.updateSettings(value) }.isFailure); assertEquals(before, rebooted.snapshot()) }
        rebooted.updateSettings(null); assertEquals(before, rebooted.snapshot())
        rebooted.start(600); rebooted.updateSettings(90)
        assertEquals(90, rebooted.snapshot().brightness); assertEquals(DeviceSessionPhase.FOCUSING, rebooted.phase)
    }
}
