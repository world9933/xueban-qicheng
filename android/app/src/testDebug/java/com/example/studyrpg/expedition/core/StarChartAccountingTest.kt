package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class StarChartAccountingTest {
    private val json = ExpeditionContent.json
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource("expedition/content.v1.json")!!.readText())
    private val reducer = ExpeditionReducer(content)
    private fun fresh() = reducer.newWorldV5("chart-world", "chart-device", "chart-controller", "expedition-demo")
    private fun earn(s: ExpeditionSnapshot, id: String, seconds: Long, locked: Long = 0) =
        V5FocusAccounting.credit(s, FocusCheckpoint(id, seconds, cumulativeVerifiedLockSeconds = locked))

    @Test fun missingFieldsUseOriginalRulesAndRoundTripWithoutChangingHistoricalProgress() {
        val old = json.decodeFromString<StarChartProgress>("""{"totalSurveySeconds":152999,"retainedCompletedCells":0,"chartVersion":1}""")
        assertEquals(StarChartRules(), old.rules)
        assertEquals(101L, old.completedCells); assertEquals(16L, old.completedPlanets)
        assertEquals(4L, old.completedSystems); assertEquals(1L, old.completedSectors)
        assertEquals(1499L, old.liveCellSeconds)
        val credited = StarChartAccounting.credit(old, 1)
        val restored = json.decodeFromString<StarChartProgress>(json.encodeToString(credited))
        assertEquals(credited, restored); assertEquals(102L, restored.completedCells)
        assertEquals(17L, restored.completedPlanets); assertEquals(0L, restored.liveCellSeconds)
        StarChartAccounting.validate(restored)
    }

    @Test fun largerThresholdKeepsAllFourEarnedLevelsAndEveryNewSecondAdvancesImmediately() {
        val before = StarChartProgress(totalSurveySeconds = 152999)
        val next = StarChartRules(2, 1800, 8, 5, 5)
        val changed = StarChartAccounting.reconfigure(before, next)
        assertEquals(101L, changed.completedCells); assertEquals(16L, changed.completedPlanets)
        assertEquals(4L, changed.completedSystems); assertEquals(1L, changed.completedSectors)
        assertEquals(1499L, changed.liveCellSeconds)
        val one = StarChartAccounting.credit(changed, 1)
        assertEquals(1500L, one.liveCellSeconds)
        val cell = StarChartAccounting.credit(one, 300)
        assertEquals(102L, cell.completedCells); assertEquals(0L, cell.liveCellSeconds)
        val planet = StarChartAccounting.credit(cell, 3600)
        assertEquals(104L, planet.completedCells); assertEquals(17L, planet.completedPlanets)
        assertEquals(4L, planet.completedSystems); assertEquals(1L, planet.completedSectors)
        assertEquals(before.totalSurveySeconds + 3901, planet.totalSurveySeconds)
    }

    @Test fun smallerRatiosRedeemCarriedInputsAtEveryLayerWithoutDeletingEarnedUnits() {
        val before = StarChartProgress(totalSurveySeconds = 23 * 1500 + 1499)
        val changed = StarChartAccounting.reconfigure(before, StarChartRules(2, 600, 4, 3, 2))
        assertEquals(before.totalSurveySeconds, changed.totalSurveySeconds)
        assertEquals(25L, changed.completedCells); assertEquals(4L, changed.completedPlanets)
        assertEquals(1L, changed.completedSystems); assertEquals(0L, changed.completedSectors)
        assertEquals(299L, changed.liveCellSeconds)
        val after = StarChartAccounting.credit(changed, 301)
        assertEquals(26L, after.completedCells); assertEquals(5L, after.completedPlanets)
        assertEquals(0L, after.liveCellSeconds)
        assertEquals(StarChartAccounting.planet(before, 0), StarChartAccounting.planet(changed, 0))
        StarChartAccounting.validate(after)
    }

    @Test fun oldPlanetSourceIntervalsNeverGetRescaledAndNewPlanetUsesItsOwnRate() {
        val initial = earn(fresh(), "old-date", 18000)
        val oldChart = initial.v5!!.chart
        val changed = ExpeditionV5Migration.toV5(initial, StarChartRules(2, 1800, 8, 5, 5))
        val after = earn(changed, "new-date", 14400).v5!!.chart
        for (planet in 0L..1L) assertEquals(StarChartAccounting.planet(oldChart, planet), StarChartAccounting.planet(after, planet))
        val third = StarChartAccounting.planet(after, 2)
        assertEquals(18000L, third.startSecond); assertEquals(32400L, third.endSecond)
        assertEquals(8, third.requiredCells); assertEquals(8L, third.completedCells)
        assertEquals(12L, StarChartAccounting.cellsCompletedBetween(after, 0, 18000))
        assertEquals(8L, StarChartAccounting.cellsCompletedBetween(after, 18000, 32400))
        assertEquals(listOf("old-date", "new-date"), after.contributions.map { it.source.sessionId })
        val overlap = after.contributions.map { entry -> entry.source.sessionId to
            (minOf(entry.endSecond, third.endSecond) - maxOf(entry.startSecond, third.startSecond)).coerceAtLeast(0) }.filter { it.second > 0 }
        assertEquals(listOf("new-date" to 14400L), overlap)
    }

    @Test fun partialPlanetSourceRangesRemainContiguousAcrossMultipleRuleChanges() {
        var chart = StarChartProgress(totalSurveySeconds = 10000)
        chart = StarChartAccounting.reconfigure(chart, StarChartRules(2, 1800, 8, 5, 5))
        chart = StarChartAccounting.credit(chart, 13400)
        assertEquals(2L, chart.completedPlanets)
        assertEquals(9000L, StarChartAccounting.planet(chart, 1).startSecond)
        assertEquals(23400L, StarChartAccounting.planet(chart, 1).endSecond)
        chart = StarChartAccounting.credit(chart, 3600)
        chart = StarChartAccounting.reconfigure(chart, StarChartRules(3, 600, 3, 2, 2))
        chart = StarChartAccounting.credit(chart, 1800)
        var previous = 0L
        for (i in 0 until chart.completedPlanets) {
            val planet = StarChartAccounting.planet(chart, i)
            assertEquals(previous, planet.startSecond); assertTrue(planet.endSecond > planet.startSecond)
            previous = planet.endSecond
        }
        assertTrue(previous <= chart.totalSurveySeconds)
        assertEquals(chart.completedCells, StarChartAccounting.cellsCompletedBetween(chart, 0, chart.totalSurveySeconds))
        StarChartAccounting.validate(chart)
    }

    @Test fun configurationAdoptionIsPersistableIdempotentAndDoesNotChangeAnyRewardOrGameLedger() {
        val initial = earn(fresh(), "locked", 1700, 1700)
        val rules = StarChartRules(2, 2000, 8, 5, 5)
        val updated = ExpeditionV5Migration.toV5(initial, rules)
        assertEquals(initial.revision + 1, updated.revision); assertEquals(initial.eventSeq + 1, updated.eventSeq)
        assertEquals(initial.v5!!.study, updated.v5!!.study); assertEquals(initial.v5!!.energy, updated.v5!!.energy)
        assertEquals(initial.v5!!.lockResources, updated.v5!!.lockResources)
        assertEquals(initial.v5!!.chart.contributions, updated.v5!!.chart.contributions)
        assertEquals(initial.regionAccess, updated.regionAccess); assertEquals(initial.active, updated.active)
        assertEquals(initial.completedExpeditions, updated.completedExpeditions)
        val restored = json.decodeFromString<ExpeditionSnapshot>(json.encodeToString(updated))
        assertEquals(updated, restored); assertEquals(updated, ExpeditionV5Migration.toV5(restored, rules))
        assertEquals(updated, ExpeditionV5Migration.toV5(restored)) // An older application's default must not downgrade the saved rate.
        val continued = earn(restored, "locked", 3500, 3500)
        assertEquals(2L, continued.v5!!.chart.completedCells)
        assertEquals(10500L, continued.v5!!.energy.balanceUnits); assertEquals(2L, continued.v5!!.lockResources.minted)
    }

    @Test fun discoveryPromotionUsesMonotonicCellCountsAndNeverReissuesClaimedEvents() {
        val initial = earn(fresh(), "study", 1499)
        assertTrue(initial.v5!!.chart.discoveries.isEmpty())
        val promoted = ExpeditionV5Migration.toV5(initial, StarChartRules(2, 600, 6, 4, 4))
        assertEquals(setOf("lost_scout", "river_blueprint"), promoted.v5!!.chart.discoveries.keys)
        val acknowledged = promoted.v5!!.chart.discoveries.mapValues { it.value.copy(acknowledged = true) }
        val saved = promoted.copy(v5 = promoted.v5!!.copy(chart = promoted.v5!!.chart.copy(discoveries = acknowledged)))
        val continued = earn(saved, "study", 3600)
        assertTrue(acknowledged.all { continued.v5!!.chart.discoveries[it.key] == it.value })
        assertEquals(4, continued.v5!!.chart.discoveries.size)
        assertTrue(continued.v5!!.sideQuestClaims.isEmpty()); assertTrue(continued.v5!!.ownedTools.isEmpty())
        val replay = earn(continued, "study", 3600)
        assertEquals(continued, replay)
    }

    @Test fun retainedLegacyCountDoesNotCauseFutureLearningToWaitForHistoricalSecondsToCatchUp() {
        val retained = StarChartProgress(totalSurveySeconds = 1000, retainedCompletedCells = 100)
        val next = StarChartAccounting.credit(retained, 500)
        assertEquals(101L, next.completedCells); assertEquals(0L, next.liveCellSeconds)
        assertEquals(1500L, next.totalSurveySeconds)
        assertTrue(next.completedPlanets >= retained.completedPlanets)
        assertEquals(0L, StarChartAccounting.planet(next, 10).endSecond)
        assertEquals(6, StarChartAccounting.planet(next, 16).requiredCells)
    }

    @Test fun changedGroupingKeepsLandingCellIdentityAndDoesNotPretendItWasVisited() {
        val changed = ExpeditionV5Migration.toV5(fresh(), StarChartRules(2, 1500, 4, 3, 2))
        val nodes = V5Rules.chartNodes(changed)
        assertEquals(listOf(0L, 0L, 0L, 0L, 1L, 1L), nodes.map { it.planetIndex })
        assertEquals((0L..5L).toList(), nodes.map { it.cellStart })
        assertTrue(nodes.none { it.visited || it.completed })
        val oldEarnedPlanet = ExpeditionV5Migration.toV5(earn(fresh(), "already", 9000), StarChartRules(2, 1500, 4, 3, 2))
        assertTrue(V5Rules.chartNodes(oldEarnedPlanet).all { it.planetIndex == 0L })
    }

    @Test fun sameVersionParameterReuseAndInvalidValuesAreRejectedWithoutMutatingTheChart() {
        val initial = StarChartProgress(totalSurveySeconds = 500)
        assertThrows(IllegalArgumentException::class.java) { StarChartAccounting.reconfigure(initial, StarChartRules(cellSeconds = 1800)) }
        assertThrows(IllegalArgumentException::class.java) { StarChartAccounting.reconfigure(initial, StarChartRules(2, 0)) }
        val newer = StarChartAccounting.reconfigure(initial, StarChartRules(2, 1800))
        assertThrows(IllegalArgumentException::class.java) { StarChartAccounting.reconfigure(newer, StarChartRules()) }
        assertEquals(500L, initial.liveCellSeconds)
    }
}
