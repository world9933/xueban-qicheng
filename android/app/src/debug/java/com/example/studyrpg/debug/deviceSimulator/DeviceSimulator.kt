package com.example.studyrpg.debug.deviceSimulator

import android.os.SystemClock
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.game.GameEngine
import com.example.studyrpg.core.model.*
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

interface SimulatorClock { fun monotonicMillis(): Long; fun utcMillis(): Long }
object AndroidSimulatorClock : SimulatorClock {
    override fun monotonicMillis() = SystemClock.elapsedRealtime()
    override fun utcMillis() = System.currentTimeMillis()
}
class ManualSimulatorClock(var monotonic: Long = 0, var utc: Long = 1_789_142_400_000) : SimulatorClock {
    override fun monotonicMillis() = monotonic
    override fun utcMillis() = utc
    fun advanceMillis(millis: Long) { require(millis >= 0); monotonic += millis; utc += millis }
}
@Serializable enum class SimulationSpeed(val multiplier: Int) { REAL_TIME(1), TEN_X(10), SIXTY_X(60) }
enum class SimulatorFault { NONE, DROP_NEXT_RESPONSE, FAIL_BEFORE_COMMIT, DISCONNECT, DRAWER_OPEN, STORAGE_FULL }
@Serializable data class SimulatorPersistentState(
    val world: WorldSnapshot, val events: List<DeviceEvent> = emptyList(),
    val phase: DeviceSessionPhase = DeviceSessionPhase.IDLE, val activeSession: FocusSession? = null,
    val acknowledgedEventSeq: Long = 0, val pausedMillis: Long = 0, val restElapsedMillis: Long = 0,
    val taskRevision: Long = 0, val taskQueue: JsonArray = JsonArray(emptyList()),
    val clockOffsetMillis: Long = 0, val timezone: String = "Asia/Shanghai",
    val clockQuality: ClockQuality = ClockQuality.SYNCED, val brightness: Int = 70
)

