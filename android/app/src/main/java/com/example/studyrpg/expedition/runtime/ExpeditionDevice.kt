package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.model.*
import com.example.studyrpg.expedition.core.*
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

interface ExpeditionClock { fun monotonicMillis(): Long; fun utcMillis(): Long; fun bootId(): String = "runtime-boot" }
class ManualExpeditionClock(var elapsed: Long = 0, var utc: Long = 1_789_142_400_000) : ExpeditionClock {
    override fun monotonicMillis() = elapsed
    override fun utcMillis() = utc
    fun advance(millis: Long) { require(millis >= 0); elapsed = Math.addExact(elapsed, millis); utc += millis }
}

/** Simulated hardware authority. The App can mirror this state, but cannot submit game mutations. */
class ExpeditionDevice(val content: ExpeditionContent, private val store: ExpeditionStateStore,
    private val clock: ExpeditionClock, val profile: String, controllerId: String,
    deferBootRecovery: Boolean = false,
    val lockCapabilities: LockSensorCapabilities = if (profile == "expedition-demo") LockSensorCapabilities.simulation() else LockSensorCapabilities(),
    private val chartRules: StarChartRules = V5Content.starChartRules,
    private val enableV6Migration: Boolean = true) {
    val reducer = ExpeditionReducer(content)
    private var persisted = store.read() ?: ExpeditionDeviceState(reducer.newWorldV5(UUID.randomUUID().toString(),
        "expedition-${UUID.randomUUID()}", controllerId, profile), page = DevicePage.STUDY,
        selectedLockMode = LockMode.LOCKBOX, sensorCapabilities = lockCapabilities).also { store.write(it) }
    var state: ExpeditionDeviceState = persisted; private set
    var storageFailure: String? = null; private set
    var failNextWrite = false
    private var anchor = clock.monotonicMillis()
    private var fractionMillis = 0L
    private var bootRecoveryPending = true
    private var held: GameButton? = null
    private var focusHoldAt = 0L
    private var focusHoldTriggered = false
    var focusConfirmation: String? = null; private set
    private var confirmIndex = 0
    private var queueTransaction: QueueTransactionBuffer? = null
    private var sample = LockSensorSample()
    private var simulationTimeout = false
    private var lastConstructionPoll = Long.MIN_VALUE
    private var verifiedAnchor = clock.monotonicMillis()
    init {
        require(profile in setOf("expedition-simulator", "expedition-demo", "expedition-first"))
        require(!lockCapabilities.simulated || profile == "expedition-demo") { "模拟传感器只能写入独立演示档案" }
        validate(state, legacy = state.snapshot.rulesVersion == 2)
        if (!deferBootRecovery) completeBootRecovery()
    }
    /** Finish a pending full-profile restore before upgrading either its device or task mirror. */
    private fun migrateLoaded() {
        if (enableV6Migration && state.snapshot.v6 == null) store.archiveBeforeMigration(state)
        if (state.snapshot.rulesVersion in setOf(2, 4)) {
            validate(state, legacy = state.snapshot.rulesVersion == 2)
            store.archiveBeforeMigration(state)
            val migrated = state.copy(snapshot = ExpeditionV5Migration.toV5(state.snapshot, chartRules),
                sessionTask = state.sessionTask ?: state.session?.let { session -> state.taskQueue.find { it.occurrenceId == session.occurrenceId && it.revision == session.taskRevision }
                    ?.copy(title = session.taskTitle, path = session.taskPath, listName = session.listName.orEmpty()) },
                sensorCapabilities = lockCapabilities, sensors = LockSensorSample(), lockFlow = LockFlowState(), page = DevicePage.STUDY)
            validate(migrated)
            store.write(migrated)
            persisted = migrated; state = migrated
        } else if (state.snapshot.rulesVersion >= 5) {
            // Config adoption keeps earned chart tiers and every economic ledger; unchanged rules do not write.
            val snapshot = ExpeditionV5Migration.toV5(state.snapshot, chartRules)
            if (snapshot != state.snapshot) {
                store.archiveBeforeMigration(state)
                val migrated = state.copy(snapshot = snapshot)
                validate(migrated)
                store.write(migrated)
                persisted = migrated; state = migrated
            }
        }
        val migrated = migrateAtSafePoint(state)
        if (migrated != state) { validate(migrated); store.write(migrated); persisted = migrated; state = migrated }
    }
    /** Preserve an in-flight old session or expedition until its own rules reach a safe return. */
    private fun migrateAtSafePoint(value: ExpeditionDeviceState): ExpeditionDeviceState {
        if (!enableV6Migration || value.snapshot.v6 != null || value.session?.settled == false || value.snapshot.active != null || value.snapshot.visit != null) return value
        store.archiveBeforeMigration(persisted)
        return value.copy(snapshot = V6Engine.migrate(value.snapshot, clock.utcMillis()))
    }
    private fun validate(value: ExpeditionDeviceState, legacy: Boolean = false) {
        val s = value.snapshot
        require(s.profile == profile) { "档案类型不匹配，原文件保留" }
        FocusAccounting.validate(s.focus)
        require(s.gameMode == "EXPEDITION" && s.protocolVersion == "1.1" &&
            (if (legacy) s.rulesVersion == 2 && s.contentVersion == 1 && s.snapshotSchemaVersion == 1 && s.assetVersion == 2
            else (s.rulesVersion == 4 && s.contentVersion == 2 && s.snapshotSchemaVersion == 2 && s.assetVersion == 4) ||
                (s.rulesVersion == 5 && s.contentVersion == 3 && s.snapshotSchemaVersion == 3 && s.assetVersion == 5 && s.v5 != null) ||
                (s.rulesVersion == 6 && s.contentVersion == 4 && s.snapshotSchemaVersion == 4 && s.assetVersion == 6 && s.v5 != null && s.v6 != null))) { "探索版本不兼容，原文件保留" }
        require(s.focus.totalCreditedSeconds == s.focus.reserveSeconds + s.focus.netAllocatedSeconds) { "探索时间账本校验失败" }
        require(s.focus.reserve.all { it.seconds >= 0 } && s.focus.totalCreditedSeconds >= 0)
        if (s.rulesVersion >= 5) V5FocusAccounting.validate(s)
        require(value.plannedSeconds in 60..7200)
        require(!value.sensorCapabilities.simulated || profile == "expedition-demo") { "模拟检测证据不能迁入普通档案" }
        require(value.constructionDemoOffsetMillis >= 0 && (profile == "expedition-demo" || value.constructionDemoOffsetMillis == 0L))
        (value.sessions + listOfNotNull(value.session)).forEach { session ->
            require(session.verifiedLockSeconds in 0..session.effectiveSeconds && session.committedVerifiedLockSeconds in 0..session.verifiedLockSeconds)
            require(session.rulesVersion >= 5 || session.verifiedLockSeconds == 0L)
            require(session.verificationSource != "SIMULATED" || profile == "expedition-demo")
        }
        require(value.receipts.map { it.sessionId }.distinct().size == value.receipts.size)
        require(value.receipts.all { receipt -> receipt.effectiveSeconds >= 0 && receipt.ordinarySeconds + receipt.verifiedLockSeconds == receipt.effectiveSeconds &&
            value.sessions.any { it.sessionId == receipt.sessionId && it.settled && it.committedEffectiveSeconds == receipt.effectiveSeconds } })
        require(value.taskCompletions.map { it.eventId }.distinct().size == value.taskCompletions.size)
        require(value.proposalReceipts.map { it.id }.distinct().size == value.proposalReceipts.size &&
            value.proposalReceipts.all { it.status != BaseProposalStatus.PENDING && it.kind in baseProposalKinds })
        require(value.taskCompletions.all { event -> value.sessions.any { it.sessionId == event.sessionId && it.occurrenceId == event.occurrenceId && it.taskId == event.taskId && it.settled } })
    }
    private fun recoverLoaded() {
        sample = LockSensorSample()
        if (enableV6Migration && state.phase == DeviceSessionPhase.RESULT && state.session != null) finish(state.session?.endReason ?: SessionEndReason.TARGET_REACHED)
        if (state.phase in setOf(DeviceSessionPhase.FOCUSING, DeviceSessionPhase.PAUSED, DeviceSessionPhase.PREPARING, DeviceSessionPhase.WAIT_DRAWER, DeviceSessionPhase.LOCKING, DeviceSessionPhase.SETTLING)) {
            val recovered = changeFocus(state.copy(phase = DeviceSessionPhase.RECOVERY,
                sensors = sample, sensorCapabilities = lockCapabilities,
                lockFlow = LockFlowState(LockFlowStage.UNKNOWN, "设备重启，断电期间未计时；请结束恢复会话后重新检测")), ExpeditionFocusState.RECOVERY)
            commit(recovered.copy(snapshot = changeInputReset(recovered.snapshot)))
        } else if (state.snapshot.input.hold != null) {
            val released = changeFocus(state, state.snapshot.focusState)
            commit(released.copy(snapshot = changeInputReset(released.snapshot)))
        }
        if (enableV6Migration && state.phase in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST) && state.lockFlow.command == "UNLOCK")
            commit(state.copy(lockFlow = state.lockFlow.copy(stage = LockFlowStage.UNKNOWN,
                message = "设备重启后锁舌状态未知；航行成果已保留，请重试开锁或使用应急取机")))
        if (state.sensors != sample || state.sensorCapabilities != lockCapabilities)
            commit(state.copy(sensors = sample, sensorCapabilities = lockCapabilities))
        anchor = clock.monotonicMillis(); fractionMillis = 0
    }
    /** Resolve any durable full-profile restore intent before creating a new recovery revision. */
    @Synchronized fun completeBootRecovery() {
        if (!bootRecoveryPending) return
        migrateLoaded()
        recoverLoaded()
        pollConstruction(force = true)
        bootRecoveryPending = false
    }
    private fun changeInputReset(snapshot: ExpeditionSnapshot) = snapshot.copy(input = ButtonInputState())
    private fun commit(next: ExpeditionDeviceState) {
        try {
            val checkpointed = withCheckpoint(next)
            // A full-profile restore intent must finish before its device changes schema.
            val committed = if (bootRecoveryPending) checkpointed else migrateAtSafePoint(checkpointed)
            validate(committed, legacy = persisted.snapshot.rulesVersion == 2 && committed.snapshot.rulesVersion == 2)
            if (failNextWrite) { failNextWrite = false; error("注入的存储失败") }
            store.write(committed)
            persisted = committed; state = committed; storageFailure = null
        } catch (e: Exception) {
            state = persisted; storageFailure = e.message ?: "存储失败"; anchor = clock.monotonicMillis(); fractionMillis = 0
            throw e
        }
    }
    private fun ensureWritable() = check(storageFailure == null) { "存储故障已停止计时，请先恢复：$storageFailure" }
    private fun transition(value: ExpeditionDeviceState, kind: ExpeditionActionKind,
        checkpoint: FocusCheckpoint? = null, focusState: ExpeditionFocusState? = null): ExpeditionDeviceState {
        val s = value.snapshot
        val action = ExpeditionAction(UUID.randomUUID().toString(), s.lastActionSeq + 1, s.worldId, s.worldEpoch,
            kind, checkpoint = checkpoint, focusState = focusState)
        val result = reducer.reduce(s, action)
        check(result.result.accepted) { result.result.message.ifBlank { result.result.code } }
        return value.copy(snapshot = result.snapshot, journal = value.journal + ExpeditionJournalEntry(result.snapshot.revision, action.actionId, kind.name, result.result.code))
    }
    /** Persist accessory credit before the caller advances its Room cursor or ACKs hardware. */
    @Synchronized fun creditExternalCheckpoint(checkpoint: FocusCheckpoint): Boolean {
        ensureWritable()
        check(profile == "expedition-first") { "FOCUS_PROFILE_MISMATCH" }
        require(checkpoint.rewardRulesVersion == 6) { "FOCUS_RULES_MISMATCH" }
        require(checkpoint.cumulativeVerifiedLockSeconds == 0L) { "FOCUS_LOCK_UNSUPPORTED" }
        require(checkpoint.sessionId.isNotBlank() && checkpoint.committedEffectiveSeconds >= 0) { "INVALID_CHECKPOINT" }
        val study = requireNotNull(state.snapshot.v5).study
        val old = study.watermarks[checkpoint.sessionId]
        val source = study.sources[checkpoint.sessionId]
        require(checkpoint.committedEffectiveSeconds >= (old?.effectiveSeconds ?: 0)) { "FOCUS_SECONDS_REGRESSION" }
        require(source == null || source == checkpoint.source()) { "FOCUS_SOURCE_CONFLICT" }
        if (old != null && old.effectiveSeconds == checkpoint.committedEffectiveSeconds) {
            require(source == checkpoint.source() && old.rewardRulesVersion == checkpoint.rewardRulesVersion &&
                old.verifiedLockSeconds == 0L && old.effectiveDateSeconds == checkpoint.effectiveDateSeconds) { "FOCUS_SOURCE_CONFLICT" }
            return false
        }
        // A zero-second result has no reward or watermark in the existing reducer.
        // Its immutable source and deduplication remain in the persisted raw Room event.
        if (checkpoint.committedEffectiveSeconds == 0L) return false
        commit(transition(state, ExpeditionActionKind.CREDIT_FOCUS, checkpoint))
        check(state.snapshot.v5?.study?.watermarks?.get(checkpoint.sessionId)?.effectiveSeconds ==
            checkpoint.committedEffectiveSeconds) { "FOCUS_COMMIT_NOT_VISIBLE" }
        return true
    }
    private fun changeFocus(value: ExpeditionDeviceState, focus: ExpeditionFocusState) = transition(value, ExpeditionActionKind.SET_FOCUS_STATE, focusState = focus)
    @Synchronized fun applyHardwareAction(action: ExpeditionAction): ExpeditionReduction {
        ensureWritable()
        // Construction receives authority time, never phone supplied or demo accelerated time.
        val prior = state.timedActions.find { it.actionId == action.actionId || it.localActionSeq == action.localActionSeq }
        val menu = reducer.menuOptions(state.snapshot)
        val menuBuild = menu.getOrNull(state.snapshot.menuIndex.coerceIn(0, menu.lastIndex.coerceAtLeast(0)))?.id?.startsWith("v5:build:") == true
        val confirmsBuild = menuBuild && (action.kind == ExpeditionActionKind.DEVICE_INPUT && action.deviceInput in setOf(DeviceInput.CONFIRM, DeviceInput.INTERACT) ||
            action.kind == ExpeditionActionKind.INPUT && action.button == GameButton.K2 && action.buttonPhase == ButtonPhase.UP)
        val usesClock = prior != null || action.kind in setOf(ExpeditionActionKind.BUILD, ExpeditionActionKind.ACCELERATE_BUILD,
            ExpeditionActionKind.ADVANCE_TIME, ExpeditionActionKind.ACK_UNVEILING, ExpeditionActionKind.V6_COMMAND) ||
            action.kind == ExpeditionActionKind.SELECT_OPTION && action.optionId?.startsWith("v5:build:") == true || confirmsBuild
        val timed = if (usesClock && prior != null) {
            require(action.copy(utcMillis = prior.utcMillis, monotonicMillis = prior.monotonicMillis, clockBootId = prior.clockBootId) == prior) { "施工操作身份冲突" }
            prior
        } else if (usesClock) action.copy(utcMillis = constructionUtc(), monotonicMillis = constructionMonotonic(), clockBootId = clock.bootId()) else action
        val result = reducer.reduce(state.snapshot, timed)
        val page = when {
            state.phase !in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST) -> state.page
            !result.result.accepted -> state.page
            result.snapshot.scene in setOf(ExpeditionScene.MAP, ExpeditionScene.INSPECT, ExpeditionScene.WIRING, ExpeditionScene.PAUSE, ExpeditionScene.TUTORIAL) -> DevicePage.EXPLORE
            result.snapshot.scene == ExpeditionScene.BASE && (state.snapshot.scene != ExpeditionScene.BASE ||
                action.kind in setOf(ExpeditionActionKind.RETURN_BASE, ExpeditionActionKind.SKIP_TUTORIAL) || action.optionId == "base") -> DevicePage.BASE
            else -> state.page
        }
        if (result.snapshot != state.snapshot) commit(state.copy(snapshot = result.snapshot, page = page,
            timedActions = if (usesClock && action.kind != ExpeditionActionKind.ADVANCE_TIME && prior == null)
                (state.timedActions + timed).takeLast(content.retainedActions) else state.timedActions,
            journal = state.journal + ExpeditionJournalEntry(result.snapshot.revision, action.actionId, action.kind.name, result.result.code)))
        return result
    }
    @Synchronized fun input(button: GameButton, phase: ButtonPhase, eventMillis: Long = clock.monotonicMillis()): ExpeditionReduction? {
        ensureWritable(); poll()
        if (state.phase !in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST)) {
            focusInput(button, phase, eventMillis); return null
        }
        val s = state.snapshot
        return applyHardwareAction(ExpeditionAction(UUID.randomUUID().toString(), s.lastActionSeq + 1, s.worldId,
            s.worldEpoch, ExpeditionActionKind.INPUT, button = button, buttonPhase = phase, monotonicMillis = eventMillis))
    }
    private fun focusInput(button: GameButton, phase: ButtonPhase, now: Long) {
        if (phase == ButtonPhase.DOWN) { held = button; focusHoldAt = now; focusHoldTriggered = false; return }
        if (held != button) return
        if (button == GameButton.K2 && !focusHoldTriggered && now - focusHoldAt >= 2000 && state.phase in setOf(DeviceSessionPhase.FOCUSING, DeviceSessionPhase.PAUSED)) {
            focusConfirmation = "END"; confirmIndex = 0; focusHoldTriggered = true
        }
        if (phase != ButtonPhase.UP) return
        held = null
        if (focusHoldTriggered) return
        if (focusConfirmation != null) {
            if (button != GameButton.K2) confirmIndex = 1 - confirmIndex
            else {
                val confirmation = focusConfirmation; focusConfirmation = null
                if (confirmIndex == 1) { if (confirmation == "END") end() else if (confirmation == "PAUSE") pause() }
            }
            return
        }
        if (button != GameButton.K2) return
        when (state.phase) {
            DeviceSessionPhase.FOCUSING -> { focusConfirmation = "PAUSE"; confirmIndex = 0 }
            DeviceSessionPhase.PAUSED -> resume()
            DeviceSessionPhase.WAIT_DRAWER -> confirmDrawer()
            DeviceSessionPhase.RESULT -> rest()
            DeviceSessionPhase.RECOVERY -> settleRecovery()
            else -> Unit
        }
    }
    fun confirmationLabel(): String? = focusConfirmation?.let { "${if (it == "END") "提前结束" else "暂停专注"}？${if (confirmIndex == 0) "【取消】 确认" else "取消 【确认】"}" }
    @Synchronized fun selectPage(page: DevicePage, regionId: Int? = null) {
        ensureWritable(); poll()
        if (state.phase !in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST)) {
            check(page == DevicePage.STUDY || enableV6Migration && page == DevicePage.EXPLORE) { "专注期间可以查看自动航行；结束后再回基地" }
            if (state.page != page) commit(state.copy(page = page))
            return
        }
        var next = state.copy(page = page)
        fun route(kind: ExpeditionActionKind, optionId: String? = null) {
            val snapshot = next.snapshot
            val action = ExpeditionAction(UUID.randomUUID().toString(), snapshot.lastActionSeq + 1, snapshot.worldId,
                snapshot.worldEpoch, kind, optionId = optionId)
            val reduction = reducer.reduce(snapshot, action)
            check(reduction.result.accepted) { reduction.result.message.ifBlank { reduction.result.code } }
            next = next.copy(snapshot = reduction.snapshot,
                journal = next.journal + ExpeditionJournalEntry(reduction.snapshot.revision, action.actionId, action.kind.name, reduction.result.code))
        }
        when {
            next.snapshot.v6 != null -> Unit
            page == DevicePage.BASE && next.snapshot.scene != ExpeditionScene.INTRO -> route(ExpeditionActionKind.RETURN_BASE)
            page == DevicePage.EXPLORE && next.snapshot.scene == ExpeditionScene.BASE && next.snapshot.active != null -> route(ExpeditionActionKind.RESUME)
            page == DevicePage.EXPLORE && next.snapshot.scene == ExpeditionScene.BASE && next.snapshot.baseMenu != BaseMenu.EXPEDITION -> {
                if (next.snapshot.baseMenu != BaseMenu.MAIN) route(ExpeditionActionKind.RETURN_BASE)
                route(ExpeditionActionKind.SELECT_OPTION, "expedition")
            }
        }
        if (regionId != null) {
            require(regionId in 1..6 && page == DevicePage.EXPLORE)
            check(next.snapshot.scene == ExpeditionScene.BASE && next.snapshot.active == null && next.snapshot.visit == null) { "请先完成序章或结束当前现场，再选择星图落点" }
            val snapshot = next.snapshot
            val action = ExpeditionAction(UUID.randomUUID().toString(), snapshot.lastActionSeq + 1, snapshot.worldId,
                snapshot.worldEpoch, ExpeditionActionKind.SELECT_EXPEDITION, expeditionId = regionId)
            val result = reducer.reduce(snapshot, action)
            check(result.result.accepted) { result.result.message.ifBlank { result.result.code } }
            next = next.copy(snapshot = result.snapshot, journal = next.journal + ExpeditionJournalEntry(result.snapshot.revision,
                action.actionId, action.kind.name, result.result.code))
        }
        if (next != state) commit(next)
    }
    @Synchronized fun selectTask(occurrenceId: String?) {
        ensureWritable()
        check(state.phase in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST)) { "当前会话的任务来源已固定" }
        require(occurrenceId == null || state.taskQueue.any { it.occurrenceId == occurrenceId }) { "任务已更新，请重新选择" }
        val task = state.taskQueue.find { it.occurrenceId == occurrenceId }
        val mode = if (task?.lockRequired != false) LockMode.LOCKBOX else LockMode.UNLOCKED
        if (state.selectedOccurrenceId != occurrenceId || state.selectedLockMode != mode)
            commit(state.copy(selectedOccurrenceId = occurrenceId, selectedLockMode = mode, plannedSeconds = task?.plannedMinutes?.toLong()?.times(60) ?: state.plannedSeconds))
    }
    @Synchronized fun configureFocus(plannedSeconds: Long, lockMode: LockMode) {
        ensureWritable(); require(plannedSeconds in 60..7200) { "请输入 1～120 分钟的专注时长" }
        check(state.phase in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST)) { "请先完成当前会话" }
        if (state.plannedSeconds != plannedSeconds || state.selectedLockMode != lockMode)
            commit(state.copy(plannedSeconds = plannedSeconds, selectedLockMode = lockMode))
    }
    @Synchronized fun startSelected() = start(state.plannedSeconds, state.selectedLockMode, state.selectedOccurrenceId)
    @Synchronized fun deviceInput(input: DeviceInput, targetId: String? = null): ExpeditionReduction? {
        ensureWritable(); poll()
        if (state.phase !in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST)) {
            if (focusConfirmation != null) {
                when (input) {
                    DeviceInput.BACK -> focusConfirmation = null
                    DeviceInput.LEFT, DeviceInput.RIGHT, DeviceInput.UP, DeviceInput.DOWN -> confirmIndex = 1 - confirmIndex
                    DeviceInput.CONFIRM, DeviceInput.INTERACT -> {
                        val request = focusConfirmation; focusConfirmation = null
                        if (confirmIndex == 1) { if (request == "END") end() else pause() }
                    }
                    else -> Unit
                }
            } else when (input) {
                DeviceInput.BACK -> if (state.session?.settled == false) { focusConfirmation = "END"; confirmIndex = 0 }
                DeviceInput.PAUSE -> if (state.phase == DeviceSessionPhase.FOCUSING) { focusConfirmation = "PAUSE"; confirmIndex = 0 }
                DeviceInput.CONFIRM, DeviceInput.INTERACT -> when (state.phase) {
                    DeviceSessionPhase.PAUSED -> resume()
                    DeviceSessionPhase.RESULT -> rest()
                    DeviceSessionPhase.RECOVERY -> settleRecovery()
                    DeviceSessionPhase.PREPARING, DeviceSessionPhase.WAIT_DRAWER -> retryLockDetection()
                    else -> Unit
                }
                else -> Unit
            }
            return null
        }
        if (state.page == DevicePage.STUDY) {
            when (input) {
                DeviceInput.UP, DeviceInput.DOWN -> {
                    val choices = listOf<String?>(null) + state.taskQueue.map { it.occurrenceId }
                    val index = choices.indexOf(state.selectedOccurrenceId).coerceAtLeast(0)
                    selectTask(choices[Math.floorMod(index + if (input == DeviceInput.UP) -1 else 1, choices.size)])
                }
                DeviceInput.LEFT, DeviceInput.RIGHT -> {
                    val presets = listOf(300L, 900L, 1500L, 2700L, 3600L)
                    val index = presets.indexOf(state.plannedSeconds).let { if (it < 0) 2 else it }
                    configureFocus(presets[Math.floorMod(index + if (input == DeviceInput.LEFT) -1 else 1, presets.size)], state.selectedLockMode)
                }
                DeviceInput.CONFIRM, DeviceInput.INTERACT -> startSelected()
                DeviceInput.BACK -> selectPage(DevicePage.BASE)
                else -> Unit
            }
            return null
        }
        val snapshot = state.snapshot
        return applyHardwareAction(ExpeditionAction(UUID.randomUUID().toString(), snapshot.lastActionSeq + 1,
            snapshot.worldId, snapshot.worldEpoch, ExpeditionActionKind.DEVICE_INPUT, deviceInput = input, targetId = targetId))
    }
    @Synchronized fun confirmTaskCompleted(): TaskCompletionEvent {
        ensureWritable()
        check(state.phase in setOf(DeviceSessionPhase.RESULT, DeviceSessionPhase.REST)) { "请先结束学习并完成结算" }
        val session = requireNotNull(state.session)
        val task = requireNotNull(state.sessionTask) { "自由专注或旧会话没有可确认的任务实例" }
        state.taskCompletions.find { it.sessionId == session.sessionId }?.let { return it }
        val event = TaskCompletionEvent("task-complete:${session.sessionId}", session.sessionId, task.occurrenceId,
            task.taskId, task.revision, task.completionVersion, task.title, createdAtUtc = clock.utcMillis())
        commit(state.copy(taskCompletions = state.taskCompletions + event))
        return event
    }
    @Synchronized fun acknowledgeTaskCompletion(event: TaskCompletionEvent) {
        ensureWritable()
        require(event.status != TaskCompletionStatus.PENDING)
        val existing = requireNotNull(state.taskCompletions.find { it.eventId == event.eventId })
        require(existing.copy(status = event.status, message = event.message) == event) { "完成确认的身份发生变化" }
        if (existing == event) return
        require(existing.status == TaskCompletionStatus.PENDING) { "完成确认的结果不能被覆盖" }
        commit(state.copy(taskCompletions = state.taskCompletions.map { if (it.eventId == event.eventId) event else it }))
    }
    @Synchronized fun continueTask() {
        ensureWritable(); check(state.phase in setOf(DeviceSessionPhase.RESULT, DeviceSessionPhase.REST))
        val previous = state.session?.occurrenceId
        idle()
        selectTask(previous?.takeIf { id -> state.taskQueue.any { it.occurrenceId == id } })
        selectPage(DevicePage.STUDY)
    }
    @Synchronized fun setLowMotion(enabled: Boolean) { ensureWritable(); if (state.lowMotion != enabled) commit(state.copy(lowMotion = enabled)) }
    @Synchronized fun applyBaseProposal(proposal: BaseProposal): BaseProposal {
        ensureWritable(); poll()
        require(proposal.kind in baseProposalKinds && proposal.status == BaseProposalStatus.PENDING)
        require(proposal.worldId == state.snapshot.worldId && proposal.worldEpoch == state.snapshot.worldEpoch) { "基地方案属于其他世界" }
        state.proposalReceipts.find { it.id == proposal.id }?.let { previous ->
            require(previous.copy(status = proposal.status, message = proposal.message) == proposal) { "基地方案身份冲突" }
            return previous
        }
        check(state.phase in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST)) { "设备正在学习，基地方案等待结算后确认" }
        val snapshot = state.snapshot
        val action = ExpeditionAction("base-proposal:${proposal.id}", snapshot.lastActionSeq + 1, snapshot.worldId,
            snapshot.worldEpoch, proposal.kind, equipment = proposal.equipment, slot = proposal.slot, itemId = proposal.itemId,
            targetId = proposal.itemId, utcMillis = constructionUtc(), monotonicMillis = constructionMonotonic(), clockBootId = clock.bootId(),
            expeditionId = if (proposal.kind == ExpeditionActionKind.UNLOCK_LANDING) proposal.itemId?.toIntOrNull() else null)
        val reduction = reducer.reduce(snapshot, action)
        val result = proposal.copy(status = if (reduction.result.accepted) BaseProposalStatus.APPLIED else BaseProposalStatus.REJECTED,
            message = reduction.result.message.ifBlank { reduction.result.code })
        commit(state.copy(snapshot = reduction.snapshot, proposalReceipts = state.proposalReceipts + result,
            journal = state.journal + ExpeditionJournalEntry(reduction.snapshot.revision, action.actionId, action.kind.name, reduction.result.code)))
        return result
    }
    @Synchronized fun start(plannedSeconds: Long, lockMode: LockMode = LockMode.UNLOCKED, taskId: String? = null) {
        ensureWritable(); poll(); check(state.phase in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST)) { "请先结束当前会话" }
        check(!enableV6Migration || !lockCapabilities.actuator || state.lockFlow.command != "UNLOCK" || state.lockFlow.stage == LockFlowStage.UNLOCKED) {
            "上次取机请求尚未收到锁舌确认，请先重试开锁或应急取机，再开始新航行"
        }
        require(plannedSeconds in 60..7200) { "请输入 1～120 分钟的专注时长" }
        val task = taskId?.let { id -> requireNotNull(state.taskQueue.find { it.occurrenceId == id }) { "请重新同步并选择待学任务" } }
        val session = FocusSession(UUID.randomUUID().toString(), state.snapshot.deviceId, state.snapshot.worldId,
            occurrenceId = task?.occurrenceId, taskId = task?.taskId, taskTitle = task?.title ?: "自由专注",
            taskPath = task?.path.orEmpty(), listName = task?.listName, taskRevision = task?.revision ?: 0,
            plannedSeconds = plannedSeconds, lockMode = lockMode, rulesVersion = if (state.snapshot.v6 != null) 6 else 5, clockQuality = ClockQuality.ESTIMATED,
            lockRequested = lockMode == LockMode.LOCKBOX, currentSegmentMode = lockMode,
            projectId = task?.projectId ?: state.snapshot.v5?.selectedProjectId,
            companionId = resolveStudyCompanionId(state.snapshot, task), voyageGoalId = if(task != null) task.voyageGoalId else state.snapshot.v6?.selectedGoalId,
            initialLockRemainderSeconds = state.snapshot.v5?.lockResources?.remainderSeconds ?: 0)
        val phase = if (lockMode == LockMode.LOCKBOX) DeviceSessionPhase.PREPARING else DeviceSessionPhase.FOCUSING
        commit(changeFocus(state.copy(phase = phase, session = session, sessionTask = task, selectedOccurrenceId = task?.occurrenceId,
            plannedSeconds = plannedSeconds, selectedLockMode = lockMode, page = DevicePage.STUDY, pausedMillis = 0, restMillis = 0,
            sensorCapabilities = lockCapabilities, sensors = sample, lockFlow = LockFlowState()),
            if (phase == DeviceSessionPhase.FOCUSING) ExpeditionFocusState.FOCUSING else ExpeditionFocusState.PAUSED))
        anchor = clock.monotonicMillis(); verifiedAnchor = anchor; fractionMillis = 0
        if (lockMode == LockMode.LOCKBOX) retryLockDetection()
    }
    @Synchronized fun confirmDrawer() {
        ensureWritable()
        if ((state.session?.rulesVersion ?: 0) >= 5) { retryLockDetection(); return }
        check(state.phase == DeviceSessionPhase.WAIT_DRAWER)
        commit(changeFocus(state.copy(phase = DeviceSessionPhase.FOCUSING), ExpeditionFocusState.FOCUSING)); anchor = clock.monotonicMillis()
    }
    private fun pollConstruction(force: Boolean = false) {
        if (state.snapshot.rulesVersion < 5) return
        val legacyJobs = state.snapshot.v5?.buildJobs.orEmpty().filter { !it.completed }
        val v6 = state.snapshot.v6
        if (legacyJobs.isEmpty() && v6?.jobs.orEmpty().none { !it.completed } && v6?.universe?.construction == null) return
        val now = clock.monotonicMillis()
        val untilNextBoundary = legacyJobs.minOfOrNull { job ->
            minOf(job.remainingMillis, ((job.constructionStage + 1) * job.durationMillis / 4 - job.elapsedMillis).coerceAtLeast(1))
        } ?: 1_000L
        if (!force && lastConstructionPoll != Long.MIN_VALUE && now - lastConstructionPoll < minOf(30_000, untilNextBoundary)) return
        lastConstructionPoll = now
        val snapshot = state.snapshot
        applyHardwareAction(ExpeditionAction(UUID.randomUUID().toString(), snapshot.lastActionSeq + 1,
            snapshot.worldId, snapshot.worldEpoch, ExpeditionActionKind.ADVANCE_TIME,
            utcMillis = clock.utcMillis(), monotonicMillis = now, clockBootId = clock.bootId()))
    }
    private fun constructionUtc() = Math.addExact(clock.utcMillis(), state.constructionDemoOffsetMillis)
    private fun constructionMonotonic() = Math.addExact(clock.monotonicMillis(), state.constructionDemoOffsetMillis)
    @Synchronized fun advanceConstructionDemo(seconds: Long) {
        ensureWritable(); check(profile == "expedition-demo") { "施工快进仅用于独立演示档案" }
        require(seconds in 1..7200)
        check(state.phase in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST, DeviceSessionPhase.RESULT)) { "活动学习期间不能快进施工" }
        commit(state.copy(constructionDemoOffsetMillis = Math.addExact(state.constructionDemoOffsetMillis, Math.multiplyExact(seconds, 1000))))
        pollConstruction(force = true)
    }
    private fun freshSample() = sample.sequence > 0 && sample.bootId == clock.bootId() &&
        clock.monotonicMillis() - sample.sampledAtMonotonic in 0..lockCapabilities.maxSampleAgeMillis &&
        (sample.source == SensorSource.SIMULATED && profile == "expedition-demo" && lockCapabilities.simulated ||
            sample.source == SensorSource.HARDWARE && !lockCapabilities.simulated)
    private fun verifiedNow() = lockCapabilities.complete && freshSample() && sample.conditionsMet &&
        state.lockFlow.stage == LockFlowStage.VERIFIED && sample.commandId == state.lockFlow.commandId
    private fun refreshSimulatedObservation() {
        if (!lockCapabilities.simulated || sample.source != SensorSource.SIMULATED || simulationTimeout) return
        sample = sample.copy(sequence = sample.sequence + 1, sampledAtUtc = clock.utcMillis(),
            sampledAtMonotonic = clock.monotonicMillis(), bootId = clock.bootId())
        state = state.copy(sensors = sample)
    }
    /** Independent simulator latches, only reachable in the visibly isolated demo profile. */
    @Synchronized fun simulateSensors(occupancy: SlotOccupancy? = null, drawer: DrawerPosition? = null,
        bolt: BoltPosition? = null, fault: Boolean = false, timeout: Boolean = false) {
        ensureWritable(); check(profile == "expedition-demo" && lockCapabilities.simulated) { "当前档案没有模拟传感权限；不能伪造实物检测" }
        poll()
        simulationTimeout = timeout
        val changed = sample.copy(sequence = sample.sequence + 1, sampledAtUtc = clock.utcMillis(),
            sampledAtMonotonic = clock.monotonicMillis(), bootId = clock.bootId(), source = SensorSource.SIMULATED,
            occupancy = occupancy ?: sample.occupancy, drawer = drawer ?: sample.drawer, bolt = bolt ?: sample.bolt,
            commandId = if (bolt != null) state.lockFlow.commandId else sample.commandId, fault = fault)
        acceptSensorSample(changed)
    }
    /** Future sensor adapter entry; the phone never supplies this evidence through a task command. */
    @Synchronized fun acceptSensorSample(incoming: LockSensorSample) {
        ensureWritable()
        require(incoming.sequence > sample.sequence || incoming == sample) { "传感采样序号过期" }
        require(incoming.bootId == clock.bootId() && incoming.sampledAtMonotonic <= clock.monotonicMillis()) { "传感采样时钟或启动身份无效" }
        require(incoming.sampledAtMonotonic >= sample.sampledAtMonotonic) { "传感采样时间倒退，原可信状态保留" }
        require(incoming.source == SensorSource.SIMULATED && profile == "expedition-demo" && lockCapabilities.simulated ||
            incoming.source == SensorSource.HARDWARE && !lockCapabilities.simulated && lockCapabilities.complete) { "传感来源不被当前设备支持" }
        // Physical learning advances only through a fresh confirming sample, never through its delivery delay.
        // A bad sample cannot retrospectively turn the unconfirmed interval after the last good sample into credit.
        val brokenContinuity = incoming.source == SensorSource.HARDWARE && state.phase == DeviceSessionPhase.FOCUSING &&
            state.session?.currentSegmentMode == LockMode.LOCKBOX &&
            incoming.sampledAtMonotonic - sample.sampledAtMonotonic > lockCapabilities.maxSampleAgeMillis
        if (incoming != sample && incoming.source == SensorSource.HARDWARE) poll()
        sample = incoming
        state = state.copy(sensors = sample, sensorCapabilities = lockCapabilities)
        if (state.phase == DeviceSessionPhase.FOCUSING && (state.session?.rulesVersion ?: 0) >= 5 &&
            state.session?.currentSegmentMode == LockMode.LOCKBOX && (!verifiedNow() || brokenContinuity))
            pauseUnverified("放入、抽屉或锁定状态发生变化，学习已暂停；已确认成果保留")
        else {
            if (state.session?.settled == false && state.session?.currentSegmentMode == LockMode.LOCKBOX &&
                state.lockFlow.stage in setOf(LockFlowStage.WAITING_SLOT, LockFlowStage.WAITING_DRAWER, LockFlowStage.CHECKING_SLOT, LockFlowStage.UNKNOWN)) retryLockDetection()
            else pollLockFlow()
            if (incoming.source == SensorSource.HARDWARE && state.phase == DeviceSessionPhase.FOCUSING &&
                state.session?.currentSegmentMode == LockMode.LOCKBOX && verifiedNow()) advanceConfirmedPhysical()
            if (state.sensors != persisted.sensors) commit(state)
        }
    }
    private fun flow(stage: LockFlowStage, message: String, phase: DeviceSessionPhase = DeviceSessionPhase.PREPARING) {
        commit(changeFocus(state.copy(phase = phase, sensors = sample, sensorCapabilities = lockCapabilities,
            lockFlow = state.lockFlow.copy(stage = stage, message = message)), ExpeditionFocusState.PAUSED))
        anchor = clock.monotonicMillis(); fractionMillis = 0
    }
    private fun pauseUnverified(message: String) = flow(LockFlowStage.PAUSED_UNVERIFIED, message, DeviceSessionPhase.PAUSED)
    @Synchronized fun retryLockDetection() {
        ensureWritable()
        if (state.phase == DeviceSessionPhase.FOCUSING) poll()
        val session = requireNotNull(state.session) { "请先选择任务并开始专注航行" }
        check(!session.settled && session.rulesVersion >= 5 && session.currentSegmentMode == LockMode.LOCKBOX)
        if (!lockCapabilities.complete) {
            flow(LockFlowStage.UNSUPPORTED, "未接入独立放机槽、抽屉和锁舌检测，状态未知。可改为普通航行：每分钟 1 航能，核晶仅来自结束后的概率奇遇")
            return
        }
        refreshSimulatedObservation()
        if (!freshSample()) { flow(LockFlowStage.UNKNOWN, "检测状态未知或采样过期，请重新检测，或改为普通航行"); return }
        if (sample.fault || sample.occupancy == SlotOccupancy.FAULT || sample.drawer == DrawerPosition.FAULT || sample.bolt == BoltPosition.FAULT) {
            flow(LockFlowStage.FAULT, "传感器故障，未开始盒锁计时；请检查设备或改为普通航行"); return
        }
        if (sample.occupancy != SlotOccupancy.OCCUPIED) {
            flow(if (sample.occupancy == SlotOccupancy.EMPTY) LockFlowStage.WAITING_SLOT else LockFlowStage.UNKNOWN,
                if (sample.occupancy == SlotOccupancy.EMPTY) "放机槽为空，请放入手机后重新检测" else "放机槽状态未知，未开始计时"); return
        }
        if (sample.drawer != DrawerPosition.CLOSED) {
            flow(if (sample.drawer == DrawerPosition.OPEN) LockFlowStage.WAITING_DRAWER else LockFlowStage.UNKNOWN,
                if (sample.drawer == DrawerPosition.OPEN) "已检测到放入，请关闭抽屉" else "抽屉状态未知，未开始计时", DeviceSessionPhase.WAIT_DRAWER); return
        }
        val now = clock.monotonicMillis()
        // Persist intent before emitting a lock command; a command alone never counts as bolt feedback.
        commit(changeFocus(state.copy(phase = DeviceSessionPhase.LOCKING, sensors = sample,
            lockFlow = LockFlowState(LockFlowStage.LOCKING, "正在上锁，等待独立锁舌反馈", UUID.randomUUID().toString(), "LOCK",
                now, now + 5_000, sample.sequence)), ExpeditionFocusState.PAUSED))
        anchor = now; fractionMillis = 0
    }
    private fun pollLockFlow() {
        val flow = state.lockFlow
        if (flow.stage in setOf(LockFlowStage.LOCKING, LockFlowStage.UNLOCKING)) {
            val locking = flow.stage == LockFlowStage.LOCKING
            if (freshSample() && !sample.fault && sample.sequence > flow.commandAfterSequence &&
                sample.sampledAtMonotonic >= flow.commandStartedMonotonic && sample.commandId == flow.commandId &&
                (if (locking) sample.conditionsMet else sample.bolt == BoltPosition.UNLOCKED)) {
                if (locking) {
                    commit(changeFocus(state.copy(phase = DeviceSessionPhase.FOCUSING, sensors = sample,
                        lockFlow = flow.copy(stage = LockFlowStage.VERIFIED, message = "已检测到放入并确认锁定，盒锁计时已开始")), ExpeditionFocusState.FOCUSING))
                    anchor = clock.monotonicMillis(); verifiedAnchor = anchor; fractionMillis = 0
                } else {
                    var next = state.copy(sensors = sample, lockFlow = flow.copy(stage = LockFlowStage.UNLOCKED, message = "已确认解锁，可以取出手机"))
                    if (flow.ordinaryRequested && next.session?.settled == false) {
                        next = changeFocus(next.copy(phase = DeviceSessionPhase.FOCUSING), ExpeditionFocusState.FOCUSING)
                        anchor = clock.monotonicMillis(); fractionMillis = 0
                    }
                    commit(next)
                }
            } else if (clock.monotonicMillis() >= flow.commandDeadlineMonotonic) {
                val stage = if (locking) LockFlowStage.LOCK_TIMEOUT else LockFlowStage.UNLOCK_TIMEOUT
                val message = if (locking) "上锁执行超时，未获得锁定证据；请重试或改为普通航行" else "解锁未收到反馈，请重试应急取机并使用物理应急开锁；软件请求不代表已解锁"
                if (locking) this.flow(stage, message)
                else commit(state.copy(lockFlow = flow.copy(stage = stage, message = message)))
            } else if (locking && freshSample() && (sample.fault || sample.occupancy != SlotOccupancy.OCCUPIED || sample.drawer != DrawerPosition.CLOSED)) {
                this.flow(LockFlowStage.FAULT, "上锁期间检测条件变化，已停止计时；可重试或应急取机")
            }
        }
    }
    @Synchronized fun switchToOrdinary() {
        ensureWritable(); poll()
        val session = requireNotNull(state.session)
        check(!session.settled && session.rulesVersion >= 5) { "当前会话不能切换模式" }
        commit(changeFocus(state.copy(session = session.copy(currentSegmentMode = LockMode.UNLOCKED),
            phase = DeviceSessionPhase.PAUSED, lockFlow = state.lockFlow.copy(ordinaryRequested = true,
                message = "本次改为普通航行：每分钟 1 航能，核晶仅来自结束后的概率奇遇；任务盒锁偏好保持原值")), ExpeditionFocusState.PAUSED))
        fractionMillis = 0
        if (lockCapabilities.actuator && (sample.bolt != BoltPosition.UNLOCKED || state.lockFlow.command == "LOCK")) requestUnlock(false, ordinary = true)
        else {
            commit(changeFocus(state.copy(phase = DeviceSessionPhase.FOCUSING,
                lockFlow = LockFlowState(LockFlowStage.UNLOCKED, "已开始普通航行，每分钟 1 航能，核晶仅来自结束后的概率奇遇", ordinaryRequested = true)), ExpeditionFocusState.FOCUSING))
            anchor = clock.monotonicMillis()
        }
    }
    /** This request remains possible even when reward persistence is unavailable; it is not a success claim. */
    private fun requestUnlock(emergency: Boolean, ordinary: Boolean = false) {
        if (!emergency && state.lockFlow.stage == LockFlowStage.UNLOCKING) return
        if (!emergency && !ordinary && state.lockFlow.stage == LockFlowStage.UNLOCKED) return
        val now = clock.monotonicMillis()
        val flow = LockFlowState(if (lockCapabilities.actuator) LockFlowStage.UNLOCKING else LockFlowStage.UNSUPPORTED,
            if (lockCapabilities.actuator) "已请求解锁，等待锁舌反馈；必要时使用物理应急开锁" else "当前未连接开锁执行器；请直接取机或使用实体设备的应急开锁",
            UUID.randomUUID().toString(), "UNLOCK", now, now + 5_000, sample.sequence, ordinary, emergency)
        val next = state.copy(lockFlow = flow)
        if (storageFailure == null) runCatching { commit(next) }.onFailure { state = persisted.copy(lockFlow = flow) }
        else state = persisted.copy(lockFlow = flow)
    }
    @Synchronized fun emergencyUnlock() {
        try {
            if (storageFailure == null) {
                poll()
                if (state.session?.settled == false) flow(LockFlowStage.PAUSED_UNVERIFIED, "已暂停学习，正在请求应急取机", DeviceSessionPhase.PAUSED)
            }
        } catch (failure: Exception) {
            if (storageFailure == null) storageFailure = failure.message ?: "会话保存未完成；应急开锁请求仍继续"
        } finally { requestUnlock(emergency = true) }
    }
    @Synchronized fun poll() {
        if (storageFailure != null) return
        val now = clock.monotonicMillis(); val delta = (now - anchor).coerceAtLeast(0); anchor = now
        val wasFocusing = state.phase == DeviceSessionPhase.FOCUSING
        pollConstruction()
        refreshSimulatedObservation()
        pollLockFlow()
        when (state.phase) {
            DeviceSessionPhase.FOCUSING -> {
                if ((state.session?.rulesVersion ?: 0) >= 5 && state.session?.currentSegmentMode == LockMode.LOCKBOX && !verifiedNow()) {
                    pauseUnverified("检测状态失去可靠性，已暂停；请重新检测或改为普通航行")
                } else if (wasFocusing) {
                    if ((state.session?.rulesVersion ?: 0) >= 5 && state.session?.currentSegmentMode == LockMode.LOCKBOX && sample.source == SensorSource.HARDWARE)
                        advanceConfirmedPhysical()
                    else advanceEffective(delta)
                }
            }
            DeviceSessionPhase.PAUSED -> {
                state = state.copy(pausedMillis = (state.pausedMillis + delta).coerceAtMost(300_000))
                if (state.pausedMillis >= 300_000) finish(SessionEndReason.PAUSE_LIMIT)
                else if (state.pausedMillis - persisted.pausedMillis >= 60_000) commit(state)
            }
            DeviceSessionPhase.REST -> {
                state = state.copy(restMillis = (state.restMillis + delta).coerceAtMost(300_000))
                if (state.restMillis >= 300_000) idle()
            }
            else -> Unit
        }
    }
    private fun advanceConfirmedPhysical() {
        val confirmedEnd = sample.sampledAtMonotonic
        val delta = (confirmedEnd - verifiedAnchor).coerceAtLeast(0)
        if (delta == 0L) return
        verifiedAnchor = confirmedEnd
        val endUtc = clock.utcMillis() - (clock.monotonicMillis() - confirmedEnd)
        advanceEffective(delta, intervalEndMonotonic = confirmedEnd, intervalEndUtc = endUtc)
    }
    private fun advanceEffective(delta: Long, simulated: Boolean = false,
        intervalEndMonotonic: Long = clock.monotonicMillis(), intervalEndUtc: Long = clock.utcMillis()) {
        val session = state.session ?: return
        val previousFraction = fractionMillis
        val elapsed = Math.addExact(previousFraction, delta)
        val seconds = minOf(elapsed / 1000, session.plannedSeconds - session.effectiveSeconds)
        fractionMillis = elapsed % 1000
        if (seconds == 0L) return
        // The last partial second belongs to the effective interval, not the poll's arrival time.
        // In particular, a late poll must end at the planned target rather than at "now".
        val realStartUtc = intervalEndUtc - (if (simulated) 0 else delta) - previousFraction
        val realStartMonotonic = intervalEndMonotonic - (if (simulated) 0 else delta) - previousFraction
        val previous = session.segments.lastOrNull()
        val demo = profile == "expedition-demo"
        // Accelerated seconds have their own continuous timeline in the isolated demo profile.
        val startUtc = if (demo) previous?.endedAtUtc
            ?: maxOf(realStartUtc, state.sessions.lastOrNull()?.segments?.lastOrNull()?.endedAtUtc ?: realStartUtc)
            else realStartUtc
        val startMonotonic = if (demo && previous != null)
            previous.monotonicStartMillis + (requireNotNull(previous.endedAtUtc) - requireNotNull(previous.startedAtUtc))
            else realStartMonotonic
        val verified = session.rulesVersion >= 5 && session.currentSegmentMode == LockMode.LOCKBOX && verifiedNow()
        val segments = appendEffectiveSegments(session, startUtc, startMonotonic, seconds, verified)
        state = state.copy(session = session.copy(effectiveSeconds = session.effectiveSeconds + seconds, segments = segments,
            verifiedLockSeconds = session.verifiedLockSeconds + if (verified) seconds else 0,
            verificationSource = if (verified) sample.source.name else session.verificationSource))
        if (state.session!!.effectiveSeconds >= session.plannedSeconds) finish(SessionEndReason.TARGET_REACHED)
        else if (state.session!!.effectiveSeconds - state.session!!.committedEffectiveSeconds >= 60) checkpoint()
    }
    private fun appendEffectiveSegments(session: FocusSession, startUtc: Long, startMonotonic: Long, seconds: Long, verified: Boolean): List<FocusSegment> {
        val segments = session.segments.toMutableList()
        val zone = ZoneId.of(session.timezone)
        val endUtc = Math.addExact(startUtc, Math.multiplyExact(seconds, 1000))
        var cursor = startUtc
        var assignedSeconds = 0L
        while (cursor < endUtc) {
            val day = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
            val midnight = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val partEnd = minOf(endUtc, midnight)
            // Cumulative rounding assigns each whole second once, even for a fractional midnight.
            val cumulativeSeconds = (partEnd - startUtc) / 1000
            val partSeconds = cumulativeSeconds - assignedSeconds
            val previous = segments.lastOrNull()
            if (previous?.localDate == day.toString() && previous.endedAtUtc == cursor && previous.lockVerified == verified) {
                segments[segments.lastIndex] = previous.copy(effectiveSeconds = previous.effectiveSeconds + partSeconds, endedAtUtc = partEnd,
                    verifiedLockSeconds = previous.verifiedLockSeconds + if (verified) partSeconds else 0)
            } else {
                segments += FocusSegment("${session.sessionId}:${segments.size}", segments.size, partSeconds,
                    startedAtUtc = cursor, endedAtUtc = partEnd, localDate = day.toString(),
                    monotonicStartMillis = startMonotonic + cursor - startUtc,
                    verifiedLockSeconds = if (verified) partSeconds else 0, lockVerified = verified,
                    verificationSource = if (verified) sample.source.name else "UNKNOWN")
            }
            assignedSeconds = cumulativeSeconds
            cursor = partEnd
        }
        check(assignedSeconds == seconds)
        return segments
    }
    private fun withCheckpoint(value: ExpeditionDeviceState): ExpeditionDeviceState {
        val session = value.session ?: return value
        if (session.effectiveSeconds == session.committedEffectiveSeconds && session.verifiedLockSeconds == session.committedVerifiedLockSeconds) return value
        val committed = session.copy(committedEffectiveSeconds = session.effectiveSeconds,
            committedVerifiedLockSeconds = session.verifiedLockSeconds)
        val source = value.snapshot.v5?.study?.sources?.get(committed.sessionId) ?: value.snapshot.focus.sources[committed.sessionId]
        return transition(value.copy(session = committed), ExpeditionActionKind.CREDIT_FOCUS,
            FocusCheckpoint(committed.sessionId, committed.committedEffectiveSeconds, committed.taskId, committed.taskTitle,
                committed.taskPath.joinToString(" / "), committed.listName.orEmpty(),
                occurrenceId = if (source != null) source.occurrenceId else committed.occurrenceId.takeIf { committed.rulesVersion >= 4 },
                cumulativeVerifiedLockSeconds = committed.verifiedLockSeconds,
                projectId = if (source != null) source.projectId else committed.projectId,
                companionId = if (source != null) source.companionId else committed.companionId,
                rewardRulesVersion = committed.rulesVersion,
                voyageGoalId = if (source != null) source.voyageGoalId else committed.voyageGoalId,
                utcMillis = committed.segments.lastOrNull()?.endedAtUtc ?: clock.utcMillis(),
                effectiveDateSeconds = if (committed.rulesVersion >= 5) committed.segments.filter { it.localDate != null }
                    .groupBy { requireNotNull(it.localDate) }.mapValues { (_, segments) -> segments.sumOf { it.effectiveSeconds } } else emptyMap()))
    }
    @Synchronized fun checkpoint() { ensureWritable(); commit(withCheckpoint(state)) }
    @Synchronized fun advanceDemo(seconds: Long) {
        ensureWritable(); check(profile == "expedition-demo") { "仅演示档案允许快进" }; require(seconds in 1..7200)
        check(state.phase == DeviceSessionPhase.FOCUSING); poll(); if (state.phase == DeviceSessionPhase.FOCUSING) advanceEffective(seconds * 1000, simulated = true)
    }
    @Synchronized fun pause() { ensureWritable(); poll(); check(state.phase == DeviceSessionPhase.FOCUSING); commit(changeFocus(withCheckpoint(state).copy(phase = DeviceSessionPhase.PAUSED), ExpeditionFocusState.PAUSED)) }
    @Synchronized fun resume() {
        ensureWritable(); check(state.phase == DeviceSessionPhase.PAUSED); poll()
        if (state.phase != DeviceSessionPhase.PAUSED) return
        check(!lockCapabilities.actuator || state.lockFlow.command != "UNLOCK" || state.lockFlow.stage == LockFlowStage.UNLOCKED) {
            "解锁尚未确认，请等待锁舌反馈或重试应急取机；不能直接恢复计时"
        }
        if ((state.session?.rulesVersion ?: 0) >= 5 && state.session?.currentSegmentMode == LockMode.LOCKBOX) retryLockDetection()
        else commit(changeFocus(state.copy(phase = DeviceSessionPhase.FOCUSING), ExpeditionFocusState.FOCUSING))
        anchor = clock.monotonicMillis()
    }
    @Synchronized fun end() {
        try {
            ensureWritable(); poll()
            if (state.session != null && state.phase !in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.RESULT, DeviceSessionPhase.REST)) finish(SessionEndReason.EARLY_END)
        } finally { if (state.session?.lockRequested == true && (storageFailure != null || state.lockFlow.command != "UNLOCK")) requestUnlock(emergency = false) }
    }
    private fun finish(reason: SessionEndReason) {
        val credited = withCheckpoint(state)
        val session = requireNotNull(credited.session).copy(settled = true, endReason = reason, lockFlowEligible = false)
        if (!enableV6Migration) {
            // Compatibility harness only. The product never opts out of V6's single-step REST flow.
            commit(changeFocus(credited.copy(phase = DeviceSessionPhase.RESULT, session = session,
                sessions = credited.sessions.filterNot { it.sessionId == session.sessionId } + session), ExpeditionFocusState.RESULT))
            fractionMillis = 0; focusConfirmation = null
            if (session.lockRequested) requestUnlock(emergency = false)
            return
        }
        if (state.receipts.any { it.sessionId == session.sessionId }) return
        val contributions = credited.snapshot.v6?.universe?.contributions.orEmpty().filter { it.source.sessionId == session.sessionId }
        val universe = credited.snapshot.v6?.universe
        val bodyIds = if (universe == null) emptyList() else contributions.flatMap { c ->
            (c.startUnit / V6Universe.PLANET_UNITS until c.endUnit / V6Universe.PLANET_UNITS).map { V6Universe.planet(universe, it).id } +
                (c.startUnit / V6Universe.ASTEROID_UNITS until c.endUnit / V6Universe.ASTEROID_UNITS).map { V6Universe.asteroid(universe, it).id }
        }.distinct()
        val receipt = FocusVoyageReceipt(session.sessionId, session.taskTitle, clock.utcMillis(),
            session.committedEffectiveSeconds, session.committedEffectiveSeconds - session.committedVerifiedLockSeconds,
            session.committedVerifiedLockSeconds, session.committedEffectiveSeconds * 2 + session.committedVerifiedLockSeconds,
            (((credited.snapshot.v5?.lockResources?.totalVerifiedSeconds ?: session.committedVerifiedLockSeconds) - session.committedVerifiedLockSeconds) % 1500 + session.committedVerifiedLockSeconds) / 1500, reason,
            session.voyageGoalId, if (session.voyageGoalId == "deep_echo") session.committedVerifiedLockSeconds else session.committedEffectiveSeconds,
            celestialIds = bodyIds, surveySeconds = if(session.rulesVersion < 6) session.committedEffectiveSeconds else contributions.sumOf { it.endUnit - it.startUnit } / 2,
            rewardRulesVersion = session.rulesVersion)
        commit(changeFocus(credited.copy(phase = DeviceSessionPhase.REST, restMillis = 0, page = DevicePage.STUDY, session = session,
            receipts = credited.receipts + receipt,
            sessions = credited.sessions.filterNot { it.sessionId == session.sessionId } + session), ExpeditionFocusState.REST))
        anchor = clock.monotonicMillis()
        fractionMillis = 0; focusConfirmation = null
        if (session.lockRequested) requestUnlock(emergency = false)
    }
    @Synchronized fun rest() { ensureWritable(); if (state.phase == DeviceSessionPhase.REST) return; check(state.phase == DeviceSessionPhase.RESULT); commit(changeFocus(state.copy(phase = DeviceSessionPhase.REST, restMillis = 0), ExpeditionFocusState.REST)); anchor = clock.monotonicMillis() }
    @Synchronized fun idle() { ensureWritable(); check(state.phase in setOf(DeviceSessionPhase.REST, DeviceSessionPhase.RESULT)); commit(changeFocus(state.copy(phase = DeviceSessionPhase.IDLE, session = null, sessionTask = null, restMillis = 0), ExpeditionFocusState.IDLE)) }
    @Synchronized fun settleRecovery() { ensureWritable(); check(state.phase == DeviceSessionPhase.RECOVERY); finish(SessionEndReason.POWER_LOSS) }
    @Synchronized fun reboot() {
        val loaded = try {
            requireNotNull(store.read()).also { validate(it, legacy = it.snapshot.rulesVersion == 2) }
        } catch (e: Exception) {
            storageFailure = e.message ?: "设备存档未能重新读取"; anchor = clock.monotonicMillis(); fractionMillis = 0
            throw e
        }
        state = loaded; persisted = loaded; storageFailure = null; queueTransaction = null
        held = null; focusConfirmation = null; bootRecoveryPending = true; completeBootRecovery()
    }
    @Synchronized fun setQueue(tasks: List<ExpeditionTask>, revision: Long, taskRevision: Long = revision, queueDate: String? = null) {
        ensureWritable(); require(tasks.size <= 50 && tasks.map { it.occurrenceId }.distinct().size == tasks.size)
        require(revision >= state.queueRevision) { "队列版本已过期" }
        if (revision == state.queueRevision) require(tasks == state.taskQueue) { "同一队列版本内容冲突" }
        else commit(queueState(tasks, revision, taskRevision, queueDate))
    }
    private fun queueState(tasks: List<ExpeditionTask>, revision: Long, taskRevision: Long, queueDate: String?): ExpeditionDeviceState {
        val idle = state.phase in setOf(DeviceSessionPhase.IDLE, DeviceSessionPhase.REST)
        val selected = state.selectedOccurrenceId?.takeIf { id -> tasks.any { it.occurrenceId == id } }
            ?: tasks.firstOrNull()?.occurrenceId
        val selectedTask = tasks.find { it.occurrenceId == selected }
        val oldTask = state.taskQueue.find { it.occurrenceId == selected }
        val changedPreference = selected != state.selectedOccurrenceId || selectedTask?.lockRequired != oldTask?.lockRequired
        return state.copy(taskQueue = tasks, queueRevision = revision, lastTaskRevision = taskRevision, queueDate = queueDate,
            queueSyncedAt = clock.utcMillis(), plannedSeconds = if (idle && selectedTask != null && selectedTask != oldTask) selectedTask.plannedMinutes * 60L else state.plannedSeconds, selectedOccurrenceId = if (idle) selected else state.selectedOccurrenceId,
            selectedLockMode = if (idle && changedPreference) { if (selectedTask?.lockRequired != false) LockMode.LOCKBOX else LockMode.UNLOCKED } else state.selectedLockMode)
    }
    @Synchronized fun beginQueueTransaction(manifest: QueueTransactionManifest) {
        ensureWritable()
        val s = state.snapshot
        require(manifest.deviceId == s.deviceId && manifest.worldId == s.worldId && manifest.worldEpoch == s.worldEpoch) { "队列所属设备或世界不匹配" }
        require(manifest.id.isNotBlank() && manifest.count in 0..50 && manifest.sha256.matches(Regex("[a-f0-9]{64}")))
        require(manifest.revision >= state.queueRevision && manifest.taskRevision >= 0)
        state.lastQueueTransaction?.manifest?.takeIf { it.id == manifest.id }?.let { require(it == manifest) { "队列事务身份冲突" }; return }
        if (manifest.revision == state.queueRevision) error("队列版本已经使用，原列表保留")
        val existing = queueTransaction
        if (existing?.manifest?.id == manifest.id) require(existing.manifest == manifest) { "队列事务身份冲突" }
        else queueTransaction = QueueTransactionBuffer(manifest, clock.monotonicMillis())
    }
    @Synchronized fun receiveQueueItem(item: QueueTransactionItem) {
        ensureWritable()
        state.lastQueueTransaction?.manifest?.takeIf { it.id == item.transactionId }?.let { committed ->
            require(item.index in 0 until committed.count && state.taskQueue[item.index] == item.task) { "已提交队列重发内容冲突" }; return
        }
        val buffer = requireNotNull(queueTransaction) { "请先开始完整队列事务" }
        require(clock.monotonicMillis() - buffer.startedMonotonic <= 30_000) { "队列接收超时，原列表保留" }
        buffer.add(item)
    }
    @Synchronized fun commitQueueTransaction(transactionId: String): QueueTransactionReceipt {
        ensureWritable()
        state.lastQueueTransaction?.takeIf { it.manifest.id == transactionId }?.let { return it }
        val buffer = requireNotNull(queueTransaction) { "队列事务不存在，原列表保留" }
        require(buffer.manifest.id == transactionId && clock.monotonicMillis() - buffer.startedMonotonic <= 30_000)
        val tasks = buffer.complete(); val manifest = buffer.manifest
        require(manifest.revision > state.queueRevision)
        val receipt = QueueTransactionReceipt(manifest)
        commit(queueState(tasks, manifest.revision, manifest.taskRevision, manifest.queueDate).copy(lastQueueTransaction = receipt))
        queueTransaction = null
        return receipt
    }
    @Synchronized fun acknowledge(revision: Long) {
        require(revision in 0..persisted.snapshot.revision)
        // Link calls this only after the complete snapshot, sessions and journal commit to Room.
        // Recovery/action replay uses snapshot.receipts; the older acknowledged journal is diagnostic.
        val acknowledged = maxOf(revision, persisted.acknowledgedRevision)
        val retained = state.journal.filter { it.revision <= acknowledged }
            .takeLast(ExpeditionSnapshotTransport.RETAINED_ACKNOWLEDGED_JOURNAL).toSet()
        val journal = state.journal.filter { it.revision > acknowledged || it in retained }
        if (acknowledged > persisted.acknowledgedRevision || journal != state.journal)
            commit(state.copy(acknowledgedRevision = acknowledged, journal = journal))
    }
    @Synchronized fun durableState(): ExpeditionDeviceState = persisted
    @Synchronized fun exportBackup(): String = expeditionJson.encodeToString(persisted)
    @Synchronized fun validateBackup(payload: String, expectedSha: String): ExpeditionDeviceState {
        require(expeditionSha(payload.toByteArray(Charsets.UTF_8)) == expectedSha) { "备份校验失败" }
        val restored = expeditionJson.decodeFromString<ExpeditionDeviceState>(payload); validate(restored, legacy = persisted.snapshot.rulesVersion == 2)
        require(restored.snapshot.worldId == persisted.snapshot.worldId && restored.snapshot.worldEpoch == persisted.snapshot.worldEpoch && restored.snapshot.controllerId == persisted.snapshot.controllerId) { "不支持合并或迁移其他探索世界" }
        require(restored.snapshot.revision >= persisted.snapshot.revision) { "备份较旧，不能覆盖更新的设备世界" }
        if (restored.snapshot.revision == persisted.snapshot.revision) require(restored == persisted) { "同修订号的备份内容冲突" }
        return restored
    }
    @Synchronized fun restoreBackup(payload: String, expectedSha: String, transactionId: String? = null) {
        val restored = validateBackup(payload, expectedSha)
        commit(restored.copy(restoreTransactionId = transactionId))
        if (!bootRecoveryPending) recoverLoaded()
    }
}
