package com.example.studyrpg.expedition.runtime

import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.studyrpg.feature.device.FocusAccessorySyncCoordinator
import com.example.studyrpg.feature.device.RoomSyncAdapter
import com.example.studyrpg.app.AppController
import com.example.studyrpg.core.model.LockMode
import com.example.studyrpg.expedition.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.encodeToString

class AndroidExpeditionClock : ExpeditionClock {
    override fun monotonicMillis() = SystemClock.elapsedRealtime()
    override fun utcMillis() = System.currentTimeMillis()
    override fun bootId(): String = bootIdentity
    companion object {
        // Linux boot identity is stable across process death, but changes on a device restart.
        private val bootIdentity = runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }
            .getOrElse { "process-${UUID.randomUUID()}" }
    }
}

class ExpeditionController(val tasksHost: AppController) : ViewModel() {
    var deviceState by mutableStateOf<ExpeditionDeviceState?>(null); private set
    var mirror by mutableStateOf<ExpeditionSnapshot?>(null); private set
    var content by mutableStateOf<ExpeditionContent?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    var busy by mutableStateOf(false); private set
    var connected by mutableStateOf(true); private set
    var focusConfirmation by mutableStateOf<String?>(null); private set
    var storageFailure by mutableStateOf<String?>(null); private set
    var queueSyncStatus by mutableStateOf(QueueSyncStatus.PENDING); private set
    var queueSyncError by mutableStateOf<String?>(null); private set
    var lastSyncAt by mutableStateOf<Long?>(null); private set
    var proposals by mutableStateOf<List<BaseProposal>>(emptyList()); private set
    val deviceUiState: DeviceUiState? get() = deviceState?.let { state ->
        DeviceUiState(state.snapshot, state.page, state.taskQueue, state.phase, state.session, state.plannedSeconds,
            state.selectedOccurrenceId, state.selectedLockMode, focusConfirmation, storageFailure ?: notice ?: queueSyncError ?: state.snapshot.message,
            queueSyncStatus, state.taskCompletions.lastOrNull { it.sessionId == state.session?.sessionId },
            state.lowMotion || tasksHost.state.lowMotion, state.queueSyncedAt,
            state.lockFlow, state.sensors, state.sensorCapabilities, state.receipts)
    }
    override fun onCleared() {
        if (tasksHost.profile == "expedition-first") tasksHost.clearFocusAccessorySynchronizer()
        super.onCleared()
    }
    private lateinit var device: ExpeditionDevice
    private lateinit var link: ExpeditionLink
    private lateinit var backup: ExpeditionBackup
    private val roomMirror = ExpeditionMirror(tasksHost.db, tasksHost.profile)
    private val completionInbox = ExpeditionTaskCompletionInbox(tasksHost.db)
    private val proposalStore = ExpeditionBaseProposalStore(tasksHost.db)
    private val mutex = Mutex()
    private var ticker: Job? = null
    private var queueObserver: Job? = null
    private var synchronizedState: ExpeditionDeviceState? = null
    init {
        viewModelScope.launch {
            mutex.withLock {
                try { openAndSynchronizeLocked() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    error = "探索档案未能打开，原文件已保留：${e.message}"
                    if (::device.isInitialized) refresh()
                }
            }
        }
    }
    /** Called under mutex both at first open and after an interrupted restore or failed initialization. */
    private suspend fun openAndSynchronizeLocked() {
        while (!tasksHost.state.loaded) {
            tasksHost.state.error?.let { kotlin.error(it) }
            delay(50)
        }
        withContext(Dispatchers.IO) {
            if (!::device.isInitialized) {
                val loadedContent = ExpeditionContent.parse(tasksHost.context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { it.readText() })
                val deviceDirectory = File(tasksHost.context.filesDir, "device-${tasksHost.profile}")
                val store = AtomicExpeditionStore(deviceDirectory)
                ExpeditionBackup.seedUnreadableDeviceFromPending(tasksHost.profile,
                    File(tasksHost.context.filesDir, "backup-${tasksHost.profile}"), deviceDirectory, tasksHost.backup, loadedContent, store)
                store.read()?.takeIf { it.snapshot.rulesVersion in setOf(2, 4) }?.let { previous -> archiveBeforeV5(previous) }
                device = ExpeditionDevice(loadedContent, store,
                    AndroidExpeditionClock(), tasksHost.profile, tasksHost.controllerId, deferBootRecovery = true)
                content = loadedContent
            }
            if (!::link.isInitialized) link = ExpeditionLink(device)
            if (!::backup.isInitialized) backup = ExpeditionBackup(tasksHost.profile,
                File(tasksHost.context.filesDir, "backup-${tasksHost.profile}"), tasksHost.backup, device)
            backup.recoverPending()
            device.durableState().takeIf { it.snapshot.rulesVersion in setOf(2, 4) }?.let { archiveBeforeV5(it) }
            device.completeBootRecovery()
            link.connect(); connected = true
            synchronizeLocked()
            backup.finishRestore()
        }
        if (tasksHost.profile == "expedition-first") {
            val accessory = FocusAccessorySyncCoordinator(requireNotNull(tasksHost.runtime).gateway, tasksHost.db,
                tasksHost.tasks, RoomSyncAdapter(tasksHost.db, tasksHost.tasks), device)
            tasksHost.registerFocusAccessorySynchronizer(
                synchronizer = {
                    mutex.withLock {
                        val result = withContext(Dispatchers.IO) {
                            accessory.synchronize().also { synchronizeLocked() }
                        }
                        refresh()
                        result
                    }
                },
                completionPoller = {
                    mutex.withLock { withContext(Dispatchers.IO) { accessory.pollTaskCompletions() } }
                },
            )
        }
        error = null
        refresh()
        ensureTickerLocked()
        ensureQueueObserverLocked()
    }
    private suspend fun archiveBeforeV5(previous: ExpeditionDeviceState) {
        val deviceData = expeditionJson.encodeToString(previous)
        val taskData = tasksHost.backup.exportBytes().toString(Charsets.UTF_8)
        val bundle = ExpeditionProfileBackup(profile = tasksHost.profile, device = deviceData,
            deviceSha256 = expeditionSha(deviceData.toByteArray(Charsets.UTF_8)), tasks = taskData,
            tasksSha256 = expeditionSha(taskData.toByteArray(Charsets.UTF_8)))
        val directory = File(tasksHost.context.filesDir, "backup-${tasksHost.profile}")
        check(directory.isDirectory || directory.mkdirs())
        val bundleBytes = expeditionJson.encodeToString(bundle).toByteArray(Charsets.UTF_8)
        val target = File(directory, "before-v5-${expeditionSha(bundleBytes)}.json")
        if (target.exists()) {
            val saved = expeditionJson.decodeFromString<ExpeditionProfileBackup>(target.readText(Charsets.UTF_8))
            require(saved.profile == bundle.profile && saved.deviceSha256 == bundle.deviceSha256 && saved.tasksSha256 == bundle.tasksSha256 &&
                expeditionSha(saved.device.toByteArray(Charsets.UTF_8)) == saved.deviceSha256 &&
                expeditionSha(saved.tasks.toByteArray(Charsets.UTF_8)) == saved.tasksSha256) { "迁移前完整备份校验失败" }
            return
        }
        val pending = File(directory, "before-v5.pending")
        FileOutputStream(pending).use { it.write(bundleBytes); it.fd.sync() }
        check(pending.renameTo(target)) { "无法保存迁移前完整备份，原档案未修改" }
    }
    private fun ensureQueueObserverLocked() {
        if (queueObserver?.isActive == true) return
        queueObserver = viewModelScope.launch {
            tasksHost.db.dao().observeMeta("taskRevision").distinctUntilChanged().collect {
                mutex.withLock {
                    queueSyncStatus = QueueSyncStatus.PENDING
                    if (!connected || error != null) return@withLock
                    try { withContext(Dispatchers.IO) { synchronizeLocked() } }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { queueSyncStatus = QueueSyncStatus.ERROR; queueSyncError = e.message }
                    refresh()
                }
            }
        }
    }
    /** A failed initialization must not permanently consume the only coroutine that can start polling. */
    private fun ensureTickerLocked() {
        if (ticker?.isActive == true) return
        ticker = viewModelScope.launch {
            var ticks = 0
            while (isActive) {
                delay(250)
                mutex.withLock {
                    if (error != null || !::device.isInitialized || !::link.isInitialized) return@withLock
                    try {
                        withContext(Dispatchers.IO) {
                            device.poll()
                            if (++ticks % 12 == 0 && connected) synchronizeLocked()
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { notice = e.message }
                    refresh()
                }
            }
        }
    }
    private fun refresh() {
        deviceState = device.state
        storageFailure = device.storageFailure
        focusConfirmation = device.confirmationLabel()
    }
    private suspend fun synchronizeLocked() {
        check(connected) { "模拟连接已断开，设备进度与任务确认已保留" }
        // Persist learning history before acknowledging any task completion. A lost response can safely replay.
        if (device.durableState() != synchronizedState) {
            val raw = link.fetchRaw()
            val confirmed = roomMirror.accept(raw)
            mirror = confirmed
            link.acknowledge(confirmed.revision)
            synchronizedState = device.durableState()
        }
        device.durableState().taskCompletions.filter { it.status == TaskCompletionStatus.PENDING }.forEach { event ->
            val result = completionInbox.accept(event)
            link.acknowledgeTaskCompletion(result)
        }
        proposals = proposalStore.all()
        if (device.state.phase in setOf(com.example.studyrpg.core.model.DeviceSessionPhase.IDLE, com.example.studyrpg.core.model.DeviceSessionPhase.REST) &&
            device.state.snapshot.scene == ExpeditionScene.BASE) {
            proposals.filter { it.status == BaseProposalStatus.PENDING &&
                (it.kind !in setOf(ExpeditionActionKind.CRAFT, ExpeditionActionKind.EQUIP) || device.state.snapshot.active == null) }.forEach { proposal ->
                proposalStore.put(link.applyBaseProposal(proposal))
            }
            proposals = proposalStore.all()
        }
        try { synchronizeQueueLocked() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            // An oversized or conflicting task queue must not make an otherwise healthy device save unusable.
            queueSyncStatus = QueueSyncStatus.ERROR; queueSyncError = e.message
        }
        if (device.durableState() != synchronizedState) {
            mirror = roomMirror.accept(link.fetchRaw())
            link.acknowledge(requireNotNull(mirror).revision)
            synchronizedState = device.durableState()
        }
        lastSyncAt = System.currentTimeMillis()
    }
    private suspend fun synchronizeQueueLocked(force: Boolean = false) {
        if (tasksHost.profile == "expedition-first") return
        val date = LocalDate.now(ZoneId.of("Asia/Shanghai"))
        val current = device.durableState()
        val revision = tasksHost.tasks.taskRevision()
        if (!force && current.lastTaskRevision == revision && current.queueDate == date.toString()) {
            queueSyncStatus = QueueSyncStatus.SYNCED; queueSyncError = null; return
        }
        queueSyncStatus = QueueSyncStatus.PENDING
        try {
            val queue = tasksHost.tasks.deviceQueue(50, date)
            val items = queue.items.map { ExpeditionTask(it.occurrenceId, it.nodeId, it.title,
                it.ancestorPath.split(" / ").filter(String::isNotBlank), it.listName, it.taskRevision,
                it.completionVersion, it.scheduledDate, it.lockRequired, it.projectId, it.companionId, it.voyageGoalId, it.plannedMinutes) }
            // Queue transport revisions are independent from task edits: a date rollover can change items without an edit.
            link.sendQueue(items, Math.addExact(current.queueRevision, 1), queue.taskRevision, date.toString())
            tasksHost.tasks.markQueueSynced(queue)
            queueSyncStatus = QueueSyncStatus.SYNCED; queueSyncError = null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { queueSyncStatus = QueueSyncStatus.ERROR; queueSyncError = e.message; throw e }
    }
    private fun requireOperational() {
        check(error == null && (!::backup.isInitialized || !backup.hasPendingRestore())) { "档案恢复尚未完成，当前操作已停止；请先重试恢复" }
        check(::device.isInitialized) { "设备档案尚未就绪" }
    }
    private fun operation(message: String? = null, recoveryOperation: Boolean = false, work: suspend () -> Unit) {
        viewModelScope.launch {
            mutex.withLock {
                busy = true
                try { withContext(Dispatchers.IO) { if (!recoveryOperation) requireOperational(); work() }; if (message != null) notice = message }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    notice = e.message ?: "操作未完成"
                    if (::backup.isInitialized && backup.hasPendingRestore()) error = "完整档案恢复尚未完成，已停止计时与操作：${e.message}"
                }
                finally { if (::device.isInitialized) refresh(); busy = false }
            }
        }
    }
    fun input(button: GameButton, phase: ButtonPhase) {
        val eventMillis = SystemClock.elapsedRealtime()
        operation { device.input(button, phase, eventMillis) }
    }
    fun start(minutes: Long, locked: Boolean, selectedOccurrence: String?) = operation {
        device.start(Math.multiplyExact(minutes, 60), if (locked) LockMode.LOCKBOX else LockMode.UNLOCKED, selectedOccurrence)
    }
    fun page(page: DevicePage) = operation { device.selectPage(page) }
    fun openRegionMenu(regionId: Int) = operation { device.selectPage(DevicePage.EXPLORE, regionId) }
    fun selectTask(occurrenceId: String?) = operation { device.selectTask(occurrenceId) }
    fun configureFocus(minutes: Long, locked: Boolean) = operation {
        device.configureFocus(Math.multiplyExact(minutes, 60), if (locked) LockMode.LOCKBOX else LockMode.UNLOCKED)
    }
    fun startSelected() = operation { device.startSelected(); notice = null }
    fun completeTask() = operation {
        val event = device.confirmTaskCompleted()
        notice = event.message
        if (connected) { synchronizeLocked(); notice = device.state.taskCompletions.lastOrNull { it.eventId == event.eventId }?.message }
    }
    fun continueTask() = operation { device.continueTask() }
    fun lowMotion(enabled: Boolean) = operation { device.setLowMotion(enabled) }
    fun deviceInput(input: DeviceInput, targetId: String? = null) = operation { notice = device.deviceInput(input, targetId)?.result?.message }
    fun selectOption(optionId: String) = operation {
        val s = device.state.snapshot
        notice = device.applyHardwareAction(ExpeditionAction(UUID.randomUUID().toString(), s.lastActionSeq + 1, s.worldId,
            s.worldEpoch, ExpeditionActionKind.SELECT_OPTION, optionId = optionId)).result.message
    }
    fun action(action: ExpeditionAction) = operation { notice = device.applyHardwareAction(action).result.message }
    fun v6(command: String, targetId: String? = null, itemId: String? = null, slot: Int? = null) = operation {
        val s = device.state.snapshot
        notice = device.applyHardwareAction(ExpeditionAction(UUID.randomUUID().toString(), s.lastActionSeq + 1, s.worldId,
            s.worldEpoch, ExpeditionActionKind.V6_COMMAND, optionId = command, targetId = targetId, itemId = itemId, slot = slot)).result.message
        if (connected && (command != "adventure" || device.state.snapshot.v6?.voyage == null)) synchronizeLocked()
    }
    fun gameAction(kind: ExpeditionActionKind, expeditionId: Int? = null, commissionType: CommissionType? = null,
        slot: Int? = null, itemId: String? = null, targetId: String? = null, equipment: Equipment? = null) = operation {
        val s = device.state.snapshot
        notice = device.applyHardwareAction(ExpeditionAction(UUID.randomUUID().toString(), s.lastActionSeq + 1, s.worldId,
            s.worldEpoch, kind, expeditionId = expeditionId, commissionType = commissionType, slot = slot,
            itemId = itemId, targetId = targetId, equipment = equipment)).result.message
    }
    fun submitProposal(kind: ExpeditionActionKind, equipment: Equipment? = null, slot: Int? = null, itemId: String? = null) = operation {
        require(kind in baseProposalKinds)
        val snapshot = requireNotNull(mirror) { "先连接设备取得基地状态，再准备方案" }
        val proposal = BaseProposal(UUID.randomUUID().toString(), snapshot.worldId, snapshot.worldEpoch, kind, equipment, slot, itemId)
        proposalStore.put(proposal); proposals = proposalStore.all()
        notice = "方案已保存，等待设备确认；尚未扣除资源"
        if (connected) {
            synchronizeLocked()
            notice = proposals.find { it.id == proposal.id }?.message
        }
    }
    fun drawer() = operation { device.confirmDrawer() }
    fun retryLockDetection() = operation { device.retryLockDetection(); notice = null }
    fun switchToOrdinary() = operation { device.switchToOrdinary(); notice = null }
    // Reward / backup failures must never block an emergency unlock request.
    fun emergencyUnlock() = operation(recoveryOperation = true) {
        check(::device.isInitialized) { "设备尚未连接，请使用实体设备的物理应急开锁" }
        device.emergencyUnlock(); notice = device.state.lockFlow.message
    }
    fun simulateSensors(occupancy: SlotOccupancy? = null, drawer: DrawerPosition? = null,
        bolt: BoltPosition? = null, fault: Boolean = false, timeout: Boolean = false) = operation {
        device.simulateSensors(occupancy, drawer, bolt, fault, timeout); notice = null
    }
    fun end() = operation { device.end() }
    fun pause() = operation { device.pause() }
    fun resume() = operation { device.resume() }
    fun rest() = operation { device.rest() }
    fun idle() = operation { device.idle() }
    fun recover() = operation { device.settleRecovery() }
    fun demo(seconds: Long) = operation { device.advanceDemo(seconds) }
    fun advanceConstructionDemo(seconds: Long) = operation {
        device.advanceConstructionDemo(seconds); if (connected) synchronizeLocked()
        notice = "仅演示施工时钟已快进，学习、航能与植物未增加"
    }
    fun reboot() = operation("已重新读取设备存档；未知离线时长不计入专注") { device.reboot(); if (connected) synchronizeLocked() }
    fun sync() = operation("旅程和专注记录已同步") { synchronizeLocked() }
    fun toggleConnection() = operation {
        if (connected) { link.disconnect(); connected = false; queueSyncStatus = QueueSyncStatus.PENDING; notice = "模拟连接断开，设备独立保存进度" }
        else { link.connect(); connected = true; synchronizeLocked(); notice = "连接已恢复，App 已接收设备进度" }
    }
    fun syncQueue() = operation("待学队列已发送到模拟硬件") { synchronizeQueueLocked(force = true); synchronizeLocked() }
    fun failWrite() = operation("下次设备提交将模拟写入失败") { device.failNextWrite = true }
    fun dropResponse() = operation("下次同步将模拟响应丢失") { link.dropNextResponse = true }
    suspend fun exportDeviceBackup(): String = mutex.withLock { withContext(Dispatchers.IO) {
        requireOperational()
        device.checkpoint(); if (connected) synchronizeLocked(); backup.export()
    } }
    fun importDeviceBackup(raw: String) = operation("完整探索档案已校验恢复", recoveryOperation = true) {
        val deviceDirectory = File(tasksHost.context.filesDir, "device-${tasksHost.profile}")
        val store = AtomicExpeditionStore(deviceDirectory)
        if (!::device.isInitialized || runCatching { store.read() }.isFailure) {
            val loadedContent = ExpeditionContent.parse(tasksHost.context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { it.readText() })
            val confirmed = tasksHost.db.dao().meta("expedition.snapshot")?.let { expeditionJson.decodeFromString<ExpeditionSnapshot>(it) }
            val backupDirectory = File(tasksHost.context.filesDir, "backup-${tasksHost.profile}")
            ExpeditionBackup.stageUnreadableRestore(raw, tasksHost.profile,
                backupDirectory, deviceDirectory, tasksHost.backup, loadedContent, confirmed)
            ExpeditionBackup.seedUnreadableDeviceFromPending(tasksHost.profile, backupDirectory, deviceDirectory, tasksHost.backup, loadedContent, store)
            device = ExpeditionDevice(loadedContent, store, AndroidExpeditionClock(), tasksHost.profile, tasksHost.controllerId, deferBootRecovery = true)
            content = loadedContent
            link = ExpeditionLink(device)
            backup = ExpeditionBackup(tasksHost.profile, backupDirectory, tasksHost.backup, device)
            synchronizedState = null
            openAndSynchronizeLocked()
            return@operation
        }
        backup.beginRestore(raw); synchronizedState = null
        if (connected) synchronizeLocked()
        else {
            mirror = tasksHost.db.dao().meta("expedition.snapshot")?.let { expeditionJson.decodeFromString<ExpeditionSnapshot>(it) }
            proposals = proposalStore.all(); queueSyncStatus = QueueSyncStatus.PENDING
        }
        backup.finishRestore()
        error = null
    }
    fun dismissNotice() { notice = null }
    fun retryRestore() = operation("恢复已完成", recoveryOperation = true) {
        openAndSynchronizeLocked()
    }
}
