package com.example.studyrpg.expedition.core

import kotlinx.serialization.Serializable

@Serializable data class GridPoint(val x: Int, val y: Int)
@Serializable enum class Direction { NORTH, EAST, SOUTH, WEST }
@Serializable enum class Equipment { RACK, SEARCHLIGHT, NAMEPLATE }
@Serializable enum class ExpeditionScene { INTRO, TUTORIAL, BASE, MAP, INSPECT, WIRING, PAUSE, ENDING }
@Serializable enum class BaseMenu { MAIN, EXPEDITION, WORKSHOP, ARCHIVE, GREENHOUSE, COMPANIONS, COMMISSIONS }
@Serializable enum class ExpeditionStatus { PREPARING, READY, EXPLORING, REPAIRED, COMPLETED }
@Serializable enum class ExpeditionFocusState { IDLE, FOCUSING, PAUSED, RECOVERY, RESULT, REST }
@Serializable enum class GameButton { K1, K2, K3 }
@Serializable enum class ButtonPhase { DOWN, UP, TICK }
@Serializable data class Materials(val alloy: Int = 0, val wire: Int = 0, val lens: Int = 0) {
    val units get() = Math.addExact(Math.addExact(alloy, wire), lens)
    operator fun plus(other: Materials) = Materials(Math.addExact(alloy, other.alloy), Math.addExact(wire, other.wire), Math.addExact(lens, other.lens))
    operator fun minus(other: Materials) = Materials(Math.subtractExact(alloy, other.alloy), Math.subtractExact(wire, other.wire), Math.subtractExact(lens, other.lens))
    fun contains(other: Materials) = alloy >= other.alloy && wire >= other.wire && lens >= other.lens
}
@Serializable data class FocusSource(val sessionId: String, val taskId: String? = null, val taskTitle: String = "自由专注", val taskPath: String = "", val listName: String = "", val occurrenceId: String? = null,
    val projectId: String? = null, val companionId: String? = null, val voyageGoalId: String? = null)
@Serializable data class FocusCheckpoint(val sessionId: String, val committedEffectiveSeconds: Long, val taskId: String? = null,
    val taskTitle: String = "自由专注", val taskPath: String = "", val listName: String = "", val occurrenceId: String? = null,
    val cumulativeVerifiedLockSeconds: Long = 0, val projectId: String? = null, val companionId: String? = null,
    val rewardRulesVersion: Int = 5, val effectiveDateSeconds: Map<String, Long> = emptyMap(),
    val voyageGoalId: String? = null, val utcMillis: Long = 0) {
    fun source() = FocusSource(sessionId, taskId, taskTitle, taskPath, listName, occurrenceId, projectId, companionId, voyageGoalId)
}
@Serializable data class FocusLot(val id: String, val source: FocusSource, val seconds: Long, val order: Long)
/** Refund entries have negative seconds and point to the original positive allocation. */
@Serializable data class FocusAllocation(val id: String, val runId: String, val source: FocusSource, val seconds: Long,
    val lotId: String, val lotOrder: Long, val refundOf: String? = null)
@Serializable data class FocusLedger(val totalCreditedSeconds: Long = 0, val reserve: List<FocusLot> = emptyList(),
    val watermarks: Map<String, Long> = emptyMap(), val sources: Map<String, FocusSource> = emptyMap(),
    val allocations: List<FocusAllocation> = emptyList(), val nextLotOrder: Long = 0) {
    val reserveSeconds get() = reserve.sumOf { it.seconds }
    val netAllocatedSeconds get() = allocations.sumOf { it.seconds }
}
@Serializable data class WiringState(val template: String, val orientations: List<Int>, val rotatableCells: List<Int>,
    val selectedIndex: Int = 0, val completed: Boolean = false, val hintLevel: Int = 0, val highlightedCell: Int? = null)
@Serializable data class ExpeditionRun(val runId: String, val expeditionId: Int, val status: ExpeditionStatus,
    val allocatedSeconds: Long = 0, val position: GridPoint = GridPoint(1, 1), val facing: Direction = Direction.EAST,
    val cargo: Materials = Materials(), val collectionsRemaining: Int = 2, val claimedSites: Set<String> = emptySet(),
    val lockedEquipment: Equipment? = null, val wiring: WiringState? = null, val keyPartAcquired: Boolean = false,
    val contentVersion: Int = 1, val kind: RunKind = RunKind.LEGACY, val commissionType: CommissionType? = null,
    val variant: Int = 0, val mechanism: MechanismState = MechanismState(), val v5ToolId: String? = null, val v5CargoBonus: Int = 0)
@Serializable data class VisitState(val expeditionId: Int, val position: GridPoint = GridPoint(1, 1), val facing: Direction = Direction.EAST)
@Serializable data class TutorialState(val step: Int = 0, val position: GridPoint = GridPoint(1, 1), val facing: Direction = Direction.EAST,
    val wiring: WiringState? = null, val completed: Boolean = false, val replay: Boolean = false)
