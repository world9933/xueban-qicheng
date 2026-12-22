package com.example.studyrpg.expedition.core

import kotlinx.serialization.Serializable

/** Product configuration, saved with progress. Energy and lock-crystal rates are separate rules. */
@Serializable data class StarChartRules(val version: Int = 1, val cellSeconds: Long = 1500,
    val cellsPerPlanet: Int = 6, val planetsPerSystem: Int = 4, val systemsPerSector: Int = 4) {
    fun validate() {
        require(version > 0 && cellSeconds in 1..31_536_000L && cellsPerPlanet in 1..100 &&
            planetsPerSystem in 1..100 && systemsPerSector in 1..100) { "INVALID_CHART_RULES" }
    }
}

/** Every level keeps its earned count and its unfinished input, independently of the next ratio. */
@Serializable data class StarChartTally(val cells: Long = 0, val planets: Long = 0, val systems: Long = 0, val sectors: Long = 0,
    val cellSeconds: Long = 0, val planetCells: Long = 0, val systemPlanets: Long = 0, val sectorSystems: Long = 0)
@Serializable data class StarChartEpoch(val startSecond: Long = 0, val rules: StarChartRules = StarChartRules(),
    val start: StarChartTally = StarChartTally())

data class ChartPlanetSummary(val index: Long, val cellStart: Long, val cellEnd: Long, val completedCells: Long,
    val requiredCells: Int, val active: Boolean, val liveCellFraction: Float, val startSecond: Long, val endSecond: Long)
data class ChartGroupSummary(val index: Long, val childStart: Long, val childEnd: Long,
    val completedChildren: Long, val requiredChildren: Int)

object StarChartAccounting {
    private fun advance(e: StarChartEpoch, second: Long): StarChartTally {
        require(second >= e.startSecond) { "CHART_TIME_REVERSED" }
        val r = e.rules; r.validate(); val a = e.start
        val seconds = Math.addExact(a.cellSeconds, second - e.startSecond)
        val newCells = seconds / r.cellSeconds
        val planetCells = Math.addExact(a.planetCells, newCells)
        val newPlanets = planetCells / r.cellsPerPlanet
        val systemPlanets = Math.addExact(a.systemPlanets, newPlanets)
        val newSystems = systemPlanets / r.planetsPerSystem
        val sectorSystems = Math.addExact(a.sectorSystems, newSystems)
        return StarChartTally(Math.addExact(a.cells, newCells), Math.addExact(a.planets, newPlanets),
            Math.addExact(a.systems, newSystems), Math.addExact(a.sectors, sectorSystems / r.systemsPerSector),
            seconds % r.cellSeconds, planetCells % r.cellsPerPlanet,
            systemPlanets % r.planetsPerSystem, sectorSystems % r.systemsPerSector)
    }

    fun tally(chart: StarChartProgress): StarChartTally {
        chart.rules.validate()
        chart.ruleEpochs.lastOrNull()?.let { return advance(it, chart.totalSurveySeconds) }
        val base = advance(StarChartEpoch(rules = chart.rules), chart.totalSurveySeconds)
        if (chart.retainedCompletedCells <= base.cells) return base
        // Compatibility with the old retained-count field. Materialization below prevents a future stall.
        val cells = chart.retainedCompletedCells; val r = chart.rules
        val planets = cells / r.cellsPerPlanet; val systems = planets / r.planetsPerSystem
        return base.copy(cells = cells, planets = planets, systems = systems, sectors = systems / r.systemsPerSector,
            planetCells = cells % r.cellsPerPlanet, systemPlanets = planets % r.planetsPerSystem,
            sectorSystems = systems % r.systemsPerSector)
    }

    private fun materialize(chart: StarChartProgress): StarChartProgress {
        if (chart.ruleEpochs.isNotEmpty()) return chart
        val first = StarChartEpoch(rules = chart.rules)
        val natural = advance(first, chart.totalSurveySeconds)
        val saved = tally(chart)
        return chart.copy(ruleEpochs = listOf(first) + if (saved == natural) emptyList() else
            listOf(StarChartEpoch(chart.totalSurveySeconds, chart.rules, saved)))
    }

    /** Only genuine accepted study calls this. A configuration migration never edits contribution seconds. */
    fun credit(chart: StarChartProgress, deltaSeconds: Long, entries: List<ChartContribution> = emptyList()): StarChartProgress {
        require(deltaSeconds >= 0) { "INVALID_CHART_DELTA" }
        val current = materialize(chart)
        return discover(current.copy(totalSurveySeconds = Math.addExact(current.totalSurveySeconds, deltaSeconds),
            contributions = current.contributions + entries))
    }

    /** Idempotent same-version adoption; version reuse with different values and downgrades are rejected. */
    fun reconfigure(chart: StarChartProgress, next: StarChartRules): StarChartProgress {
        next.validate()
        if (next == chart.rules) return chart
        require(next.version > chart.rules.version) { "CHART_RULE_VERSION_CONFLICT" }
        val current = materialize(chart)
        val epoch = StarChartEpoch(current.totalSurveySeconds, next, tally(current))
        return discover(current.copy(rules = next, ruleEpochs = current.ruleEpochs + epoch))
    }

    private fun discover(chart: StarChartProgress): StarChartProgress {
        val cells = chart.completedCells
        val additions = V5Content.sideQuests.filter {
            it.id !in chart.discoveries && Math.addExact(chart.legacyDiscoveryCutoffCell, it.discoveryCell) <= cells
        }.associate { it.id to DiscoveryEvent("discovery:${it.id}", Math.addExact(chart.legacyDiscoveryCutoffCell, it.discoveryCell), it.id) }
        return if (additions.isEmpty()) chart else chart.copy(discoveries = chart.discoveries + additions)
    }

