package com.example.studyrpg.expedition.core

import kotlinx.serialization.Serializable

data class V6VoyageCost(val energy: Int = 0, val crystals: Int = 0) {
    val label: String get() = if (energy == 0 && crystals == 0) "免费" else buildList {
        if (energy > 0) add("$energy 航能")
        if (crystals > 0) add("$crystals 核晶")
    }.joinToString("＋")
}

enum class V6ObjectiveKind { SCAN, REPAIR, POWER, TOW, SAMPLE, ESCORT, EVENT }
data class V6Objective(val id: String, val title: String, val instruction: String, val kind: V6ObjectiveKind,
    val x: Int, val y: Int, val result: String, val eventId: String? = null, val optional: Boolean = false)
data class V6RouteDefinition(val id: String, val title: String, val subtitle: String,
    val firstCost: V6VoyageCost, val revisitCost: V6VoyageCost, val requiredChapter: Int = 0,
    val requiredGoal: String? = null, val deepSpace: Boolean = false, val repeatable: Boolean = false,
    val chapter: Int? = null, val color: Long = 0xFF86E8CD, val introduction: String,
    val objectives: List<V6Objective>, val rewards: Set<String>, val outcome: String,
    val destination: String, val estimatedMinutes: String = "8–12 分钟")
data class V6EventOption(val title: String, val outcome: String, val requiredModule: String? = null,
    val requiredCompanion: String? = null, val materials: Int = 0, val samples: Int = 0, val flag: String = "")
data class V6EventTemplate(val id: String, val category: String, val title: String, val story: String,
    val options: List<V6EventOption>)
data class V6ModuleDefinition(val id: String, val title: String, val effect: String)
data class V6RouteChoice(val title: String, val description: String, val risk: String)
data class V6AdventureSegment(val title:String,val story:String,val objectives:List<V6Objective>)

@Serializable enum class V6VoyagePhase { ROUTE_SELECT, DRIVING, EVENT, PAUSED, COMPLETE, ABANDONED }
@Serializable data class V6VoyageState(
    val id: String, val routeId: String, val seed: Long = 0, val contentVersion: Int = 6,
    val phase: V6VoyagePhase = V6VoyagePhase.ROUTE_SELECT,
    val pausedFrom: V6VoyagePhase = V6VoyagePhase.DRIVING,
    val routeChoice: Int = 0, val layout: Int = 0, val segment:Int = 0,
    val x: Int = 20, val y: Int = 120, val heading: Int = 0,
    val steps: Int = 0, val impacts: Int = 0, val shieldUsed: Boolean = false,
    val scanned: Set<String> = emptySet(), val completed: Set<String> = emptySet(),
    val work: Map<String, Int> = emptyMap(), val towingId: String? = null,
    val modules: Set<String> = emptySet(), val companions: Set<String> = emptySet(), val hullLevel: Int = 1,
    val completedBefore: Boolean = false, val inheritedFlags: Set<String> = emptySet(),
    val flags: Set<String> = emptySet(), val logs: List<String> = emptyList(),
    val eventHistory: List<String> = emptyList(), val activeEventId: String? = null,
    val activeObjectiveId: String? = null, val activeOperationId:String? = null, val operationErrors:Int = 0,
    val eventSelection: Int = 0,
    val materials: Int = 0, val samples: Int = 0,
    val message: String = "选择航路，查看目标与已知风险。",
)

sealed interface V6AdventureInput {
    data class ChooseRoute(val index: Int) : V6AdventureInput
    data class Move(val dx: Int, val dy: Int) : V6AdventureInput
    data object Scan : V6AdventureInput
    data object Interact : V6AdventureInput
    data object Tow : V6AdventureInput
    data object Dock : V6AdventureInput
    data class ChooseEvent(val index: Int) : V6AdventureInput
    data object Pause : V6AdventureInput
    data object Resume : V6AdventureInput
    data object Abandon : V6AdventureInput
}

data class V6VoyageResult(val voyageId: String, val routeId: String, val title: String, val summary: String,
    val fixedRewards: Set<String>, val persistentFlags: Set<String>, val logs: List<String>,
    val materials: Int, val samples: Int, val destination: String, val firstCompletion: Boolean)
data class V6Hazard(val x: Int, val y: Int, val radius: Int = 9, val kind: String = "debris")
