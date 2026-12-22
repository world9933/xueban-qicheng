package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.expedition.core.*
import org.junit.Assert.*
import org.junit.Test

class ExpeditionChartConfigurationBootTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private class ObservedStore(var value: ExpeditionDeviceState) : ExpeditionStateStore {
        var writes = 0
        val archives = mutableListOf<ExpeditionDeviceState>()
        var failWrite = false
        override fun read() = value
        override fun write(state: ExpeditionDeviceState) {
            if (failWrite) error("configuration write failed")
            value = state; writes++
        }
        override fun archiveBeforeMigration(state: ExpeditionDeviceState) { archives += state }
    }
    private fun learnedState(): ExpeditionDeviceState {
        val clock = ManualExpeditionClock()
        val device = legacyExpeditionDevice(content, MemoryExpeditionStore(), clock, "expedition-simulator", "controller")
        repeat(3) {
            device.start(7200)
            clock.advance(7_200_000); device.poll(); device.idle()
        }
        return device.durableState()
    }

    @Test fun changedProductChartRulesArchiveAndCommitOnceWithoutResettingAnyEarnedTierOrLedger() {
        val before = learnedState()
        val store = ObservedStore(before)
        val nextRules = StarChartRules(version = 2, cellSeconds = 3000, cellsPerPlanet = 10, planetsPerSystem = 6, systemsPerSector = 5)
        val device = legacyExpeditionDevice(content, store, ManualExpeditionClock(), "expedition-simulator", "controller", chartRules = nextRules)
        val after = device.durableState()
        assertEquals(listOf(before), store.archives)
        assertEquals(1, store.writes)
        assertEquals(before.copy(snapshot = ExpeditionV5Migration.toV5(before.snapshot, nextRules)), after)
        assertEquals(StarChartAccounting.tally(before.snapshot.v5!!.chart), StarChartAccounting.tally(after.snapshot.v5!!.chart))
        assertEquals(before.snapshot.v5!!.study, after.snapshot.v5!!.study)
        assertEquals(before.snapshot.v5!!.energy, after.snapshot.v5!!.energy)
        assertEquals(before.snapshot.v5!!.lockResources, after.snapshot.v5!!.lockResources)
        legacyExpeditionDevice(content, store, ManualExpeditionClock(), "expedition-simulator", "controller", chartRules = nextRules)
        assertEquals(1, store.writes)
        assertEquals(1, store.archives.size)
    }

    @Test fun currentDefaultConfigurationAddsNoBootWriteAndOlderAppDoesNotDowngradeSavedRules() {
        val before = learnedState()
        val same = ObservedStore(before)
        assertEquals(before, legacyExpeditionDevice(content, same, ManualExpeditionClock(), "expedition-simulator", "controller").durableState())
        assertEquals(0, same.writes)
        assertTrue(same.archives.isEmpty())
        val future = before.copy(snapshot = ExpeditionV5Migration.toV5(before.snapshot, StarChartRules(version = 2, cellSeconds = 3000)))
        val newer = ObservedStore(future)
        assertEquals(future, legacyExpeditionDevice(content, newer, ManualExpeditionClock(), "expedition-simulator", "controller").durableState())
        assertEquals(0, newer.writes)
        assertTrue(newer.archives.isEmpty())
    }

    @Test fun failedConfigurationWriteRetainsTheOriginalStateAndRetryUsesTheSameMigration() {
        val before = learnedState()
        val store = ObservedStore(before).apply { failWrite = true }
        val nextRules = StarChartRules(version = 2, cellSeconds = 3000)
        assertTrue(runCatching { legacyExpeditionDevice(content, store, ManualExpeditionClock(), "expedition-simulator", "controller", chartRules = nextRules) }.isFailure)
        assertEquals(before, store.value)
        assertEquals(0, store.writes)
        assertEquals(before, store.archives.single())
        store.failWrite = false
        val recovered = legacyExpeditionDevice(content, store, ManualExpeditionClock(), "expedition-simulator", "controller", chartRules = nextRules)
        assertEquals(before.copy(snapshot = ExpeditionV5Migration.toV5(before.snapshot, nextRules)), recovered.durableState())
        assertEquals(1, store.writes)
    }
}