    private fun count(t: StarChartTally, level: Int) = when (level) { 0 -> t.cells; 1 -> t.planets; 2 -> t.systems; else -> t.sectors }
    private fun input(e: StarChartEpoch, level: Int) = when (level) { 0 -> e.startSecond; 1 -> e.start.cells; 2 -> e.start.planets; else -> e.start.systems }
    private fun carry(e: StarChartEpoch, level: Int) = when (level) { 0 -> e.start.cellSeconds; 1 -> e.start.planetCells; 2 -> e.start.systemPlanets; else -> e.start.sectorSystems }
    private fun ratio(r: StarChartRules, level: Int): Long = when (level) { 0 -> r.cellSeconds; 1 -> r.cellsPerPlanet.toLong(); 2 -> r.planetsPerSystem.toLong(); else -> r.systemsPerSector.toLong() }

    /** Child-unit boundary for an earned unit, using the rule under which that unit was completed. */
    private fun boundary(chart: StarChartProgress, level: Int, completed: Long): Long {
        require(completed >= 0)
        if (completed == 0L) return 0
        val epochs = materialize(chart).ruleEpochs
        epochs.forEachIndexed { index, e ->
            val end = advance(e, epochs.getOrNull(index + 1)?.startSecond ?: chart.totalSurveySeconds)
            if (completed > count(e.start, level) && completed <= count(end, level))
                return Math.addExact(input(e, level), Math.multiplyExact(completed - count(e.start, level), ratio(e.rules, level))) - carry(e, level)
            if (completed <= count(e.start, level)) {
                // An old retained-only unit has no new study source. Its hierarchy still has stable child IDs.
                if (level == 0) {
                    val previous = epochs.getOrNull(index - 1) ?: return 0
                    return boundary(chart, 0, advance(previous, e.startSecond).cells)
                }
                return input(e, level) - carry(e, level) - Math.multiplyExact(count(e.start, level) - completed, ratio(e.rules, level))
            }
        }
        val e = epochs.last()
        return Math.addExact(input(e, level), Math.multiplyExact(completed - count(e.start, level), ratio(e.rules, level))) - carry(e, level)
    }

    fun planet(chart: StarChartProgress, index: Long): ChartPlanetSummary {
        val t = tally(chart); val start = boundary(chart, 1, index); val end = boundary(chart, 1, index + 1)
        val active = index == t.planets
        return ChartPlanetSummary(index, start, end, (t.cells - start).coerceIn(0, end - start),
            (end - start).toInt(), active, if (active) t.cellSeconds.toFloat() / chart.rules.cellSeconds else 0f,
            boundary(chart, 0, start), boundary(chart, 0, end))
    }
    private fun group(chart: StarChartProgress, index: Long, level: Int): ChartGroupSummary {
        val start = boundary(chart, level, index); val end = boundary(chart, level, index + 1)
        return ChartGroupSummary(index, start, end, (count(tally(chart), level - 1) - start).coerceIn(0, end - start), (end - start).toInt())
    }
    fun system(chart: StarChartProgress, index: Long) = group(chart, index, 2)
    fun sector(chart: StarChartProgress, index: Long) = group(chart, index, 3)
    fun planetIndexForCell(chart: StarChartProgress, cellIndex: Long): Long {
        require(cellIndex >= 0)
        var low = 0L; var high = maxOf(chart.completedPlanets, cellIndex)
        while (low < high) {
            val mid = low + (high - low) / 2
            if (boundary(chart, 1, mid + 1) > cellIndex) high = mid else low = mid + 1
        }
        return low
    }

    /** Attribution uses real second boundaries across all configuration epochs, never current-rate division. */
    fun cellsCompletedBetween(chart: StarChartProgress, startSecond: Long, endSecond: Long): Long {
        require(startSecond in 0..endSecond && endSecond <= chart.totalSurveySeconds)
        fun completedAt(second: Long): Long {
            var low = 0L; var high = chart.completedCells
            while (low < high) {
                val mid = low + (high - low + 1) / 2
                if (boundary(chart, 0, mid) <= second) low = mid else high = mid - 1
            }
            return low
        }
        return completedAt(endSecond) - completedAt(startSecond)
    }

    fun validate(chart: StarChartProgress) {
        chart.rules.validate()
        require(chart.totalSurveySeconds >= 0 && chart.retainedCompletedCells >= 0) { "INVALID_CHART_PROGRESS" }
        val epochs = chart.ruleEpochs
        require(epochs.isEmpty() || epochs.last().rules == chart.rules) { "CHART_RULE_SNAPSHOT_MISMATCH" }
        epochs.forEachIndexed { i, epoch ->
            epoch.rules.validate()
            require(epoch.startSecond in 0..chart.totalSurveySeconds && (i == 0 || epoch.startSecond >= epochs[i - 1].startSecond)) { "INVALID_CHART_EPOCH" }
            val a = epoch.start
            require(listOf(a.cells, a.planets, a.systems, a.sectors, a.cellSeconds, a.planetCells, a.systemPlanets, a.sectorSystems).all { it >= 0 }) { "INVALID_CHART_CARRY" }
            if (i > 0 && epoch.rules.version != epochs[i - 1].rules.version)
                require(epoch.rules.version > epochs[i - 1].rules.version && epoch.start == advance(epochs[i - 1], epoch.startSecond)) { "CHART_EPOCH_DISCONTINUITY" }
        }
        tally(chart)
    }
}
