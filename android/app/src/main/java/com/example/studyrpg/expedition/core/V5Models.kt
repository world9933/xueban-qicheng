package com.example.studyrpg.expedition.core

import kotlinx.serialization.Serializable

@Serializable data class StudyWatermark(val effectiveSeconds: Long = 0, val verifiedLockSeconds: Long = 0, val rewardRulesVersion: Int = 5,
    val effectiveDateSeconds: Map<String, Long> = emptyMap())
@Serializable data class StudyLedger(val totalEffectiveSeconds: Long = 0, val totalVerifiedLockSeconds: Long = 0,
    val watermarks: Map<String, StudyWatermark> = emptyMap(), val sources: Map<String, FocusSource> = emptyMap())
@Serializable data class EnergyLot(val id: String, val source: FocusSource, val units: Long, val order: Long)
@Serializable data class EnergyAllocation(val id: String, val targetId: String, val source: FocusSource, val units: Long,
    val lotId: String, val lotOrder: Long, val refundOf: String? = null)
@Serializable data class EnergyLedger(val totalCreditedUnits: Long = 0, val lots: List<EnergyLot> = emptyList(),
    val allocations: List<EnergyAllocation> = emptyList(), val nextOrder: Long = 0) {
    val balanceUnits get() = lots.sumOf { it.units }
    val netSpentUnits get() = allocations.sumOf { it.units }
}
@Serializable data class LockSpend(val id: String, val targetId: String, val quantity: Long)
@Serializable data class LockResourceLedger(val totalVerifiedSeconds: Long = 0, val minted: Long = 0, val spent: List<LockSpend> = emptyList(), val encounterMinted: Long = 0) {
    val balance get() = minted + encounterMinted - spent.sumOf { it.quantity }
    val remainderSeconds get() = totalVerifiedSeconds % 1500
}
@Serializable data class ChartContribution(val id: String, val source: FocusSource, val startSecond: Long, val endSecond: Long, val localDate: String? = null)
@Serializable data class DiscoveryEvent(val id: String, val cell: Long, val questId: String, val acknowledged: Boolean = false)
@Serializable data class StarChartProgress(val totalSurveySeconds: Long = 0, val retainedCompletedCells: Long = 0,
    val contributions: List<ChartContribution> = emptyList(), val discoveries: Map<String, DiscoveryEvent> = emptyMap(),
    val legacyDiscoveryCutoffCell: Long = 0, val chartVersion: Int = 1,
    val rules: StarChartRules = StarChartRules(), val ruleEpochs: List<StarChartEpoch> = emptyList()) {
    val completedCells get() = StarChartAccounting.tally(this).cells
    val liveCellSeconds get() = StarChartAccounting.tally(this).cellSeconds
    val completedPlanets get() = StarChartAccounting.tally(this).planets
    val completedSystems get() = StarChartAccounting.tally(this).systems
    val completedSectors get() = StarChartAccounting.tally(this).sectors
}
@Serializable data class BuildJob(val id: String, val buildingId: String, val targetLevel: Int, val durationMillis: Long,
    val startedAtUtcMillis: Long, val deadlineUtcMillis: Long, val lastUtcMillis: Long,
    val lastMonotonicMillis: Long = 0, val clockBootId: String? = null, val elapsedMillis: Long = 0,
    val supplyUsed: Boolean = false, val completed: Boolean = false, val tutorial: Boolean = false,
    val paidMaterials: Materials = Materials(), val paidCrystals: Long = 0, val paidPlants: Map<String, Int> = emptyMap()) {
    val remainingMillis get() = (durationMillis - elapsedMillis).coerceAtLeast(0)
    val constructionStage get() = if (completed) 4 else ((elapsedMillis * 4) / durationMillis.coerceAtLeast(1)).toInt().coerceIn(0, 3)
}
@Serializable data class CompanionProgress(val id: String, val collaborationSeconds: Long = 0, val stage: Int = 0,
    val sources: Map<String, Long> = emptyMap())
@Serializable data class V5State(val study: StudyLedger = StudyLedger(), val energy: EnergyLedger = EnergyLedger(),
    val lockResources: LockResourceLedger = LockResourceLedger(), val chart: StarChartProgress = StarChartProgress(),
    val buildings: Map<String, Int> = emptyMap(), val buildJobs: List<BuildJob> = emptyList(), val unveilingSeen: Set<String> = emptySet(),
    val companions: Map<String, CompanionProgress> = emptyMap(), val selectedProjectId: String? = "workshop",
    val selectedCompanionId: String = "yaya", val ownedTools: Set<String> = emptySet(), val equippedTool: String? = null,
    val sideQuestClaims: Set<String> = emptySet(), val unlockedBuilds: Set<String> = setOf("base_lights"),
    val engineeringSupplies: Int = 0, val validCommissionIds: Set<String> = emptySet(), val commissionSupplyClaims: Int = 0,
    val projectStudySeconds: Map<String, Long> = emptyMap(), val visitedRegions: Set<Int> = emptySet())

data class V5Cost(val materials: Materials = Materials(), val crystals: Long = 0, val plants: Map<String, Int> = emptyMap())
data class BuildingDefinition(val id: String, val name: String, val initialSeconds: Long, val upgradeSeconds: Long,
    val initialCost: V5Cost, val upgradeCost: V5Cost, val function: String)
data class CompanionDefinition(val id: String, val name: String, val food: String, val description: String)
data class SideQuestDefinition(val id: String, val title: String, val discoveryCell: Long, val regionId: Int,
    val site: Char, val objective: String, val reward: String, val boxed: Boolean = false)
data class V5ToolDefinition(val id: String, val name: String, val description: String)
data class ChartNodeSummary(val regionId: Int?, val title: String, val surveyed: Boolean, val visited: Boolean,
    val completed: Boolean, val access: ActionAvailability, val planetIndex: Long = 0, val cellStart: Long = 0)
