package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class V6UniverseTest {
    private val start = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
    private fun earn(state: V6UniverseState, seconds: Long, id: String = "session", at: Long = start + seconds * 1000) =
        V6Universe.credit(state, FocusSource(id, "task-$id", "任务 $id"), seconds, at)

    @Test fun firstFiveAndThirtyMinutesRetainAsteroidsAndIncompleteTrails() {
        val first = earn(V6UniverseState(), 299)
        assertEquals(0L, first.completedAsteroids); assertEquals(0L, first.completedPlanets)
        assertEquals(299L, first.contributions.single().realSeconds)
        val rock = earn(first, 1, at = start + 300000)
        assertEquals(1L, rock.completedAsteroids); assertEquals(0L, rock.completedPlanets)
        val rockIdentity = V6Universe.asteroid(rock, 0)
        val planet = earn(rock, 1500, at = start + 1800000)
        assertEquals(6L, planet.completedAsteroids); assertEquals(1L, planet.completedPlanets)
        assertEquals(rockIdentity, V6Universe.asteroid(planet, 0))
        assertEquals("水星", V6Universe.planet(planet, 0).name)
        V6Universe.validate(planet)
    }

    @Test fun solarSystemAndTeachingSectorHaveFrozenCapacities() {
        val state = V6UniverseState()
        val solar = V6Universe.system(state, 0, 0, 0)
        assertEquals(8, solar.planetCount)
        assertEquals(listOf("太阳", "水星", "金星", "地球", "火星", "木星", "土星", "天王星", "海王星"), V6Universe.children(state, solar).map { it.name })
        assertTrue(V6Universe.star(state, V6UniverseAddress()).isMapped(state))
        assertFalse(V6Universe.planet(state, 0).isMapped(state))
        assertEquals(listOf(8, 4, 5, 6, 7), V6Universe.children(state, V6Universe.sector(state, 0, 0)).map { it.planetCount })
        assertEquals(30, V6Universe.sector(state, 0, 0).planetCount)
        assertTrue(solar.isMapped(earn(state, 4 * 3600)))
        assertEquals(1, V6Universe.locate(state, 8).address.system)
    }

    @Test fun upgradeThresholdCostAndOfflineDeadlineAreExactAndIncremental() {
        val state = earn(V6UniverseState(), 4 * 3600)
        val before = V6Universe.planet(state, 0)
        val at = start + 4 * 3600000
        val quote = V6Universe.nextUpgrade(state)!!
        assertEquals(30L, quote.energyCost); assertEquals(60000L, quote.durationMillis)
        assertEquals(V6UniverseState(), V6Universe.startUpgrade(V6UniverseState(), at))
        val job = V6Universe.startUpgrade(state, at)
        assertEquals(0, V6Universe.advanceTime(job, at + 59999).arrayLevel)
        val next = earn(job, 120, "after", at + 120000)
        assertEquals(1, next.arrayLevel)
        assertEquals(state.surveyUnits + 60 * 2 + 60 * 3, next.surveyUnits)
        assertEquals(listOf(0, 1), next.contributions.takeLast(2).map { it.arrayLevel })
        assertEquals(before, V6Universe.planet(next, 0))
        assertEquals(state.totalRealSeconds + 120, next.totalRealSeconds)
        assertNull(next.construction)
        V6Universe.validate(next)
    }

    @Test fun fractionalRateAndRestartNeverRoundAwayEffectiveTime() {
        var state = V6UniverseState(arrayLevel = 1)
        repeat(1200) { index -> state = earn(state, 1, at = start + (index + 1) * 1000L) }
        assertEquals(3600L, state.surveyUnits); assertEquals(1200L, state.totalRealSeconds)
        assertEquals(1L, state.completedPlanets); assertEquals(1, state.contributions.size)
        val json = Json { encodeDefaults = true }
        val restored = json.decodeFromString<V6UniverseState>(json.encodeToString(state))
        assertEquals(state, restored)
        assertEquals(V6Universe.planet(state, 0), V6Universe.planet(restored, 0))
        V6Universe.validate(restored)
    }

    @Test fun sourcesUseOverlapAndPreserveTaskDateAndHistoricalFlags() {
        val first = earn(V6UniverseState(), 1200, "first")
        val second = earn(first.copy(arrayLevel = 1), 400, "second", start + 1600000)
        val planet = V6Universe.planet(second, 0)
        val shares = V6Universe.sources(second, planet)
        assertEquals(listOf(1200.0, 400.0), shares.map { it.realSeconds })
        assertEquals(1600.0, shares.sumOf { it.realSeconds }, 0.0)
        assertEquals(1, V6Universe.sources(second, planet, taskId = "task-first").size)
        assertTrue(V6Universe.sources(second, planet, localDate = "1900-01-01").isEmpty())
        assertEquals(planet, V6Universe.planet(second, 0))
    }

    @Test fun midnightAndSubfiveMinuteSessionsRetainSeparateTrails() {
        val midnight = Instant.parse("2026-01-02T16:00:00Z").toEpochMilli()
        val split = earn(V6UniverseState(), 120, "overnight", midnight + 60000)
        assertEquals(listOf("2026-01-02", "2026-01-03"), split.contributions.map { it.localDate })
        val second = earn(split, 30, "next", midnight + 90000)
        assertEquals(3, second.contributions.size)
        assertEquals(150L, second.totalRealSeconds)
        assertEquals(0L, second.completedAsteroids)
        V6Universe.validate(second)
    }

    @Test fun fractionalMidnightMatchesWholeSecondFocusDateAllocation() {
        val midnight = Instant.parse("2026-01-02T16:00:00Z").toEpochMilli()
        val state = earn(V6UniverseState(), 2, "fractional", midnight + 1500)
        assertEquals(1, state.contributions.size)
        assertEquals("2026-01-03", state.contributions.single().localDate)
        assertEquals(2L, state.contributions.single().realSeconds)
        V6Universe.validate(state)
    }

    @Test fun historicalMigrationUsesOnlyRealLedgerAndCannotAwardEfficiency() {
        val source = FocusSource("old", "history", "旧任务")
        val study = StudyLedger(totalEffectiveSeconds = 1800, watermarks = mapOf("old" to StudyWatermark(1800)), sources = mapOf("old" to source))
        val old = StarChartProgress(totalSurveySeconds = 90000, contributions = listOf(ChartContribution("old-contribution", source, 0, 90000, "2025-12-13")))
        val state = V6Universe.migrate(study, old, start)
        assertEquals(1800L, state.totalRealSeconds); assertEquals(3600L, state.surveyUnits)
        assertEquals(1L, state.completedPlanets); assertEquals(0, state.arrayLevel)
        assertEquals("2025-12-13", state.contributions.single().localDate)
        assertTrue(state.contributions.single().historical)
        assertTrue(state.migrated)
        assertEquals(90000L, old.totalSurveySeconds)
        V6Universe.validate(state)
    }

    @Test fun unknownHistoricalDatesStayUnknownAndEmptyLedgerDoesNotCreateUniverse() {
        val source = FocusSource("legacy")
        val old = StarChartProgress(totalSurveySeconds = 999999, contributions = listOf(ChartContribution("old", source, 0, 999999)))
        assertEquals(0L, V6Universe.migrate(StudyLedger(), old, start).totalRealSeconds)
        val migrated = V6Universe.migrate(StudyLedger(totalEffectiveSeconds = 10), old, start)
        assertNull(migrated.contributions.single().localDate)
        assertEquals("v6-history-unattributed", migrated.contributions.single().source.sessionId)
        V6Universe.validate(migrated)
    }

    @Test fun everyGalaxyHasFourArmsAndLaterTopologyStaysWithinBounds() {
        val state = V6UniverseState()
        repeat(8) { g ->
            val galaxy = V6Universe.galaxy(state, g.toLong())
            val sectors = V6Universe.children(state, galaxy)
            assertEquals(96, sectors.size)
            assertEquals(4, sectors.groupBy { it.address.sector / 24 }.size)
            sectors.forEach { sector ->
                val systems = V6Universe.children(state, sector)
                assertTrue(systems.size in 5..10)
                systems.forEach { assertTrue(it.planetCount in 4..10) }
                assertEquals(sector.planetCount, systems.sumOf { it.planetCount })
            }
            assertEquals(galaxy.planetCount, sectors.sumOf { it.planetCount })
        }
    }

    @Test fun nextGalaxyNeverChangesOldIdentityParentsOrSatellites() {
        val state = V6UniverseState()
        val first = V6Universe.planet(state, 2)
        val moons = V6Universe.moons(state, first)
        val total = V6Universe.galaxy(state, 0).planetCount.toLong()
        val next = V6Universe.locate(state, total)
        assertEquals(1L, next.address.galaxy)
        assertEquals(0, next.address.sector)
        assertEquals(0, next.address.system)
        assertEquals(0, next.address.planet)
        assertEquals(first, V6Universe.planet(state.copy(arrayLevel = 5, surveyUnits = total * 3600), 2))
        assertEquals(moons, V6Universe.moons(state.copy(arrayLevel = 5), first))
        assertEquals("月球", moons.single().name)
    }

    @Test(expected = IllegalArgumentException::class) fun negativeFocusCannotRevokeOrCreateSurvey() {
        V6Universe.credit(V6UniverseState(), FocusSource("bad"), -1, start)
    }
}
