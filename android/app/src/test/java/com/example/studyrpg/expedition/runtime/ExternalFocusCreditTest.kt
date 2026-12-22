package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.expedition.core.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ExternalFocusCreditTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private fun device(store: ExpeditionStateStore, profile: String = "expedition-first") =
        ExpeditionDevice(content, store, ManualExpeditionClock(), profile, "controller")
    private fun checkpoint(seconds: Long = 60) = FocusCheckpoint("accessory-session", seconds,
        taskId = "math", taskTitle = "高等数学", occurrenceId = "today-math", rewardRulesVersion = 6,
        effectiveDateSeconds = mapOf("2026-09-22" to seconds))
    private fun fails(code: String, block: () -> Unit) {
        try { block(); fail("Expected $code") } catch (e: IllegalArgumentException) { assertEquals(code, e.message) }
    }
    @Test fun realAtomicStoreSurvivesRestartAndRepeatedCredit() {
        val directory = Files.createTempDirectory("external-credit").toFile()
        try {
            val first = device(AtomicExpeditionStore(directory))
            val before = first.state.snapshot
            assertTrue(first.creditExternalCheckpoint(checkpoint()))
            val paid = first.state
            assertEquals(before.v5!!.study.totalEffectiveSeconds + 60, paid.snapshot.v5!!.study.totalEffectiveSeconds)
            assertEquals(before.v5!!.energy.totalCreditedUnits + 120, paid.snapshot.v5!!.energy.totalCreditedUnits)
            assertNotEquals(before.v5!!.chart, paid.snapshot.v5!!.chart)
            assertNotEquals(before.v6!!.universe, paid.snapshot.v6!!.universe)
            repeat(3) { assertFalse(first.creditExternalCheckpoint(checkpoint())) }
            assertEquals(paid, first.state)
            assertTrue(first.state.taskCompletions.isEmpty())
            val restarted = device(AtomicExpeditionStore(directory))
            val loaded = restarted.state
            assertFalse(restarted.creditExternalCheckpoint(checkpoint()))
            assertEquals(loaded, restarted.state)
            assertEquals(60L, restarted.state.snapshot.v5!!.study.watermarks.getValue("accessory-session").effectiveSeconds)
        } finally { directory.deleteRecursively() }
    }
    @Test fun conflictRegressionAndChangedDatesNeverCommit() {
        val d = device(MemoryExpeditionStore())
        d.creditExternalCheckpoint(checkpoint())
        val paid = d.state
        fails("FOCUS_SOURCE_CONFLICT") { d.creditExternalCheckpoint(checkpoint().copy(taskId = "different")) }
        fails("FOCUS_SOURCE_CONFLICT") { d.creditExternalCheckpoint(checkpoint(90).copy(taskTitle = "different")) }
        fails("FOCUS_SECONDS_REGRESSION") { d.creditExternalCheckpoint(checkpoint(30)) }
        fails("FOCUS_SOURCE_CONFLICT") { d.creditExternalCheckpoint(checkpoint().copy(effectiveDateSeconds = emptyMap())) }
        assertEquals(paid, d.state)
    }
    @Test fun failedCommitLeavesNoWatermarkAndRestartCanReplay() {
        val store = MemoryExpeditionStore(); val d = device(store); val before = d.state
        d.failNextWrite = true
        try { d.creditExternalCheckpoint(checkpoint()); fail("Expected storage failure") } catch (_: IllegalStateException) { }
        assertEquals(before, d.state)
        assertNull(d.state.snapshot.v5!!.study.watermarks["accessory-session"])
        assertTrue(device(store).creditExternalCheckpoint(checkpoint()))
    }
    @Test fun rejectsLockRewardsAndOtherRulesAndPreservesZeroSecondResults() {
        val d = device(MemoryExpeditionStore()); val before = d.state
        fails("FOCUS_RULES_MISMATCH") { d.creditExternalCheckpoint(checkpoint().copy(rewardRulesVersion = 5)) }
        fails("FOCUS_LOCK_UNSUPPORTED") { d.creditExternalCheckpoint(checkpoint().copy(cumulativeVerifiedLockSeconds = 1)) }
        assertFalse(d.creditExternalCheckpoint(checkpoint(0)))
        assertEquals(before, d.state)
        val simulator = device(MemoryExpeditionStore(), "expedition-simulator")
        try { simulator.creditExternalCheckpoint(checkpoint()); fail("Expected profile rejection") }
        catch (e: IllegalStateException) { assertEquals("FOCUS_PROFILE_MISMATCH", e.message) }
    }
}
