package com.example.studyrpg.expedition.runtime

import kotlinx.serialization.Serializable

@Serializable enum class SlotOccupancy { EMPTY, OCCUPIED, UNKNOWN, FAULT }
@Serializable enum class DrawerPosition { OPEN, CLOSED, UNKNOWN, FAULT }
@Serializable enum class BoltPosition { UNLOCKED, LOCKED, UNKNOWN, FAULT }
@Serializable enum class SensorSource { UNKNOWN, SIMULATED, HARDWARE }
@Serializable enum class LockFlowStage { IDLE, CHECKING_SLOT, WAITING_SLOT, WAITING_DRAWER, LOCKING,
    VERIFIED, PAUSED_UNVERIFIED, UNSUPPORTED, UNKNOWN, FAULT, LOCK_TIMEOUT, UNLOCKING, UNLOCKED, UNLOCK_TIMEOUT }

/** Independent channels. A drawer beam and an actuator command are not occupancy / bolt evidence. */
@Serializable data class LockSensorCapabilities(
    val occupancy: Boolean = false, val drawer: Boolean = false, val boltFeedback: Boolean = false,
    val actuator: Boolean = false, val simulated: Boolean = false,
    val maxSampleAgeMillis: Long = 3_000
) {
    val complete get() = occupancy && drawer && boltFeedback && actuator
    companion object { fun simulation() = LockSensorCapabilities(true, true, true, true, true) }
}
@Serializable data class LockSensorSample(
    val sequence: Long = 0, val sampledAtUtc: Long = 0, val sampledAtMonotonic: Long = 0,
    val bootId: String = "", val source: SensorSource = SensorSource.UNKNOWN,
    val occupancy: SlotOccupancy = SlotOccupancy.UNKNOWN,
    val drawer: DrawerPosition = DrawerPosition.UNKNOWN,
    val bolt: BoltPosition = BoltPosition.UNKNOWN,
    val commandId: String? = null, val fault: Boolean = false
) {
    val conditionsMet get() = occupancy == SlotOccupancy.OCCUPIED && drawer == DrawerPosition.CLOSED && bolt == BoltPosition.LOCKED && !fault
}
@Serializable data class LockFlowState(
    val stage: LockFlowStage = LockFlowStage.IDLE, val message: String = "选择学习任务后检查放机槽",
    val commandId: String? = null, val command: String? = null,
    val commandStartedMonotonic: Long = 0, val commandDeadlineMonotonic: Long = 0,
    val commandAfterSequence: Long = 0, val ordinaryRequested: Boolean = false,
    val emergency: Boolean = false
)
