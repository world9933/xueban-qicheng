package com.example.studyrpg.expedition.core

import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI

/** Frozen V1 procedural topology. Future generators must branch on generatorVersion. */
object V6Universe {
    const val PLANET_UNITS = 3600L
    const val ASTEROID_UNITS = 600L
    const val SECTORS_PER_GALAXY = 96
    private val numerators = listOf(2, 3, 4, 6, 8, 12)
    private val thresholds = listOf(4L, 20L, 60L, 150L, 300L)
    private val costs = listOf(30L, 60L, 120L, 240L, 480L)
    private val minutes = listOf(1L, 5L, 15L, 30L, 60L)
    private val solarNames = listOf("水星", "金星", "地球", "火星", "木星", "土星", "天王星", "海王星")
    private val stems = listOf("澄羽", "琉光", "凝川", "望舒", "织霜", "暮帆", "弦海", "青穗", "镜屿", "流萤", "云珀", "弥音", "星沚", "枕潮", "远汀", "晴岚")

    fun multiplierNumerator(level: Int) = numerators[level.coerceIn(0, 5)]
    fun nextUpgrade(state: V6UniverseState): V6SurveyUpgrade? {
        if (state.arrayLevel >= 5 || state.construction != null) return null
        val level = state.arrayLevel
        return V6SurveyUpgrade(level + 1, thresholds[level] * 3600, costs[level], minutes[level] * 60000, numerators[level + 1] / 2.0)
    }

    /** Caller must atomically deduct nextUpgrade.energyCost with this state change. */
    fun startUpgrade(state: V6UniverseState, nowMillis: Long): V6UniverseState {
        val current = advanceTime(state, nowMillis)
        val upgrade = nextUpgrade(current) ?: return current
        if (current.totalRealSeconds < upgrade.requiredRealSeconds) return current
        return current.copy(construction = V6SurveyConstruction(upgrade.targetLevel, nowMillis, Math.addExact(nowMillis, upgrade.durationMillis)))
    }

    fun advanceTime(state: V6UniverseState, nowMillis: Long): V6UniverseState {
        val job = state.construction ?: return state
        if (nowMillis < job.completesAtMillis) return state
        return state.copy(arrayLevel = job.targetLevel, construction = null,
            upgrades = state.upgrades + V6SurveyUpgradeRecord(job.targetLevel, job.completesAtMillis))
    }

    /**
     * Credits a NEW effective-time delta. The existing focus watermark owns replay deduplication.
     * Timestamps describe the effective interval ending at nowMillis. A pending upgrade and local
     * midnight split that interval; callers with paused/noncontiguous time should submit each segment.
     * Historical credit is always 1x and cannot retroactively trigger upgrades or issue resources.
     */
    fun credit(state: V6UniverseState, source: FocusSource, realSeconds: Long, nowMillis: Long, historical: Boolean = false): V6UniverseState {
        require(realSeconds >= 0) { "Negative effective time" }
        if (realSeconds == 0L) return if (historical) state else advanceTime(state, nowMillis)
        require(state.generatorVersion == 1) { "Unsupported universe generator" }
        var current = if (historical) state else advanceTime(state, nowMillis)
        val intervalStart = Math.subtractExact(nowMillis, Math.multiplyExact(realSeconds, 1000L))
        var elapsed = 0L
        val zone = ZoneId.of(current.timeZoneId)
        val epochs = if (historical) emptyList() else current.upgrades.sortedBy { it.activatedAtMillis }
        // Normally level 0 precedes the first epoch. A restored/imported current level without
        // epochs remains a valid initial level (useful for fixtures and explicit imports).
        val initialLevel = if (epochs.isEmpty()) current.arrayLevel else 0
        while (elapsed < realSeconds) {
            val at = Math.addExact(intervalStart, elapsed * 1000)
            val level = if (historical) 0 else epochs.lastOrNull { it.activatedAtMillis <= at }?.level ?: initialLevel
            val nextEpoch = epochs.firstOrNull { it.activatedAtMillis > at }?.activatedAtMillis
            // Match the focus ledger's cumulative whole-second date allocation: a second
            // crossing a fractional midnight belongs to the day in which that second ends.
            val local = Instant.ofEpochMilli(at + 999).atZone(zone)
            val midnight = local.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            // Effective time has whole-second precision; the first second beginning on/after
            // activation uses the new rate. Sub-second construction boundaries round forward.
            val untilEpoch = nextEpoch?.let { ((it - at + 999) / 1000).coerceAtLeast(1) } ?: Long.MAX_VALUE
            val untilBoundary = minOf(untilEpoch, ((midnight - at) / 1000).coerceAtLeast(1))
            val count = minOf(realSeconds - elapsed, untilBoundary)
            val units = Math.multiplyExact(count, multiplierNumerator(level).toLong())
            val end = Math.addExact(current.surveyUnits, units)
            val segment = V6SurveyContribution("survey:${current.surveyUnits}:${source.sessionId}", source, current.surveyUnits, end,
                count, level, local.toLocalDate().toString(), at, at + count * 1000, historical)
            val last = current.contributions.lastOrNull()
            val entries = if (last != null && last.source == source && last.arrayLevel == level && last.localDate == segment.localDate &&
                last.historical == historical && last.endUnit == segment.startUnit && last.endedAtMillis == segment.startedAtMillis) {
                current.contributions.dropLast(1) + last.copy(endUnit = end, realSeconds = last.realSeconds + count, endedAtMillis = segment.endedAtMillis)
            } else current.contributions + segment
            current = current.copy(totalRealSeconds = Math.addExact(current.totalRealSeconds, count), surveyUnits = end, contributions = entries)
            elapsed += count
        }
        return current
    }

