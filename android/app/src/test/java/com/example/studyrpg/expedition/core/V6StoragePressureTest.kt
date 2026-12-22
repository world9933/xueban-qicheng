package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import kotlin.math.max

/** Full pure ExpeditionSnapshot/reducer pressure, deliberately excluding Android device storage. */
class V6StoragePressureTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private val epoch = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
    private inner class Game(val world: String = "storage-pressure", v6: Boolean = true) {
        val reducer = ExpeditionReducer(content)
        var state = reducer.newWorldV5(world, "device", "controller", "expedition-simulator").let { if (v6) V6Engine.migrate(it, epoch) else it }
        fun credit(session: String, seconds: Long, at: Long = epoch + seconds * 1000, dates: Map<String, Long> = emptyMap(), locked: Long = 0, task: String = "task") {
            val cp = FocusCheckpoint(session, seconds, taskId = task, taskTitle = "真实任务 $task", listName = "专注清单",
                projectId = "workshop", cumulativeVerifiedLockSeconds = locked, rewardRulesVersion = if (state.v6 == null) 5 else 6,
                effectiveDateSeconds = dates, utcMillis = at)
            val next = reducer.reduce(state, ExpeditionAction("cp:${state.lastActionSeq + 1}:$session:$seconds", state.lastActionSeq + 1,
                state.worldId, state.worldEpoch, ExpeditionActionKind.CREDIT_FOCUS, checkpoint = cp))
            assertTrue(next.result.toString(), next.result.accepted)
            state = next.snapshot
        }
        fun ledger(ledger: EnergyLedger) {
            state = state.copy(v5 = state.v5!!.copy(energy = ledger))
            V5FocusAccounting.validate(state)
        }
        fun reload() { state = ExpeditionContent.json.decodeFromString(ExpeditionContent.json.encodeToString(state)) }
    }

    @Test fun consumedLotGetsNewIdentityAndRefundKeepsOriginalAllocationReferences() {
        val g = Game()
        g.credit("same", 60); val initial = g.state.v5!!.energy.lots.single()
        g.credit("same", 120)
        assertEquals(initial.id, g.state.v5!!.energy.lots.single().id)
        assertEquals(initial.order, g.state.v5!!.energy.lots.single().order)
        assertEquals(240L, g.state.v5!!.energy.lots.single().units)
        assertEquals(1L, g.state.v5!!.energy.nextOrder)
        g.ledger(V5FocusAccounting.spend(g.state.v5!!.energy, "first-spend", 180))
        val originalAllocation = g.state.v5!!.energy.allocations.single()
        assertEquals(initial.id, originalAllocation.lotId)
        assertEquals(initial.order, originalAllocation.lotOrder)
        g.credit("same", 180)
        val second = g.state.v5!!.energy.lots.last()
        assertNotEquals(initial.id, second.id); assertEquals(1L, second.order)
        assertEquals(listOf(60L, 120L), g.state.v5!!.energy.lots.map { it.units })
        g.ledger(V5FocusAccounting.refund(g.state.v5!!.energy, "first-spend"))
        assertEquals(listOf(initial.id, second.id), g.state.v5!!.energy.lots.map { it.id })
        assertEquals(listOf(240L, 120L), g.state.v5!!.energy.lots.map { it.units })
        val allocationHistory = g.state.v5!!.energy.allocations
        assertEquals(originalAllocation, allocationHistory.first())
        assertEquals(originalAllocation.id, allocationHistory.last().refundOf)
        assertEquals(initial.id, allocationHistory.last().lotId)
        g.reload()
        val once = g.state.v5!!.energy
        g.ledger(V5FocusAccounting.refund(once, "first-spend"))
        assertEquals(once, g.state.v5!!.energy)
        g.credit("same", 240)
        assertEquals(listOf(240L, 240L), g.state.v5!!.energy.lots.map { it.units })
        assertEquals(listOf(initial.id, second.id), g.state.v5!!.energy.lots.map { it.id })
        assertEquals(allocationHistory, g.state.v5!!.energy.allocations)
        assertEquals(2L, g.state.v5!!.energy.nextOrder)
        // Spending and refunding both identities remains deterministic after tail compaction.
        g.ledger(V5FocusAccounting.spend(g.state.v5!!.energy, "second-spend", 480))
        assertTrue(g.state.v5!!.energy.lots.isEmpty())
        g.ledger(V5FocusAccounting.refund(g.state.v5!!.energy, "second-spend"))
        assertEquals(480L, g.state.v5!!.energy.balanceUnits)
        assertEquals(listOf(initial.id, second.id), g.state.v5!!.energy.lots.map { it.id })
        assertEquals(0L, g.state.v5!!.energy.netSpentUnits)
    }

    @Test fun adjacentDateAndSourceCompactionDoesNotMergeMidnightOrDifferentSessions() {
        val g = Game()
        val midnight = Instant.parse("2026-01-02T16:00:00Z").toEpochMilli()
        g.credit("overnight", 60, midnight - 30000, mapOf("2026-01-02" to 60))
        val firstId = g.state.v5!!.chart.contributions.single().id
        val firstTxId = g.state.v6!!.transactions.single().id
        g.credit("overnight", 90, midnight, mapOf("2026-01-02" to 90))
        g.credit("overnight", 180, midnight + 90000, mapOf("2026-01-02" to 90, "2026-01-03" to 90))
        g.credit("overnight", 240, midnight + 150000, mapOf("2026-01-02" to 90, "2026-01-03" to 150))
        assertEquals(2, g.state.v5!!.chart.contributions.size)
        assertEquals(firstId, g.state.v5!!.chart.contributions.first().id)
        assertEquals(listOf("2026-01-02", "2026-01-03"), g.state.v5!!.chart.contributions.map { it.localDate })
        assertEquals(listOf(90L, 150L), g.state.v5!!.chart.contributions.map { it.endSecond - it.startSecond })
        assertEquals(1, g.state.v5!!.energy.lots.size)
        assertEquals(firstTxId, g.state.v6!!.transactions.single().id)
        assertEquals(480L, g.state.v6!!.transactions.single().energyUnits)
        assertEquals(midnight + 150000, g.state.v6!!.transactions.single().atMillis)
        g.credit("next-session", 60, midnight + 210000, mapOf("2026-01-03" to 60))
        assertEquals(3, g.state.v5!!.chart.contributions.size)
        assertEquals(3, g.state.v6!!.universe.contributions.size)
        assertEquals(2, g.state.v5!!.energy.lots.size)
        assertEquals(2, g.state.v6!!.transactions.size)
        assertEquals(listOf("overnight", "overnight", "next-session"), g.state.v5!!.chart.contributions.map { it.source.sessionId })
        assertEquals(0L, g.state.v6!!.legacyChart!!.totalSurveySeconds)
        g.reload(); V5FocusAccounting.validate(g.state)
    }

    @Test fun legacyV5CheckpointsRetainOriginalLotAndContributionBehavior() {
        val g = Game(v6 = false)
        g.credit("old", 60); g.credit("old", 120)
        assertNull(g.state.v6)
        assertEquals(2, g.state.v5!!.energy.lots.size)
        assertEquals(2, g.state.v5!!.chart.contributions.size)
        assertEquals(listOf("old:60", "old:120"), g.state.v5!!.energy.lots.map { it.id })
    }

    @Test fun focusTransactionsDoNotMergeAcrossAnExchange() {
        val g = Game()
        g.credit("locked", 1500, locked = 1500)
        val first = g.state.v6!!.transactions.single()
        val a = ExpeditionAction("exchange", g.state.lastActionSeq + 1, g.state.worldId, g.state.worldEpoch,
            ExpeditionActionKind.V6_COMMAND, optionId = "exchange", utcMillis = epoch + 1500000)
        val exchanged = g.reducer.reduce(g.state, a)
        assertTrue(exchanged.result.toString(), exchanged.result.accepted); g.state = exchanged.snapshot
        val exchangeHistory = g.state.v6!!.transactions
        g.credit("locked", 1800, locked = 1800)
        assertEquals(exchangeHistory, g.state.v6!!.transactions.take(exchangeHistory.size))
        assertEquals(first, g.state.v6!!.transactions.first())
        assertEquals(2, g.state.v6!!.transactions.count { it.kind == "FOCUS" })
        assertEquals(600L + 300, g.state.v6!!.transactions.last().energyUnits)
        assertEquals("locked", g.state.v6!!.transactions.last().sourceId)
        V5FocusAccounting.validate(g.state)
    }

    @Test(timeout = 60000) fun reportFullTenYearSnapshotsWithRepeatedCheckpoints() {
        println("V6_FULL_SCOPE pure=ExpeditionSnapshot path=ExpeditionReducer days=3650 checkpointsPerLaterDay=6 firstDayIntervalSeconds=5 mode=ordinary upgrades=none spending=none deviceSessionHistory=excluded diskWrites=excluded")
        val allStart = System.nanoTime()
        for (dailyMinutes in listOf(90, 180)) {
            val g = Game("full-state:$dailyMinutes")
            val started = System.nanoTime()
            var checkpoints = 0
            var maxReducerNanos = 0L
            val dailySeconds = dailyMinutes * 60L
            repeat(3650) { day ->
                val date = LocalDate.of(2026, 1, 1).plusDays(day.toLong()).toString()
                val dayStart = epoch + day * 86400000L
                val step = if (day == 0) 5L else dailySeconds / 6
                var cumulative = step
                while (cumulative <= dailySeconds) {
                    val before = System.nanoTime()
                    g.credit("day-$day", cumulative, dayStart + cumulative * 1000, mapOf(date to cumulative), task = "${day % 7}")
                    maxReducerNanos = max(maxReducerNanos, System.nanoTime() - before)
                    cumulative += step; checkpoints++
                }
                if (day == 0) {
                    assertEquals(1, g.state.v5!!.energy.lots.size)
                    assertEquals(1, g.state.v5!!.chart.contributions.size)
                    assertEquals(1, g.state.v6!!.transactions.size)
                    assertEquals(1, g.state.v6!!.universe.contributions.size)
                }
            }
            val generateMs = (System.nanoTime() - started) / 1_000_000.0
            val state = g.state
            val v5 = state.v5!!; val v6 = state.v6!!
            assertEquals(3650 * dailySeconds, v5.study.totalEffectiveSeconds)
            assertEquals(3650, v5.study.watermarks.size)
            assertEquals(3650, v5.energy.lots.size)
            assertEquals(3650, v5.chart.contributions.size)
            assertEquals(3650, v6.transactions.size)
            assertEquals(3650, v6.universe.contributions.size)
            assertEquals(v5.study.totalEffectiveSeconds * 2, v5.energy.balanceUnits)
            assertEquals(v5.study.totalEffectiveSeconds / 1500, v6.encounters.size.toLong())
            assertTrue(v5.energy.allocations.isEmpty())
            assertEquals(0L, v6.legacyChart!!.totalSurveySeconds)
            assertTrue(state.receipts.size <= content.retainedActions)
            V5FocusAccounting.validate(state)
            val encodeStart = System.nanoTime()
            val encoded = ExpeditionContent.json.encodeToString(state)
            val encodeMs = (System.nanoTime() - encodeStart) / 1_000_000.0
            val decodeStart = System.nanoTime()
            val restored = ExpeditionContent.json.decodeFromString<ExpeditionSnapshot>(encoded)
            val decodeMs = (System.nanoTime() - decodeStart) / 1_000_000.0
            assertEquals(state, restored)
            V5FocusAccounting.validate(restored)
            println("V6_FULL_STATE dailyMinutes=$dailyMinutes days=3650 checkpoints=$checkpoints realHours=${v5.study.totalEffectiveSeconds / 3600} sessions=${v5.study.watermarks.size} energyLots=${v5.energy.lots.size} energyLotsPerSession=${v5.energy.lots.size / 3650.0} oldChartSpans=${v5.chart.contributions.size} chartSpansPerSession=${v5.chart.contributions.size / 3650.0} universeSpans=${v6.universe.contributions.size} focusTransactions=${v6.transactions.size} encounters=${v6.encounters.size} allocations=${v5.energy.allocations.size} retainedActionReceipts=${state.receipts.size} jsonBytes=${encoded.toByteArray(Charsets.UTF_8).size} generationMs=$generateMs encodeMs=$encodeMs decodeMs=$decodeMs maxReducerMs=${maxReducerNanos / 1_000_000.0}")
        }
        println("V6_FULL_HOST java=${System.getProperty("java.version")} vm=${System.getProperty("java.vm.name")} os=${System.getProperty("os.name")} arch=${System.getProperty("os.arch")} processors=${Runtime.getRuntime().availableProcessors()} suiteMs=${(System.nanoTime() - allStart) / 1_000_000.0}")
    }
}