@Serializable data class ButtonHold(val button: GameButton, val downAtMillis: Long, val longTriggered: Boolean = false)
@Serializable data class ButtonInputState(val hold: ButtonHold? = null, val lastMonotonicMillis: Long = 0)
@Serializable data class LocalActionResult(val actionId: String, val localActionSeq: Long, val accepted: Boolean,
    val code: String, val revision: Long, val eventSeq: Long, val message: String = "")
@Serializable data class LocalActionReceipt(val actionId: String, val localActionSeq: Long, val digest: String, val result: LocalActionResult, val digestVersion: Int = 1)
@Serializable data class ExpeditionSnapshot(
    val worldId: String, val deviceId: String, val controllerId: String, val profile: String,
    val worldEpoch: Long = 1, val gameMode: String = "EXPEDITION", val rulesVersion: Int = 2, val contentVersion: Int = 1,
    val snapshotSchemaVersion: Int = 1, val assetVersion: Int = 2, val protocolVersion: String = "1.1",
    val revision: Long = 0, val eventSeq: Long = 0, val chapterId: Int = 1,
    val completedExpeditions: Set<Int> = emptySet(), val milestones: Set<String> = emptySet(),
    val active: ExpeditionRun? = null, val history: List<ExpeditionRun> = emptyList(), val visit: VisitState? = null,
    val inventory: Materials = Materials(), val ownedEquipment: Set<Equipment> = emptySet(), val equipped: Equipment? = null,
    val archives: Set<String> = emptySet(), val chapterSouvenir: Boolean = false,
    val focus: FocusLedger = FocusLedger(), val focusState: ExpeditionFocusState = ExpeditionFocusState.IDLE,
    val scene: ExpeditionScene = ExpeditionScene.INTRO, val menuIndex: Int = 0, val inspectionSite: String? = null,
    val message: String = "芽芽收到一段断续求助信号，先学会驾驶和接线，再出发寻找信号来源。",
    val tutorial: TutorialState = TutorialState(), val input: ButtonInputState = ButtonInputState(),
    val resumeScene: ExpeditionScene = ExpeditionScene.MAP,
    val baseMenu: BaseMenu = BaseMenu.MAIN,
    val lastActionSeq: Long = 0, val receipts: List<LocalActionReceipt> = emptyList(),
    val regionAccess: Set<Int> = emptySet(), val permanentClaims: Set<String> = emptySet(),
    val regionFlags: Map<Int, Set<String>> = emptyMap(), val base: BaseState = BaseState(),
    val selectedExpeditionId: Int? = null, val commissionCounts: Map<CommissionType, Int> = emptyMap(),
    val regionContentVersions: Map<Int, Int> = emptyMap(), val regionMechanisms: Map<Int, MechanismState> = emptyMap(),
    val v5: V5State? = null, val v6: V6State? = null
)
@Serializable enum class ExpeditionActionKind { INPUT, SELECT_EXPEDITION, ENTER_MAP, RETURN_BASE, CANCEL_PREPARATION, COLLECT,
    START_WIRING, ROTATE_WIRE, CRAFT, EQUIP, CREDIT_FOCUS, SET_FOCUS_STATE, TUTORIAL, SKIP_TUTORIAL, VISIT, RESUME, PAUSE, HINT,
    DEVICE_INPUT, SELECT_OPTION, OPEN_REGION, START_COMMISSION, END_COMMISSION, PLANT, HARVEST, USE_ITEM, APPLY_COSMETIC,
    MECHANISM, RESET_MECHANISM, BUILD, ACCELERATE_BUILD, ACK_UNVEILING, SELECT_SUPPORT, SELECT_COMPANION,
    TRAIN_COMPANION, RESOLVE_SIDE_QUEST, UNLOCK_LANDING, EQUIP_TOOL, REMOTE_SCAN, LINK_TRAILER, COMPANION_ASSIST, ADVANCE_TIME, V6_COMMAND }
@Serializable data class ExpeditionAction(val actionId: String, val localActionSeq: Long, val worldId: String,
    val worldEpoch: Long = 1, val kind: ExpeditionActionKind, val expeditionId: Int? = null, val equipment: Equipment? = null,
    val button: GameButton? = null, val buttonPhase: ButtonPhase? = null, val monotonicMillis: Long = 0,
    val checkpoint: FocusCheckpoint? = null, val focusState: ExpeditionFocusState? = null,
    val deviceInput: DeviceInput? = null, val optionId: String? = null, val commissionType: CommissionType? = null,
    val slot: Int? = null, val itemId: String? = null, val targetId: String? = null,
    val utcMillis: Long? = null, val clockBootId: String? = null)
data class ExpeditionReduction(val snapshot: ExpeditionSnapshot, val result: LocalActionResult, val effects: List<String> = emptyList())
data class MenuOption(val id: String, val label: String, val detail: String = "", val enabled: Boolean = true)