    /** Historical chart is retained by V5State. Only reliable study ledger seconds create V6 art. */
    fun migrate(study: StudyLedger, oldChart: StarChartProgress, nowMillis: Long, seed: Long = 6002026L): V6UniverseState {
        val target = study.totalEffectiveSeconds.coerceAtLeast(0)
        val entries = mutableListOf<V6SurveyContribution>()
        var used = 0L
        fun append(source: FocusSource, seconds: Long, localDate: String?) {
            val count = seconds.coerceIn(0, target - used)
            if (count == 0L) return
            entries += V6SurveyContribution("migration:$used:${source.sessionId}", source, used * 2, (used + count) * 2,
                count, 0, localDate, 0, 0, historical = true)
            used += count
        }
        // V5 contributions carry original effective-second ranges, regardless of its old display ratios.
        val bySession = mutableMapOf<String, Long>()
        oldChart.contributions.sortedBy { it.startSecond }.forEach { item ->
            val reliable = study.watermarks[item.source.sessionId]?.effectiveSeconds ?: 0L
            val consumed = bySession[item.source.sessionId] ?: 0L
            val count = (item.endSecond - item.startSecond).coerceAtLeast(0).coerceAtMost((reliable - consumed).coerceAtLeast(0))
            append(item.source, count, item.localDate)
            bySession[item.source.sessionId] = consumed + count
        }
        study.watermarks.toSortedMap().forEach { (id, mark) ->
            val source = study.sources[id] ?: FocusSource(id, taskTitle = "历史专注")
            append(source, (mark.effectiveSeconds - (bySession[id] ?: 0)).coerceAtLeast(0), null)
        }
        if (used < target) append(FocusSource("v6-history-unattributed", taskTitle = "历史专注 · 来源未记录"), target - used, null)
        // Migration date is deliberately not substituted for unknown historical formation dates.
        return V6UniverseState(seed = seed, totalRealSeconds = used, surveyUnits = used * 2, contributions = entries, migrated = true)
    }

    fun validate(state: V6UniverseState) {
        require(state.generatorVersion == 1 && state.arrayLevel in 0..5)
        require(state.totalRealSeconds >= 0 && state.surveyUnits >= 0)
        var cursor = 0L
        var real = 0L
        state.contributions.forEach { c ->
            require(c.startUnit == cursor && c.endUnit > c.startUnit && c.realSeconds > 0)
            require(c.endUnit - c.startUnit == c.realSeconds * multiplierNumerator(c.arrayLevel))
            require(!c.historical || c.arrayLevel == 0)
            cursor = c.endUnit; real += c.realSeconds
        }
        require(cursor == state.surveyUnits && real == state.totalRealSeconds)
        state.construction?.let { require(it.targetLevel == state.arrayLevel + 1 && it.completesAtMillis > it.startedAtMillis) }
    }

