package com.example.studyrpg.expedition.core

import kotlinx.serialization.Serializable

@Serializable data class V6Transaction(val id: String, val kind: String, val energyUnits: Long = 0,
    val crystals: Long = 0, val sourceId: String, val atMillis: Long)
@Serializable data class V6Encounter(val slot: Long, val kind: String, val sessionId: String,
    val progress: Int = 0, val claimed: Boolean = false, val atMillis: Long = 0)
@Serializable data class V6ReturnRecord(val voyageId: String, val routeId: String, val atMillis: Long, val summary: String, val logs: List<String>, val materials: Int, val samples: Int)
@Serializable data class V6Display(val id: String, val routeId: String, val atMillis: Long, val block: Int)
@Serializable data class V6BaseJob(val id: String, val buildingId: String, val targetLevel: Int,
    val startMillis: Long, val durationMillis: Long, val completed: Boolean = false, val unveiled: Boolean = false) {
    fun stage(now: Long) = if (completed) 4 else ((now - startMillis).coerceAtLeast(0) * 4 / durationMillis.coerceAtLeast(1)).toInt().coerceIn(0, 3)
}
@Serializable data class V6State(val version: Int = 6, val migratedAt: Long = 0,
    val universe: V6UniverseState = V6UniverseState(), val legacyChart: StarChartProgress? = null, val voyage: V6VoyageState? = null,
    val licenses: Set<String> = emptySet(), val completedRoutes: Set<String> = emptySet(),
    val routeFlags: Map<String, Set<String>> = emptyMap(), val routeVisits: Map<String, Int> = emptyMap(),
    val ownedModules: Set<String> = setOf("scanner"), val installedModules: Set<String> = setOf("scanner"),
    val companions: Set<String> = emptySet(), val hullLevel: Int = 1,
    val displays: List<V6Display> = emptyList(), val jobs: List<V6BaseJob> = emptyList(),
    val buildings: Map<String, Int> = mapOf("habitat" to 1), val ordinarySeconds: Long = 0,
    val encounters: List<V6Encounter> = emptyList(), val goals: Map<String, Long> = emptyMap(),
    val selectedGoalId: String? = "beacon_calibration", val transactions: List<V6Transaction> = emptyList(),
    val settledVoyages: Set<String> = emptySet(), val returns: List<V6ReturnRecord> = emptyList(), val samples: Int = 0, val recentReturn: String? = null)

data class V6GoalDefinition(val id: String, val name: String, val seconds: Long, val lockOnly: Boolean, val result: String)
object V6Rules {
    const val VERSION = 6
    const val ENCOUNTER_SLOT_SECONDS = 1500L
    const val CRYSTAL_ENERGY = 15L
    val goals = listOf(
        V6GoalDefinition("beacon_calibration", "航标校准", 1500, false, "揭示第一条专属支线"),
        V6GoalDefinition("sample_restoration", "样本复原", 3600, false, "揭示生态支线与样本舱线索"),
        V6GoalDefinition("signal_analysis", "信号解析", 5400, false, "揭示译码设备支线"),
        V6GoalDefinition("deep_echo", "深空回声", 9000, true, "揭示栖栖的救援线"))
    val moduleNames = linkedMapOf("scanner" to "广域扫描", "tractor" to "牵引组件", "stabilizer" to "姿态稳定器",
        "shield" to "防护罩", "sample_bay" to "样本舱", "decoder" to "信号译码器")
    val companionNames = linkedMapOf("yaya" to "芽芽", "maoding" to "铆钉", "qiqi" to "栖栖",
        "maintenance" to "维修伙伴", "lingling" to "零零", "lanlan" to "澜澜")
    val buildingNames = linkedMapOf("habitat" to "伙伴居所", "workshop" to "工坊", "greenhouse" to "温室",
        "dock" to "码头", "signal" to "导航中继", "shipyard" to "船坞", "water" to "生态池", "museum" to "航路陈列馆")
    fun unlockedBlocks(v: V6State) = (4 + (1..6).count { "ch$it" in v.completedRoutes } + listOf("side5", "side6").count { it in v.completedRoutes }).coerceAtMost(12)
    fun goalReady(v: V6State, id: String) = goals.firstOrNull { it.id == id }?.let { (v.goals[id] ?: 0) >= it.seconds } ?: false
}
