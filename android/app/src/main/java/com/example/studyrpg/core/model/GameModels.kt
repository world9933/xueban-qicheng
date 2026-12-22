package com.example.studyrpg.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable enum class WorldEnvironment { PREVIEW, REAL, SIMULATION, DEMO }
@Serializable enum class ClockQuality { SYNCED, ESTIMATED, UNKNOWN }
@Serializable enum class LockMode { LOCKBOX, UNLOCKED }
@Serializable enum class SessionEndReason { TARGET_REACHED, EARLY_END, PAUSE_LIMIT, DRAWER_OPENED, POWER_LOSS, STORAGE_ERROR }
@Serializable enum class DeviceSessionPhase { IDLE, PREPARING, WAIT_DRAWER, LOCKING, FOCUSING, PAUSED, SETTLING, RESULT, REST, RECOVERY, ERROR }
@Serializable data class FocusSegment(
    val segmentId: String, val sequence: Int, val effectiveSeconds: Long,
    val startedAtUtc: Long? = null, val endedAtUtc: Long? = null,
    val localDate: String? = null, val monotonicStartMillis: Long = 0,
    val verifiedLockSeconds: Long = 0, val lockVerified: Boolean = false,
    val verificationSource: String = "UNKNOWN"
)
@Serializable data class FocusSession(
    val sessionId: String, val deviceId: String, val worldId: String,
    val occurrenceId: String? = null, val taskId: String? = null,
    val taskTitle: String = "自由专注", val taskPath: List<String> = emptyList(),
    val listName: String? = null, val taskRevision: Long = 0,
    val plannedSeconds: Long, val effectiveSeconds: Long = 0,
    val committedEffectiveSeconds: Long = 0, val lockMode: LockMode = LockMode.LOCKBOX,
    val lockFlowEligible: Boolean = false, val endReason: SessionEndReason? = null,
    val rulesVersion: Int = 1, val timezone: String = "Asia/Shanghai",
    val clockQuality: ClockQuality = ClockQuality.UNKNOWN,
    val segments: List<FocusSegment> = emptyList(), val baseStardust: Long = 0,
    val lockBonusStardust: Long = 0, val settled: Boolean = false,
    val verifiedLockSeconds: Long = 0, val committedVerifiedLockSeconds: Long = 0,
    val projectId: String? = null, val companionId: String? = null,
    val lockRequested: Boolean = false, val currentSegmentMode: LockMode = LockMode.UNLOCKED,
    val verificationSource: String = "UNKNOWN",
    val voyageGoalId: String? = null,
    val initialLockRemainderSeconds: Long = 0
)
@Serializable data class PlantPlot(val plotId: String, val plantId: String = "light_sprout", val progressSeconds: Long = 0, val nextPlantId: String? = null, val harvests: Long = 0)
@Serializable data class ActiveProject(val targetId: String, val progressSeconds: Long = 0)
@Serializable data class InventoryItem(val instanceId: String, val itemId: String, val obtainedEventId: String)
@Serializable data class Placement(val instanceId: String, val gridX: Int, val gridY: Int, val rotation: Int = 0)
@Serializable data class AchievementState(val achievementId: String, val progress: Long, val unlockedEventId: String? = null)
@Serializable data class CompletionAward(val occurrenceId: String, val completionVersion: Long, val sourceDate: String, val eventId: String)
@Serializable data class CommandReceipt(val commandSeq: Long, val commandId: String, val payloadDigest: String, val result: CommandResult)
@Serializable data class WorldSnapshot(
    val worldId: String, val deviceId: String, val controllerId: String,
    val worldEpoch: Long = 1, val revision: Long = 0, val lastEventSeq: Long = 0,
    val environment: WorldEnvironment = WorldEnvironment.REAL,
    val rulesVersion: Int = 1, val contentVersion: Int = 1, val timezone: String = "Asia/Shanghai",
    val totalEffectiveSeconds: Long = 0, val stardust: Long = 0, val materials: Long = 0,
    val baseRemainderSeconds: Long = 0, val lockRemainderSeconds: Long = 0,
    val buildings: Map<String, Int> = mapOf("habitat" to 1),
    val plants: List<PlantPlot> = listOf(PlantPlot("plot-1")),
    val build: ActiveProject? = null, val craft: ActiveProject? = null,
    val inventory: List<InventoryItem> = emptyList(), val placements: List<Placement> = emptyList(),
    val layoutVersion: Long = 0, val partnerName: String = "芽芽", val partnerOutfit: String? = null,
    val partnerStage: Int = 0, val collection: Set<String> = emptySet(),
    val achievements: List<AchievementState> = emptyList(), val completionAwards: List<CompletionAward> = emptyList(),
    val completedOccurrences: Set<String> = emptySet(), val sessions: List<FocusSession> = emptyList(),
    val dailyEffectiveSeconds: Map<String, Long> = emptyMap(), val unknownDateSeconds: Long = 0,
    val harvestCount: Long = 0, val buildCount: Long = 0, val craftCount: Long = 0,
    val commandHighWater: Long = 0, val commandReceipts: List<CommandReceipt> = emptyList()
)
@Serializable enum class WorldCommandKind { START_BUILD, SET_NEXT_PLANT, START_CRAFT, BUY_DECOR, APPLY_LAYOUT, EQUIP_PARTNER, RENAME_PARTNER, CLAIM_TASK_COMPLETION }
@Serializable data class WorldCommand(
    val commandId: String, val commandSeq: Long, val controllerId: String,
    val worldId: String, val worldEpoch: Long = 1, val expectedRevision: Long,
    val rulesVersion: Int = 1, val kind: WorldCommandKind,
    val targetId: String? = null, val plotId: String? = null,
    val placements: List<Placement> = emptyList(), val partnerName: String? = null,
    val occurrenceId: String? = null, val completionVersion: Long = 0,
    val isLeaf: Boolean = true, val sourceDate: String? = null
)
@Serializable enum class CommandStatus { APPLIED, REJECTED, DUPLICATE }
@Serializable data class CommandResult(val commandSeq: Long, val status: CommandStatus, val code: String, val worldRevision: Long, val eventSeq: Long, val message: String = "")
@Serializable data class DeviceEvent(
    val eventId: String, val eventSeq: Long, val worldId: String, val worldEpoch: Long,
    val worldRevision: Long, val kind: String, val sessionId: String? = null,
    val occurredAt: Long? = null, val clockQuality: ClockQuality = ClockQuality.UNKNOWN,
    val rulesVersion: Int = 1, val payload: JsonObject
)
data class WorldTransition(val world: WorldSnapshot, val event: DeviceEvent?)
data class CommandExecution(val world: WorldSnapshot, val result: CommandResult, val event: DeviceEvent? = null)
@Serializable data class SessionUpdate(val eventId: String, val eventSeq: Long, val session: FocusSession, val final: Boolean = false, val occurredAt: Long? = null)