    /** Binary search + overlapping spans only; does not expand individual planets or sessions. */
    fun sources(state: V6UniverseState, body: V6CelestialBody, taskId: String? = null, localDate: String? = null): List<V6SourceShare> {
        val all = state.contributions
        var low = 0; var high = all.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (all[mid].endUnit <= body.startUnit) low = mid + 1 else high = mid
        }
        val result = mutableListOf<V6SourceShare>()
        for (index in low until all.size) {
            val c = all[index]
            if (c.startUnit >= body.endUnit) break
            if (taskId != null && (c.source.taskId ?: "free") != taskId) continue
            if (localDate != null && (c.localDate ?: "unknown") != localDate) continue
            val units = (minOf(c.endUnit, body.endUnit) - maxOf(c.startUnit, body.startUnit)).coerceAtLeast(0)
            if (units > 0) result += V6SourceShare(c, units, units.toDouble() / multiplierNumerator(c.arrayLevel))
        }
        return result
    }

    /** Lazily generate only a requested hierarchy level: 96 sectors, 5–10 systems, 4–10 planets. */
    fun children(state: V6UniverseState, parent: V6CelestialBody): List<V6CelestialBody> = when (parent.kind) {
        V6BodyKind.GALAXY -> (0 until SECTORS_PER_GALAXY).map { sector(state, parent.address.galaxy, it) }
        V6BodyKind.SECTOR -> (0 until systemCount(state, parent.address.galaxy, parent.address.sector)).map { system(state, parent.address.galaxy, parent.address.sector, it) }
        V6BodyKind.SYSTEM -> listOf(star(state, parent.address)) + (0 until parent.planetCount).map { planet(state, parent.firstPlanetIndex + it) }
        V6BodyKind.PLANET -> moons(state, parent)
        else -> emptyList()
    }

    fun galaxy(state: V6UniverseState, index: Long): V6CelestialBody {
        require(index >= 0)
        val start = galaxyStart(state, index)
        return body(state, "g$index", null, V6BodyKind.GALAXY, if (index == 0L) "启程银河" else "${name(state.seed, index)}银河 ${index + 1}",
            V6UniverseAddress(index), start, topology(state, index).totalPlanets, .25f + (index % 5) * .12f)
    }

    fun sector(state: V6UniverseState, galaxy: Long, sector: Int): V6CelestialBody {
        require(sector in 0 until SECTORS_PER_GALAXY)
        val topology = topology(state, galaxy)
        val start = galaxyStart(state, galaxy) + topology.sectorStarts[sector]
        val count = topology.sectorStarts[sector + 1] - topology.sectorStarts[sector]
        val arm = sector / 24
        val ordinal = sector % 24
        return body(state, "g$galaxy:s$sector", "g$galaxy", V6BodyKind.SECTOR,
            if (galaxy == 0L && sector == 0) "启程教学星域" else "${name(state.seed + galaxy, sector.toLong())}星域 ${sector + 1}",
            V6UniverseAddress(galaxy, sector), start, count, .13f + ordinal / 23f * .81f,
            arm * (PI / 2).toFloat() + ordinal / 23f * 2.9f)
    }

    fun system(state: V6UniverseState, galaxy: Long, sector: Int, system: Int): V6CelestialBody {
        val topology = topology(state, galaxy)
        require(sector in 0 until SECTORS_PER_GALAXY && system in topology.planets[sector].indices)
        val start = galaxyStart(state, galaxy) + topology.sectorStarts[sector] + topology.planets[sector].take(system).sum()
        return body(state, "g$galaxy:s$sector:y$system", "g$galaxy:s$sector", V6BodyKind.SYSTEM,
            if (galaxy == 0L && sector == 0 && system == 0) "太阳系" else "${name(state.seed + galaxy * 97 + sector, system.toLong())}恒星系 ${system + 1}",
            V6UniverseAddress(galaxy, sector, system), start, topology.planets[sector][system], .25f + system * .07f)
    }

    fun planet(state: V6UniverseState, index: Long): V6CelestialBody {
        require(index >= 0)
        val a = locate(state, index).address
        val solar = a.galaxy == 0L && a.sector == 0 && a.system == 0
        return body(state, "g${a.galaxy}:s${a.sector}:y${a.system}:p${a.planet}", "g${a.galaxy}:s${a.sector}:y${a.system}", V6BodyKind.PLANET,
            if (solar) solarNames[a.planet] else "${name(state.seed + a.galaxy * 731 + a.sector * 17 + a.system, a.planet.toLong())} ${a.planet + 1}",
            a, index, 1, .21f + a.planet * .082f, hasRing = if (solar) a.planet in listOf(5, 6) else mix(state.seed, index) % 5 == 0L)
    }

    fun star(state: V6UniverseState, address: V6UniverseAddress): V6CelestialBody {
        val system = system(state, address.galaxy, address.sector, address.system)
        return body(state, "${system.id}:star", system.id, V6BodyKind.STAR, if (system.firstPlanetIndex == 0L) "太阳" else "${system.name}主星",
            address.copy(planet = 0), system.firstPlanetIndex, 0, 0f).copy(endUnit = system.startUnit)
    }

    fun moons(state: V6UniverseState, planet: V6CelestialBody): List<V6CelestialBody> {
        if (planet.kind != V6BodyKind.PLANET) return emptyList()
        val count = if (planet.firstPlanetIndex < 8) listOf(0, 0, 1, 2, 3, 3, 2, 2)[planet.firstPlanetIndex.toInt()]
            else (mix(planet.visualSeed, 4) % 4).toInt()
        return (0 until count).map { index -> body(state, "${planet.id}:m$index", planet.id, V6BodyKind.MOON,
            if (planet.firstPlanetIndex == 2L) "月球" else "${planet.name}·卫星 ${index + 1}", planet.address,
            planet.firstPlanetIndex, 1, .25f + index * .17f) }
    }

    fun asteroid(state: V6UniverseState, index: Long): V6CelestialBody {
        require(index >= 0)
        val planet = planet(state, index / 6)
        return body(state, "a$index", planet.parentId, V6BodyKind.ASTEROID, "航迹陨石 ${index + 1}", planet.address,
            index / 6, 0, .25f + (mix(state.seed, index + 11) % 650) / 1000f)
            .copy(startUnit = index * ASTEROID_UNITS, endUnit = (index + 1) * ASTEROID_UNITS)
    }

    fun recent(state: V6UniverseState, limit: Int = 12): List<V6CelestialBody> =
        (maxOf(0L, state.completedPlanets - limit.coerceIn(1, 100)) until state.completedPlanets).reversed().map { planet(state, it) }

    fun locate(state: V6UniverseState, planetIndex: Long = state.completedPlanets): V6UniversePosition {
        require(planetIndex >= 0)
        var galaxy = 0L
        var remaining = planetIndex
        while (remaining >= topology(state, galaxy).totalPlanets) { remaining -= topology(state, galaxy).totalPlanets; galaxy++ }
        val t = topology(state, galaxy)
        var sector = 0
        while (remaining >= t.sectorStarts[sector + 1]) sector++
        remaining -= t.sectorStarts[sector]
        var system = 0
        while (remaining >= t.planets[sector][system]) { remaining -= t.planets[sector][system]; system++ }
        return V6UniversePosition(V6UniverseAddress(galaxy, sector, system, remaining.toInt()), planetIndex, galaxy)
    }

    fun systemCount(state: V6UniverseState, galaxy: Long, sector: Int) = topology(state, galaxy).planets[sector].size

    private fun body(state: V6UniverseState, id: String, parent: String?, kind: V6BodyKind, name: String,
        address: V6UniverseAddress, start: Long, count: Int, radius: Float, angle: Float? = null, hasRing: Boolean = false): V6CelestialBody {
        val seed = id.fold(state.seed) { value, char -> mix(value, char.code.toLong()) }
        return V6CelestialBody(id, parent, kind, name, seed, address, start, count,
            start * PLANET_UNITS, (start + count) * PLANET_UNITS, radius,
            angle ?: (seed % 62832) / 10000f, .65f + (seed % 700) / 1000f, (seed % 8).toInt(), hasRing)
    }

    private data class Topology(val planets: List<List<Int>>, val sectorStarts: List<Int>) { val totalPlanets get() = sectorStarts.last() }
    private data class Key(val seed: Long, val version: Int, val galaxy: Long)
    // Bounded metadata cache. No live scene/frame or full history is retained here.
    private val cache = object : LinkedHashMap<Key, Topology>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Topology>?) = size > 64
    }
    @Synchronized private fun topology(state: V6UniverseState, galaxy: Long): Topology {
        require(state.generatorVersion == 1 && galaxy >= 0)
        val key = Key(state.seed, state.generatorVersion, galaxy)
        return cache.getOrPut(key) {
            val planets = (0 until SECTORS_PER_GALAXY).map { sector ->
                if (galaxy == 0L && sector == 0) listOf(8, 4, 5, 6, 7)
                else {
                    val seed = mix(state.seed, galaxy * 997 + sector * 71 + 103)
                    val systems = 5 + (mix(seed, 29) % 6).toInt()
                    (0 until systems).map { 4 + (mix(seed, it.toLong() + 601) % 7).toInt() }
                }
            }
            val starts = mutableListOf(0)
            planets.forEach { starts += starts.last() + it.sum() }
            Topology(planets, starts)
        }
    }
    private fun galaxyStart(state: V6UniverseState, index: Long): Long {
        var total = 0L
        var galaxy = 0L
        while (galaxy < index) { total += topology(state, galaxy).totalPlanets; galaxy++ }
        return total
    }
    private fun name(seed: Long, index: Long) = stems[(mix(seed, index) % stems.size).toInt()]
    /** SplitMix64 finalizer with intentional wrapping; never kotlin Random implementation dependent. */
    private fun mix(seed: Long, index: Long): Long {
        var value = seed + index * -7046029254386353131L
        value = (value xor (value ushr 30)) * -4658895280553007687L
        value = (value xor (value ushr 27)) * -7723592293110705685L
        return (value xor (value ushr 31)) and Long.MAX_VALUE
    }
}
