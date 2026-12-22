package com.example.studyrpg.expedition.core

/** One accepted cumulative checkpoint creates all learning-derived progress together. */
object V5FocusAccounting {
    const val UNITS_PER_ENERGY = 120L
    fun credit(snapshot: ExpeditionSnapshot, cp: FocusCheckpoint): ExpeditionSnapshot {
        val v = requireNotNull(snapshot.v5)
        require(cp.sessionId.isNotBlank() && cp.committedEffectiveSeconds >= 0 && cp.cumulativeVerifiedLockSeconds in 0..cp.committedEffectiveSeconds) { "INVALID_CHECKPOINT" }
        require(cp.rewardRulesVersion in setOf(2, 4, 5, 6)) { "UNSUPPORTED_REWARD_RULES" }
        val old = v.study.watermarks[cp.sessionId]
        val source = v.study.sources[cp.sessionId] ?: cp.source()
        require(source == cp.source()) { "SESSION_SOURCE_CHANGED" }
        if (old == null && cp.committedEffectiveSeconds == 0L) return snapshot
        if (old != null && cp.committedEffectiveSeconds <= old.effectiveSeconds) {
            require(cp.cumulativeVerifiedLockSeconds <= old.verifiedLockSeconds) { "LOCK_PROOF_RETROACTIVE" }
            return snapshot
        }
        require(old == null || old.rewardRulesVersion == cp.rewardRulesVersion || (old.rewardRulesVersion == 0 && cp.rewardRulesVersion < 5)) { "SESSION_RULES_CHANGED" }
        val delta = cp.committedEffectiveSeconds - (old?.effectiveSeconds ?: 0)
        val locked = cp.cumulativeVerifiedLockSeconds - (old?.verifiedLockSeconds ?: 0)
        require(locked in 0..delta && (cp.rewardRulesVersion >= 5 || locked == 0L)) { "INVALID_LOCK_DELTA" }
        val actual = Math.addExact(v.study.totalEffectiveSeconds, delta)
        val units = Math.addExact(Math.multiplyExact(delta, 2), locked)
        val lastLot = v.energy.lots.lastOrNull()
        val mergeLot = snapshot.v6 != null && lastLot != null && lastLot.source == source && lastLot.order == v.energy.nextOrder - 1 && v.energy.allocations.none { it.lotId == lastLot.id }
        val lots = if (mergeLot) v.energy.lots.dropLast(1) + lastLot!!.copy(units = Math.addExact(lastLot.units, units))
            else v.energy.lots + EnergyLot("${cp.sessionId}:${cp.committedEffectiveSeconds}", source, units, v.energy.nextOrder)
        val ledger = v.energy.copy(totalCreditedUnits = Math.addExact(v.energy.totalCreditedUnits, units),
            lots = lots, nextOrder = if (mergeLot) v.energy.nextOrder else v.energy.nextOrder + 1)
        val datedDeltas = cp.effectiveDateSeconds.mapValues { (day, amount) ->
            require(day.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) && amount >= (old?.effectiveDateSeconds?.get(day) ?: 0)) { "INVALID_DATE_CHECKPOINT" }
            amount - (old?.effectiveDateSeconds?.get(day) ?: 0)
        }.filterValues { it > 0 }
        require(datedDeltas.values.sum() <= delta && (old?.effectiveDateSeconds?.keys.orEmpty() - cp.effectiveDateSeconds.keys).isEmpty()) { "INVALID_DATE_DELTA" }
        var cursor = v.study.totalEffectiveSeconds
        val contributions = datedDeltas.toSortedMap().map { (date, amount) -> ChartContribution("${cp.sessionId}:${cp.committedEffectiveSeconds}:$date", source, cursor, cursor + amount, date).also { cursor += amount } }.toMutableList()
        if (cursor < actual) contributions += ChartContribution("${cp.sessionId}:${cp.committedEffectiveSeconds}:undated", source, cursor, actual)
        val rawChart = StarChartAccounting.credit(v.chart, delta, contributions)
        val compact = v.chart.contributions.toMutableList()
        if (snapshot.v6 != null) contributions.forEach { entry ->
            val last = compact.lastOrNull()
            if (last != null && last.source == entry.source && last.localDate == entry.localDate && last.endSecond == entry.startSecond)
                compact[compact.lastIndex] = last.copy(endSecond = entry.endSecond)
            else compact += entry
        }
        val chart = if (snapshot.v6 != null) rawChart.copy(contributions = compact) else rawChart
        val companion = source.companionId?.let { v.companions[it] }
        val companions = if (companion == null) v.companions else v.companions + (companion.id to companion.copy(
            collaborationSeconds = Math.addExact(companion.collaborationSeconds, delta), sources = companion.sources + (cp.sessionId to Math.addExact(companion.sources[cp.sessionId] ?: 0, delta))))
        val lockTotal = Math.addExact(v.lockResources.totalVerifiedSeconds, locked)
        val study = v.study.copy(totalEffectiveSeconds = actual, totalVerifiedLockSeconds = Math.addExact(v.study.totalVerifiedLockSeconds, locked),
            sources = v.study.sources + (cp.sessionId to source), watermarks = v.study.watermarks + (cp.sessionId to StudyWatermark(cp.committedEffectiveSeconds, cp.cumulativeVerifiedLockSeconds, cp.rewardRulesVersion, cp.effectiveDateSeconds)))
        val plants = snapshot.base.plantSlots.map { plant -> plant.copy(growthSeconds = minOf(V4Content.plants.single { it.id == plant.plantId }.requiredSeconds, Math.addExact(plant.growthSeconds, delta))) }
        val credited = snapshot.copy(base = snapshot.base.copy(plantSlots = plants), v5 = v.copy(study = study, energy = ledger, chart = chart, companions = companions,
            lockResources = v.lockResources.copy(totalVerifiedSeconds = lockTotal, minted = lockTotal / 1500),
            projectStudySeconds = source.projectId?.let { v.projectStudySeconds + (it to Math.addExact(v.projectStudySeconds[it] ?: 0, delta)) } ?: v.projectStudySeconds))
        return (if (snapshot.v6 != null) V6Engine.credit(snapshot, credited, cp) else credited).also(::validate)
    }
    fun spend(ledger: EnergyLedger, target: String, units: Long): EnergyLedger {
        require(units >= 0 && ledger.balanceUnits >= units) { "ENERGY_LOW" }
        var remaining = units
        val entries = mutableListOf<EnergyAllocation>()
        val lots = ledger.lots.sortedBy { it.order }.mapNotNull { lot ->
            val used = minOf(lot.units, remaining); remaining -= used
            if (used > 0) entries += EnergyAllocation("$target:${lot.id}:${ledger.allocations.size + entries.size}", target, lot.source, used, lot.id, lot.order)
            lot.copy(units = lot.units - used).takeIf { it.units > 0 }
        }
        return ledger.copy(lots = lots, allocations = ledger.allocations + entries)
    }
    fun refund(ledger: EnergyLedger, target: String): EnergyLedger {
        val refunded = ledger.allocations.mapNotNull { it.refundOf }.toSet()
        val eligible = ledger.allocations.filter { it.targetId == target && it.units > 0 && it.id !in refunded }
        val lots = ledger.lots.toMutableList()
        eligible.forEach { e -> val index = lots.indexOfFirst { it.id == e.lotId }; if (index < 0) lots += EnergyLot(e.lotId, e.source, e.units, e.lotOrder) else lots[index] = lots[index].copy(units = Math.addExact(lots[index].units, e.units)) }
        return ledger.copy(lots = lots.sortedBy { it.order }, allocations = ledger.allocations + eligible.map { it.copy(id = "refund:${it.id}", units = -it.units, refundOf = it.id) })
    }
    fun validate(snapshot: ExpeditionSnapshot) {
        val v = snapshot.v5 ?: return
        require(v.study.totalEffectiveSeconds == v.study.watermarks.values.sumOf { it.effectiveSeconds }) { "STUDY_IMBALANCE" }
        require(v.study.totalVerifiedLockSeconds == v.study.watermarks.values.sumOf { it.verifiedLockSeconds }) { "LOCK_STUDY_IMBALANCE" }
        require(v.energy.lots.all { it.units > 0 } && v.energy.netSpentUnits >= 0 && v.energy.totalCreditedUnits == Math.addExact(v.energy.balanceUnits, v.energy.netSpentUnits)) { "ENERGY_IMBALANCE" }
        require(v.lockResources.balance >= 0 && v.lockResources.minted == v.lockResources.totalVerifiedSeconds / 1500 && v.lockResources.totalVerifiedSeconds == v.study.totalVerifiedLockSeconds) { "CRYSTAL_IMBALANCE" }
        require(v.chart.totalSurveySeconds == v.study.totalEffectiveSeconds) { "CHART_IMBALANCE" }
        StarChartAccounting.validate(v.chart)
        require(v.lockResources.encounterMinted >= 0) { "NEGATIVE_ENCOUNTER_CRYSTALS" }
        V6Engine.validate(snapshot)
    }
}
