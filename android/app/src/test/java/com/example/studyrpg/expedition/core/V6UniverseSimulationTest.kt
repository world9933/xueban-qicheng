package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import kotlin.math.ceil

/** Host JVM measurements; Android frame times deliberately require a separate device run. */
class V6UniverseSimulationTest {
    private val epoch = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
    private data class Run(val state: V6UniverseState, val days: Int, val teachingHours: Double?, val firstGalaxyHours: Double?, val energySpent: Long)

    private fun simulate(dailyMinutes: Int, delayDays: Int, untilGalaxy: Boolean, years: Int = 10): Run {
        var state = V6UniverseState()
        val galaxyUnits = V6Universe.galaxy(state, 0).endUnit
        val teachingUnits = V6Universe.sector(state, 0, 0).endUnit
        var teaching: Double? = null
        var galaxy: Double? = null
        var spent = 0L
        var eligibleAt: Long? = null
        var day = 0
        while (if (untilGalaxy) state.surveyUnits < galaxyUnits else day < years * 365) {
            check(day < 20000) { "Simulation failed to converge" }
            val dayStart = epoch + day * 86400000L
            var now = dayStart
            var remaining = dailyMinutes * 60L
            state = V6Universe.advanceTime(state, now)
            while (remaining > 0) {
                val quote = V6Universe.nextUpgrade(state)
                if (quote != null && state.totalRealSeconds >= quote.requiredRealSeconds && eligibleAt == null) eligibleAt = now
                val canStart = quote != null && delayDays >= 0 && eligibleAt != null && now >= eligibleAt!! + delayDays * 86400000L && state.totalRealSeconds / 60 - spent >= quote.energyCost
                if (canStart) { state = V6Universe.startUpgrade(state, now); spent += quote!!.energyCost; eligibleAt = null }
                val thresholdSeconds = quote?.let { (it.requiredRealSeconds - state.totalRealSeconds).takeIf { left -> left > 0 } } ?: Long.MAX_VALUE
                val constructionSeconds = state.construction?.let { ((it.completesAtMillis - now + 999) / 1000).coerceAtLeast(1) } ?: Long.MAX_VALUE
                val delayedSeconds = if (quote != null && eligibleAt != null && delayDays >= 0) ((eligibleAt!! + delayDays * 86400000L - now + 999) / 1000).takeIf { it > 0 } ?: Long.MAX_VALUE else Long.MAX_VALUE
                val numerator = V6Universe.multiplierNumerator(state.arrayLevel)
                val toGalaxy = if (untilGalaxy) ceil((galaxyUnits - state.surveyUnits).toDouble() / numerator).toLong().coerceAtLeast(1) else Long.MAX_VALUE
                val toTeaching = if (teaching == null) ceil((teachingUnits - state.surveyUnits).toDouble() / numerator).toLong().coerceAtLeast(1) else Long.MAX_VALUE
                val count = minOf(remaining, thresholdSeconds, constructionSeconds, delayedSeconds, toGalaxy, toTeaching)
                now += count * 1000
                state = V6Universe.credit(state, FocusSource("day-$day", "simulation", "节奏模拟"), count, now)
                if (teaching == null && state.surveyUnits >= teachingUnits) teaching = state.totalRealSeconds / 3600.0
                if (galaxy == null && state.surveyUnits >= galaxyUnits) galaxy = state.totalRealSeconds / 3600.0
                remaining -= count
                if (untilGalaxy && state.surveyUnits >= galaxyUnits) break
            }
            day++
        }
        return Run(state, day, teaching, galaxy, spent)
    }

    @Test fun reportThirtyNinetyOneEightyAndDelayedUpgradeCurves() {
        println("V6_CURVE_HEADER dailyMinutes,upgradeDelayDays,learningDays,realHours,teachingHours,arrayLevel,planets,asteroids,arrayEnergySpent")
        for (daily in listOf(30, 90, 180)) {
            var timely: Run? = null
            for (delay in listOf(0, 30, -1)) {
                val run = simulate(daily, delay, untilGalaxy = true)
                V6Universe.validate(run.state)
                if (delay == 0) timely = run else assertTrue(run.state.totalRealSeconds >= timely!!.state.totalRealSeconds)
                println("V6_CURVE $daily,$delay,${run.days},${"%.4f".format(run.firstGalaxyHours)},${"%.4f".format(run.teachingHours)},${run.state.arrayLevel},${run.state.completedPlanets},${run.state.completedAsteroids},${run.energySpent}")
            }
        }
    }

    @Test fun reportTenYearsLazyEntryZoomAndSourceQueries() {
        val generateStart = System.nanoTime()
        val run = simulate(180, 0, untilGalaxy = false)
        val generationMs = (System.nanoTime() - generateStart) / 1_000_000.0
        val state = run.state
        V6Universe.validate(state)
        assertEquals(10L * 365 * 180 * 60, state.totalRealSeconds)
        assertTrue(state.completedPlanets > 100000)
        val position = V6Universe.locate(state)
        val currentGalaxy = V6Universe.galaxy(state, position.address.galaxy)
        fun percentile(label: String, action: (Int) -> Unit) {
            repeat(100) { action(it) }
            val samples = LongArray(1000) { index -> val before = System.nanoTime(); action(index); System.nanoTime() - before }.sorted()
            println("V6_PERF $label medianUs=${samples[500] / 1000.0} p95Us=${samples[950] / 1000.0} maxUs=${samples.last() / 1000.0}")
        }
        percentile("entry_current_galaxy") { V6Universe.children(state, currentGalaxy) }
        percentile("zoom_to_system") { n ->
            val body = V6Universe.planet(state, (n.toLong() * 997) % state.completedPlanets)
            V6Universe.children(state, V6Universe.system(state, body.address.galaxy, body.address.sector, body.address.system))
        }
        percentile("source_query") { n ->
            val body = V6Universe.planet(state, (n.toLong() * 997) % state.completedPlanets)
            assertTrue(V6Universe.sources(state, body).isNotEmpty())
        }
        val serializeStart = System.nanoTime()
        val encoded = Json.encodeToString(state)
        val serializeMs = (System.nanoTime() - serializeStart) / 1_000_000.0
        val restored = Json.decodeFromString<V6UniverseState>(encoded)
        assertEquals(state, restored)
        val beforeIdentity = V6Universe.planet(state, 2)
        assertEquals(beforeIdentity, V6Universe.planet(restored, 2))
        println("V6_TEN_YEARS realHours=${state.totalRealSeconds / 3600} planets=${state.completedPlanets} asteroids=${state.completedAsteroids} galaxiesCompleted=${position.completedGalaxies} contributionSpans=${state.contributions.size} jsonBytes=${encoded.toByteArray().size} generationMs=$generationMs serializeMs=$serializeMs")
        println("V6_HOST java=${System.getProperty("java.version")} vm=${System.getProperty("java.vm.name")} os=${System.getProperty("os.name")} arch=${System.getProperty("os.arch")} cpu=${Runtime.getRuntime().availableProcessors()}")
    }
}
