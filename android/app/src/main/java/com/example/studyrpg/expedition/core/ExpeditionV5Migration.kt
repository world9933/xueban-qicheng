package com.example.studyrpg.expedition.core

object ExpeditionV5Migration {
    const val RULES = 5
    const val CONTENT = 3
    const val SCHEMA = 3
    const val ASSETS = 5
    fun toV5(input: ExpeditionSnapshot, chartRules: StarChartRules = V5Content.starChartRules): ExpeditionSnapshot {
        if (input.v6 != null) return input.also(V5FocusAccounting::validate)
        chartRules.validate()
        if (input.rulesVersion == RULES && input.v5 != null) {
            V5FocusAccounting.validate(input)
            if (chartRules == input.v5.chart.rules || chartRules.version < input.v5.chart.rules.version) return input
            val chart = StarChartAccounting.reconfigure(input.v5.chart, chartRules)
            return input.copy(v5 = input.v5.copy(chart = chart), revision = Math.addExact(input.revision, 1),
                eventSeq = Math.addExact(input.eventSeq, 1)).also(V5FocusAccounting::validate)
        }
        val s = if (input.rulesVersion == 2) ExpeditionMigration.toV4(input) else input
        require(s.rulesVersion == 4 && s.contentVersion == 2 && s.snapshotSchemaVersion == 2) { "UNSUPPORTED_MIGRATION" }
        FocusAccounting.validate(s.focus)
        val study = StudyLedger(s.focus.totalCreditedSeconds, watermarks = s.focus.watermarks.mapValues { StudyWatermark(it.value, rewardRulesVersion = 0) }, sources = s.focus.sources)
        val energy = EnergyLedger(Math.multiplyExact(s.focus.totalCreditedSeconds, 2), s.focus.reserve.map { EnergyLot(it.id, it.source, Math.multiplyExact(it.seconds, 2), it.order) },
            s.focus.allocations.map { EnergyAllocation(it.id, it.runId, it.source, Math.multiplyExact(it.seconds, 2), it.lotId, it.lotOrder, it.refundOf) }, s.focus.nextLotOrder)
        var cursor = 0L
        val contributions = s.focus.watermarks.entries.sortedBy { it.key }.map { (id, seconds) ->
            ChartContribution("legacy:$id", requireNotNull(s.focus.sources[id]), cursor, cursor + seconds).also { cursor += seconds }
        }
        val buildings = s.base.facilities.filter { it in setOf("workshop", "greenhouse", "signal") }.associateWith { 1 }.toMutableMap()
        if ("workshop_lights" in s.base.facilities) buildings["base_lights"] = 1
        if (s.base.companions.isNotEmpty()) buildings["companions"] = 1
        if (s.regionAccess.any { it >= 3 }) buildings["warp"] = 1 // Existing navigation rights are grandfathered, never charged again.
        val v = V5State(study = study, energy = energy, chart = StarChartProgress(s.focus.totalCreditedSeconds,
            contributions = contributions, legacyDiscoveryCutoffCell = s.focus.totalCreditedSeconds / StarChartRules().cellSeconds), buildings = buildings,
            companions = s.base.companions.associateWith { CompanionProgress(it) }, unlockedBuilds = buildings.keys + "base_lights" + if (2 in s.completedExpeditions) setOf("warp") else emptySet(),
            visitedRegions = s.regionAccess + s.completedExpeditions + s.history.map { it.expeditionId } + listOfNotNull(s.active?.expeditionId))
        return s.copy(rulesVersion = RULES, contentVersion = CONTENT, snapshotSchemaVersion = SCHEMA, assetVersion = ASSETS,
            revision = Math.addExact(s.revision, 1), eventSeq = Math.addExact(s.eventSeq, 1), v5 = v,
            message = "旧学习已成为历史航迹，余额与现场完整保留；新盒锁奖励只从经过验证的新学习开始。").also(V5FocusAccounting::validate)
            .let { if (chartRules == it.v5!!.chart.rules) it else toV5(it, chartRules) }
    }
}