/** Debug-source-set device. Its private storage and environment never masquerade as a real device. */
class DeviceSimulator(
    val content: GameContent,
    private val store: DeviceStateStore,
    private val clock: SimulatorClock = AndroidSimulatorClock,
    val environment: WorldEnvironment = WorldEnvironment.SIMULATION,
    controllerId: String
) {
    val engine = GameEngine(content.rules, content.catalog)
    private var persisted = store.read() ?: SimulatorPersistentState(engine.newWorld(UUID.randomUUID().toString(), "sim-${UUID.randomUUID()}", controllerId, environment))
    @Volatile private var current = persisted
    private var anchor = clock.monotonicMillis()
    private var uncommittedMillis = 0L
    private var pendingFault = SimulatorFault.NONE
    @Volatile var speed: SimulationSpeed = SimulationSpeed.REAL_TIME
        private set
    @Volatile var connected: Boolean = true
        private set
    @Volatile var lastFailureMessage: String? = null
        private set
    val world get() = current.world
    val events get() = current.events
    val phase get() = current.phase
    val currentSession get() = current.activeSession
    val taskRevision get() = current.taskRevision
    val taskQueue get() = current.taskQueue
    val acknowledgedEventSeq get() = current.acknowledgedEventSeq
    val restRemainingSeconds get() = if (phase == DeviceSessionPhase.REST) (content.rules.restSeconds - current.restElapsedMillis / 1000).coerceAtLeast(0) else 0L
    /** One immutable generation for gateway responses that need matching events and snapshot cursors. */
    @Synchronized fun snapshot(): SimulatorPersistentState = current

    init {
        require(environment == WorldEnvironment.SIMULATION || environment == WorldEnvironment.DEMO)
        check(current.world.environment == environment && current.world.controllerId == controllerId) { "模拟档案身份不匹配" }
        if (current.activeSession != null && current.phase in activePhases) recoverAfterPowerLoss() else if (store.read() == null) commit(current)
    }

    @Synchronized fun setSpeed(value: SimulationSpeed) {
        check(current.activeSession == null || phase !in activePhases) { "仅可在会话之间切换速度" }
        speed = value
    }
    @Synchronized fun start(
        plannedSeconds: Long = content.rules.defaultSessionSeconds,
        lockMode: LockMode = LockMode.LOCKBOX,
        occurrenceId: String? = null, taskId: String? = null, taskTitle: String = "自由专注",
        taskPath: List<String> = emptyList(), listName: String? = null, taskRevision: Long = current.taskRevision,
        drawerClosed: Boolean = true
    ): FocusSession {
        check(phase !in activePhases) { "BUSY_SESSION" }
        check(pendingFault != SimulatorFault.STORAGE_FULL) { "STORAGE_FULL" }
        require(plannedSeconds in content.rules.minimumSessionSeconds..content.rules.maximumSessionSeconds)
        val session = FocusSession(UUID.randomUUID().toString(), world.deviceId, world.worldId,
            occurrenceId, taskId, taskTitle, taskPath, listName, taskRevision, plannedSeconds,
            lockMode = lockMode, lockFlowEligible = lockMode == LockMode.LOCKBOX,
            rulesVersion = content.rules.rulesVersion, timezone = current.timezone, clockQuality = current.clockQuality)
        commit(current.copy(phase = DeviceSessionPhase.PREPARING, activeSession = session, pausedMillis = 0, restElapsedMillis = 0))
        anchor = clock.monotonicMillis(); uncommittedMillis = 0
        if (lockMode == LockMode.LOCKBOX && !drawerClosed) commit(current.copy(phase = DeviceSessionPhase.WAIT_DRAWER))
        else beginFocusing()
        return current.activeSession!!
    }
    @Synchronized fun confirmDrawerClosed() { check(phase == DeviceSessionPhase.WAIT_DRAWER); beginFocusing() }
    private fun beginFocusing() {
        if (current.activeSession?.lockMode == LockMode.LOCKBOX) commit(current.copy(phase = DeviceSessionPhase.LOCKING))
        anchor = clock.monotonicMillis()
        val session = current.activeSession!!
        commit(current.copy(phase = DeviceSessionPhase.FOCUSING, activeSession = session.copy(segments = session.segments + newSegment(session))))
    }
    private fun newSegment(session: FocusSession): FocusSegment {
        // Freeze the wall-clock origin throughout one session, including resume after an OS UTC jump.
        val startedAt = if (session.clockQuality == ClockQuality.UNKNOWN) null
            else session.segments.firstOrNull()?.startedAtUtc?.plus(session.effectiveSeconds * 1000 + current.pausedMillis)
                ?: (clock.utcMillis() + current.clockOffsetMillis)
        return FocusSegment(UUID.randomUUID().toString(), session.segments.size, 0, startedAt,
            monotonicStartMillis = clock.monotonicMillis())
    }

    /** Call from the debug host ticker; elapsed time comes from the clock, never callback count. */
    @Synchronized fun poll() {
        val now = clock.monotonicMillis()
        val elapsed = ((now - anchor).coerceAtLeast(0) * speed.multiplier)
        anchor = now
        when (phase) {
            DeviceSessionPhase.FOCUSING -> {
                uncommittedMillis += elapsed
                val seconds = uncommittedMillis / 1000
                if (seconds <= 0) return
                uncommittedMillis %= 1000
                val session = current.activeSession!!
                val delta = minOf(seconds, session.plannedSeconds - session.effectiveSeconds)
                val last = session.segments.last()
                val progressed = last.copy(effectiveSeconds = last.effectiveSeconds + delta,
                    endedAtUtc = last.startedAtUtc?.plus((last.effectiveSeconds + delta) * 1000),
                    localDate = last.startedAtUtc?.let { Instant.ofEpochMilli(it).atZone(ZoneId.of(session.timezone)).toLocalDate().toString() })
                current = current.copy(activeSession = session.copy(effectiveSeconds = session.effectiveSeconds + delta, segments = session.segments.dropLast(1) + progressed))
                if (current.activeSession!!.effectiveSeconds >= session.plannedSeconds) settle(SessionEndReason.TARGET_REACHED)
                else {
                    val previousUtc = world.sessions.find { it.sessionId == session.sessionId }?.segments?.lastOrNull()?.endedAtUtc
                        ?: session.segments.firstOrNull()?.startedAtUtc
                    val crossedMidnight = previousUtc != null && progressed.endedAtUtc != null &&
                        Instant.ofEpochMilli(previousUtc).atZone(ZoneId.of(session.timezone)).toLocalDate() !=
                        Instant.ofEpochMilli(progressed.endedAtUtc).atZone(ZoneId.of(session.timezone)).toLocalDate()
                    if (crossedMidnight || current.activeSession!!.effectiveSeconds - current.activeSession!!.committedEffectiveSeconds >= content.rules.checkpointSeconds) checkpoint()
                }
            }
            DeviceSessionPhase.PAUSED -> {
                current = current.copy(pausedMillis = current.pausedMillis + elapsed)
                if (current.pausedMillis >= content.rules.maximumPauseSeconds * 1000) settle(SessionEndReason.PAUSE_LIMIT)
            }
            DeviceSessionPhase.REST -> {
                current = current.copy(restElapsedMillis = current.restElapsedMillis + elapsed)
                if (current.restElapsedMillis >= content.rules.restSeconds * 1000) commit(current.copy(phase = DeviceSessionPhase.IDLE, restElapsedMillis = 0))
                else if (current.restElapsedMillis - persisted.restElapsedMillis >= content.rules.checkpointSeconds * 1000) commit(current)
            }
            else -> Unit
        }
    }
    @Synchronized fun pause() { poll(); if (phase == DeviceSessionPhase.FOCUSING) { checkpoint(); commit(current.copy(phase = DeviceSessionPhase.PAUSED)); anchor = clock.monotonicMillis() } }
    @Synchronized fun resume() {
        poll(); if (phase != DeviceSessionPhase.PAUSED) return
        val session = current.activeSession!!
        commit(current.copy(phase = DeviceSessionPhase.FOCUSING, activeSession = session.copy(segments = session.segments + newSegment(session))))
        anchor = clock.monotonicMillis()
    }
    @Synchronized fun end() { poll(); if (phase in activePhases) settle(SessionEndReason.EARLY_END) }
    @Synchronized fun rest() { check(phase == DeviceSessionPhase.RESULT); commit(current.copy(phase = DeviceSessionPhase.REST, activeSession = null, restElapsedMillis = 0)); anchor = clock.monotonicMillis() }
    @Synchronized fun idle() { check(phase !in activePhases); commit(current.copy(phase = DeviceSessionPhase.IDLE, activeSession = null, restElapsedMillis = 0)) }
    @Synchronized fun advanceDemo(seconds: Long) {
        check(environment == WorldEnvironment.DEMO) { "仅演示世界允许跳时" }
        require(seconds in 0..content.rules.maximumSessionSeconds)
        check(phase == DeviceSessionPhase.FOCUSING)
        anchor -= seconds * 1000 / speed.multiplier
        poll()
    }
    @Synchronized fun injectFault(fault: SimulatorFault) {
        pendingFault = fault
        if (fault == SimulatorFault.NONE) lastFailureMessage = null
        when (fault) {
            SimulatorFault.DISCONNECT -> connected = false
            SimulatorFault.DRAWER_OPEN -> { poll(); if (phase in activePhases) settle(SessionEndReason.DRAWER_OPENED); pendingFault = SimulatorFault.NONE }
            else -> Unit
        }
    }
    @Synchronized fun reconnect() { connected = true; if (pendingFault == SimulatorFault.DISCONNECT) pendingFault = SimulatorFault.NONE }
    @Synchronized fun reboot() {
        current = store.read() ?: error("模拟存档不存在")
        persisted = current; uncommittedMillis = 0; anchor = clock.monotonicMillis(); pendingFault = SimulatorFault.NONE
        lastFailureMessage = null
        if (current.activeSession != null && phase in activePhases) recoverAfterPowerLoss()
    }
    @Synchronized fun resetDemo() {
        check(environment == WorldEnvironment.DEMO) { "仅演示世界可以重置" }
        val freshWorld = engine.newWorld(UUID.randomUUID().toString(), world.deviceId, world.controllerId, WorldEnvironment.DEMO)
            .copy(timezone = current.timezone)
        val fresh = SimulatorPersistentState(freshWorld, clockOffsetMillis = current.clockOffsetMillis,
            timezone = current.timezone, clockQuality = current.clockQuality, brightness = current.brightness)
        commit(fresh)
        anchor = clock.monotonicMillis()
        uncommittedMillis = 0
        speed = SimulationSpeed.REAL_TIME
        pendingFault = SimulatorFault.NONE
        lastFailureMessage = null
        connected = true
    }
    private fun recoverAfterPowerLoss() {
        current = current.copy(phase = DeviceSessionPhase.RECOVERY)
        settle(SessionEndReason.POWER_LOSS)
    }
    private fun checkpoint() {
        val session = current.activeSession ?: return
        try {
            val transition = engine.applySession(world, SessionUpdate(UUID.randomUUID().toString(), world.lastEventSeq + 1, session, occurredAt = utc()))
            commit(current.copy(world = transition.world, activeSession = transition.world.sessions.last(),
                events = current.events + listOfNotNull(transition.event)))
        } catch (failure: Exception) {
            lastFailureMessage = failure.message ?: "设备检查点保存失败"
            current = current.copy(phase = DeviceSessionPhase.RECOVERY)
            throw failure
        }
    }
    private fun settle(reason: SessionEndReason) {
        val session = current.activeSession ?: return
        val resultSession = session.copy(endReason = reason, lockFlowEligible = session.lockFlowEligible && reason == SessionEndReason.TARGET_REACHED)
        try {
            val transition = engine.applySession(world, SessionUpdate(UUID.randomUUID().toString(), world.lastEventSeq + 1, resultSession, final = true, occurredAt = utc()))
            commit(current.copy(world = transition.world, phase = DeviceSessionPhase.RESULT, activeSession = transition.world.sessions.last(),
                events = current.events + listOfNotNull(transition.event)))
        } catch (failure: Exception) {
            lastFailureMessage = failure.message ?: "设备结算保存失败"
            current = current.copy(phase = DeviceSessionPhase.RECOVERY)
            throw failure
        }
        uncommittedMillis = 0
    }
    @Synchronized fun command(command: WorldCommand): CommandResult {
        poll()
        return persistCommand(engine.executeCommand(world, command, phase in activePhases, current.clockQuality))
    }
    @Synchronized fun abandonCommand(command: WorldCommand): CommandResult {
        // Cancellation is independent of session progress, including a paused recovery state.
        return persistCommand(engine.abandonCommand(world, command))
    }
    private fun persistCommand(execution: CommandExecution): CommandResult {
        commit(current.copy(world = execution.world, events = current.events + listOfNotNull(execution.event)))
        if (pendingFault == SimulatorFault.DROP_NEXT_RESPONSE) { pendingFault = SimulatorFault.NONE; throw IllegalStateException("模拟响应丢失：请用原序号查询命令结果") }
        return execution.result
    }
    fun commandStatus(controllerId: String, sequence: Long) = engine.commandStatus(world, controllerId, sequence)
    @Synchronized fun acknowledgeEvents(sequence: Long) {
        require(sequence in current.acknowledgedEventSeq..world.lastEventSeq)
        commit(current.copy(acknowledgedEventSeq = sequence))
    }
    @Synchronized fun compactAcknowledgedEvents(through: Long) {
        require(through <= current.acknowledgedEventSeq)
        commit(current.copy(events = current.events.filter { it.eventSeq > through }))
    }
    @Synchronized fun updateTaskQueue(revision: Long, payloadJson: JsonArray) {
        require(revision >= current.taskRevision)
        commit(current.copy(taskRevision = revision, taskQueue = payloadJson))
    }
    @Synchronized fun updateSettings(brightness: Int?) {
        if (brightness == null) return
        require(brightness in 10..100) { "INVALID_SETTINGS" }
        commit(current.copy(brightness = brightness))
    }
    @Synchronized fun syncTime(utcMillis: Long, timezone: String) {
        check(phase !in activePhases) { "BUSY_SESSION" }
        ZoneId.of(timezone)
        var next = current.copy(clockOffsetMillis = utcMillis - clock.utcMillis(), timezone = timezone, clockQuality = ClockQuality.SYNCED)
        if (world.timezone != timezone) {
            val updatedWorld = world.copy(timezone = timezone, revision = world.revision + 1, lastEventSeq = world.lastEventSeq + 1)
            val event = DeviceEvent(UUID.randomUUID().toString(), updatedWorld.lastEventSeq, world.worldId, world.worldEpoch,
                updatedWorld.revision, "TIMEZONE_CHANGED", occurredAt = utcMillis, clockQuality = ClockQuality.SYNCED,
                rulesVersion = content.rules.rulesVersion, payload = buildJsonObject { put("timezone", timezone) })
            next = next.copy(world = updatedWorld, events = events + event)
        }
        commit(next)
    }
    private fun utc() = if (current.clockQuality == ClockQuality.UNKNOWN) null else clock.utcMillis() + current.clockOffsetMillis
    private fun commit(next: SimulatorPersistentState) {
        if (pendingFault == SimulatorFault.FAIL_BEFORE_COMMIT) { pendingFault = SimulatorFault.NONE; current = persisted; lastFailureMessage = "注入落盘失败；原档案保持不变"; throw IllegalStateException(lastFailureMessage) }
        try { store.write(next) } catch (failure: Exception) { current = persisted; lastFailureMessage = failure.message ?: "设备存档写入失败"; throw failure }
        current = next; persisted = next
    }
    companion object { private val activePhases = setOf(DeviceSessionPhase.PREPARING, DeviceSessionPhase.WAIT_DRAWER, DeviceSessionPhase.LOCKING, DeviceSessionPhase.FOCUSING, DeviceSessionPhase.PAUSED, DeviceSessionPhase.RECOVERY, DeviceSessionPhase.SETTLING) }
}
