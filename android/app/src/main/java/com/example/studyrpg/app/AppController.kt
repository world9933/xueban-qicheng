package com.example.studyrpg.app

import android.content.Context
import android.provider.Settings
import android.os.SystemClock
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.studyrpg.core.backup.BackupRepository
import com.example.studyrpg.core.backup.BackupImportResult
import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.feature.device.*
import com.example.studyrpg.feature.home.SceneArt
import com.example.studyrpg.feature.tasks.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private val Context.studyPalPreferences by preferencesDataStore(name = "studypal_v2_ui")
private val lowMotionPreference = booleanPreferencesKey("low_motion")

data class DeviceRuntime(val gateway: DeviceGateway, val debugHandle: Any? = null, val dispose: () -> Unit = {})
data class AppState(
    val loaded: Boolean = false, val error: String? = null, val notice: String? = null, val busy: Boolean = false,
    val content: GameContent? = null, val art: SceneArt? = null, val tasks: TaskWorkspace = TaskWorkspace(),
    val world: WorldSnapshot = WorldSnapshot("preview", "none", "none", environment = WorldEnvironment.PREVIEW),
    val connection: DeviceConnection = DeviceConnection(), val devices: List<DiscoveredDevice> = emptyList(),
    val sessions: List<FocusSession> = emptyList(), val segments: List<FocusSegmentEntity> = emptyList(),
    val outbox: List<OutboxCommandEntity> = emptyList(), val previews: List<PendingPreviewEntity> = emptyList(),
    val lastSync: Long? = null, val deviceState: JsonObject? = null, val lowMotion: Boolean = false, val historyIncomplete: Boolean = false,
    val binding: DeviceBindingEntity? = null, val deviceStateAt: Long? = null,
    val deviceStateElapsedRealtime: Long? = null,
    val reconnectAttempt: Int = 0, val reconnectWaitSeconds: Long? = null, val reconnectExhausted: Boolean = false,
    val accessoryResult: FocusAccessorySyncResult? = null, val accessoryError: String? = null,
    val taskRevision: Long = 0, val syncedTaskRevision: Long = 0,
)

class AppController(context: Context, val profile: String) : ViewModel() {
    val context = context.applicationContext
    val db = StudyDatabase.open(context, profile)
    val tasks = TaskRepository(db, queueCompletionRewards = !profile.startsWith("expedition-"))
    val syncStore = SyncStore(db)
    val outbox = OutboxRepository(db)
    val backup = BackupRepository(db, profile)
    private val json = GameContent.json
    var state by mutableStateOf(AppState()); private set
    var runtime: DeviceRuntime? by mutableStateOf(null); private set
    private var worldSyncCoordinator: DeviceSyncCoordinator? = null
    private var focusAccessorySynchronizer: (suspend () -> FocusAccessorySyncResult)? = null
    private var focusAccessoryCompletionPoller: (suspend () -> FocusAccessoryCompletionPollResult)? = null
    fun registerFocusAccessorySynchronizer(synchronizer: suspend () -> FocusAccessorySyncResult,
        completionPoller: suspend () -> FocusAccessoryCompletionPollResult) {
        check(profile == "expedition-first")
        focusAccessorySynchronizer = synchronizer
        focusAccessoryCompletionPoller = completionPoller
    }
    fun clearFocusAccessorySynchronizer() {
        focusAccessorySynchronizer = null
        focusAccessoryCompletionPoller = null
    }
    private fun compatible(hello: DeviceHello) = if (profile == "expedition-first") hello.canSyncFocusAccessory else hello.canWriteWorld
    var controllerId: String = ""; private set
    private var automaticSync: Job? = null
    private val gatewayCollectors = mutableListOf<Job>()
    private var uiActive = true
    private val reconnectPolicy = ForegroundReconnectPolicy()
    private var reconnectJob: Job? = null
    private var reconnectGeneration = 0L
    private var reconnectLocator: String? = null
    init {
        viewModelScope.launch {
            try {
                controllerId = syncStore.initialize()
                tasks.initialize()
                val content = withContext(Dispatchers.IO) { GameContent.parse(context.assets.open("game_rules.v1.json").bufferedReader().use { it.readText() }, context.assets.open("game_catalog.v1.json").bufferedReader().use { it.readText() }) }
                val device = createRuntime(context, profile, content, controllerId)
                runtime = device
                worldSyncCoordinator = if (profile == "expedition-first") null else DeviceSyncCoordinator(device.gateway, RoomSyncAdapter(db, tasks, syncStore, outbox))
                state = state.copy(loaded = true, content = content)
                launch { context.studyPalPreferences.data.collect { prefs -> state = state.copy(lowMotion = prefs[lowMotionPreference] == true || Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) } }
                launch { val art = SceneArt.load(context); state = state.copy(art = art) }
                launch { tasks.state.collect { state = state.copy(tasks = it) } }
                launch { db.dao().observeWorlds().map { rows -> rows.maxByOrNull { it.revision }?.let { json.decodeFromString<WorldSnapshot>(it.payload) } }.flowOn(Dispatchers.Default).collect { state = state.copy(world = it ?: WorldSnapshot("preview", "none", "none", environment = WorldEnvironment.PREVIEW)) } }
                launch { db.dao().observeRecentSessions(3).map { rows -> rows.map { json.decodeFromString<FocusSession>(it.payload) } }.flowOn(Dispatchers.Default).collect { state = state.copy(sessions = it) } }
                launch { db.dao().observeOutbox().collect { state = state.copy(outbox = it) } }
                launch { db.dao().observePreviews().collect { state = state.copy(previews = it) } }
                launch { db.dao().observeBindings().collect { state = state.copy(binding = it.firstOrNull(), lastSync = it.firstOrNull()?.lastSyncAt) } }
                launch { db.dao().observeCursors().collect { state = state.copy(historyIncomplete = it.any { cursor -> cursor.historyIncomplete }, syncedTaskRevision = it.maxOfOrNull { cursor -> cursor.taskRevision } ?: 0) } }
                launch { db.dao().observeMeta("taskRevision").collect { state = state.copy(taskRevision = it?.toLongOrNull() ?: 0) } }
                observeGateway(device)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { state = state.copy(error = "打开档案失败，原数据已保留：${e.message}") }
        }
    }
    private fun observeGateway(device: DeviceRuntime) {
        gatewayCollectors.forEach { it.cancel() }; gatewayCollectors.clear()
        gatewayCollectors += viewModelScope.launch { device.gateway.connection.collect { connection ->
            val previous = state.connection
            val helloState = connection.hello?.currentSession
            state = state.copy(connection = connection,
                deviceState = if (helloState != null && connection.hello != previous.hello) helloState else state.deviceState,
                deviceStateAt = if (helloState != null && connection.hello != previous.hello) System.currentTimeMillis() else state.deviceStateAt,
                deviceStateElapsedRealtime = if (helloState != null && connection.hello != previous.hello) SystemClock.elapsedRealtime() else state.deviceStateElapsedRealtime)
            if (connection.phase in setOf(ConnectionPhase.DISCONNECTED, ConnectionPhase.ERROR)) scheduleReconnect(device)
        } }
        gatewayCollectors += viewModelScope.launch { device.gateway.messages.collect {
            if (it.type == "SESSION_STATE") state = state.copy(deviceState = it.payload, deviceStateAt = System.currentTimeMillis(), deviceStateElapsedRealtime = SystemClock.elapsedRealtime())
            if (profile != "expedition-first" && it.type == "TASK_COMPLETION_REQUEST") {
                val accepted = worldSyncCoordinator?.acceptTaskCompletionRequest(it) ?: false
                val identity = device.gateway.connection.value.hello?.identity
                if (identity != null) device.gateway.exchange(ProtocolEnvelope(messageId = it.messageId, type = "TASK_COMPLETION_RESULT", payload = buildJsonObject { put("accepted", accepted); it.payload["occurrenceId"]?.let { id -> put("occurrenceId", id) } }).addressedTo(identity))
            }
        } }
        automaticSync?.cancel()
        automaticSync = viewModelScope.launch {
            while (isActive) {
                delay(5000)
                if (!uiActive || state.busy || device.gateway.connection.value.phase != ConnectionPhase.READY) continue
                try {
                    if (profile == "expedition-first") {
                        val hello = device.gateway.connection.value.hello ?: continue
                        val response = device.gateway.exchange(ProtocolEnvelope(protocol = ProtocolVersion(1, 1), type = "HELLO").addressedTo(hello.identity))
                        val refreshed = json.decodeFromJsonElement<DeviceHello>(response.payload)
                        if (refreshed.identity != hello.identity) throw ProtocolException("IDENTITY_MISMATCH")
                        device.gateway.exchange(ProtocolEnvelope(protocol = ProtocolVersion(1, 1), type = "GET_SESSION_STATE").addressedTo(hello.identity))
                        val applied = db.dao().meta("focusAccessoryAppliedSeq:${hello.deviceId}:${hello.worldEpoch}")?.toLongOrNull() ?: 0L
                        if (FocusAccessoryPollingPolicy.requiresFullSync(refreshed, applied,
                                state.accessoryResult?.queue?.revision, state.taskRevision)) {
                            synchronize()
                        } else if (FocusAccessoryPollingPolicy.shouldPollTaskCompletions(refreshed)) {
                            val polled = requireNotNull(focusAccessoryCompletionPoller) {
                                "专注完成同步仍在加载，请稍后重试"
                            }.invoke()
                            if (polled.requiresFullSync) synchronize()
                            else state = state.copy(accessoryResult = state.accessoryResult?.copy(
                                completions = polled.completions), accessoryError = null)
                        }
                        continue
                    }
                    val identity = device.gateway.connection.value.hello?.identity ?: continue
                    // Real BLE refreshes HELLO only when it receives HELLO_RESULT. The
                    // simulator's per-request refresh must not be required for discovery.
                    val helloResponse = device.gateway.exchange(ProtocolEnvelope(type = "HELLO", payload = buildJsonObject {
                        put("controllerId", controllerId); put("protocolMajor", 1); put("protocolMinor", 0); put("rulesVersion", 1)
                    }).addressedTo(identity))
                    if (helloResponse.type != "HELLO_RESULT") continue
                    val refreshed = json.decodeFromJsonElement<DeviceHello>(helloResponse.payload)
                    if (refreshed.identity != identity) throw ProtocolException("IDENTITY_MISMATCH")
                    device.gateway.exchange(ProtocolEnvelope(type = "GET_SESSION_STATE").addressedTo(identity))
                    if (refreshed.lastEventSeq > state.world.lastEventSeq) synchronize()
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Preserve last confirmed state; transport exposes disconnection/error. */ }
            }
        }
    }
    fun setUiActive(active: Boolean) {
        uiActive = active; reconnectPolicy.foreground = active
        if (!active) stopReconnect()
        else runtime?.takeIf { it.gateway.connection.value.phase in setOf(ConnectionPhase.DISCONNECTED, ConnectionPhase.ERROR) }?.let(::scheduleReconnect)
    }
    private fun stopReconnect() {
        reconnectGeneration++; reconnectJob?.cancel(); reconnectJob = null
        state = state.copy(reconnectAttempt = 0, reconnectWaitSeconds = null)
    }
    private fun scheduleReconnect(device: DeviceRuntime) {
        if (!uiActive || state.binding == null || reconnectLocator == null || reconnectJob?.isActive == true || reconnectPolicy.nextDelayMillis() == null) return
        val generation = ++reconnectGeneration
        reconnectJob = viewModelScope.launch {
            try {
                while (isActive && uiActive && generation == reconnectGeneration) {
                    val wait = reconnectPolicy.nextDelayMillis() ?: break
                    state = state.copy(reconnectAttempt = reconnectPolicy.attempts + 1, reconnectWaitSeconds = wait / 1000, reconnectExhausted = false)
                    delay(wait)
                    while (state.busy && uiActive) delay(250)
                    if (!uiActive || generation != reconnectGeneration || state.binding == null) return@launch
                    val locator = reconnectLocator ?: return@launch
                    reconnectPolicy.consumeAttempt()
                    state = state.copy(reconnectWaitSeconds = null)
                    try {
                        device.gateway.connect(locator)
                        val binding = syncStore.binding() ?: return@launch
                        val hello = device.gateway.connection.value.hello ?: throw ProtocolException("INVALID_HELLO")
                        require(binding.stableDeviceId == hello.deviceId && binding.worldId == hello.worldId && binding.worldEpoch == hello.worldEpoch) { "设备身份变化，自动重连已停止" }
                        if (!compatible(hello)) throw ProtocolException(if (hello.protocolMajor != 1) "UNSUPPORTED_PROTOCOL" else "RULES_MISMATCH")
                        device.gateway.confirmIdentity(hello.identity)
                        reconnectPolicy.connected()
                        try { synchronize() }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { report("连接已恢复，仍需完成同步：${e.message}") }
                        return@launch
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if (e is IllegalArgumentException || (e as? ProtocolException)?.code in setOf("IDENTITY_MISMATCH", "PERMISSION_REQUIRED", "UNPAIRED", "UNSUPPORTED_PROTOCOL", "RULES_MISMATCH", "PAIRING_CANCELLED")) {
                            reconnectPolicy.manualDisconnect()
                            report("自动重连已停止：${e.message}")
                            return@launch
                        }
                    }
                }
                if (reconnectPolicy.attempts >= 5) {
                    state = state.copy(reconnectExhausted = true)
                    report("已尝试自动重连 5 次。请检查蓝牙和设备后手动重试。")
                }
            } finally {
                if (generation == reconnectGeneration) { reconnectJob = null; state = state.copy(reconnectAttempt = 0, reconnectWaitSeconds = null) }
            }
        }
    }
    suspend fun restoreBackup(bytes: ByteArray, expectedSha256: String): BackupImportResult {
        reconnectPolicy.manualDisconnect(); stopReconnect(); reconnectLocator = null
        runtime?.gateway?.disconnect()
        val restored = backup.importBackup(bytes, expectedSha256)
        runtime?.dispose?.invoke()
        controllerId = syncStore.initialize()
        val device = createRuntime(context, profile, requireNotNull(state.content), controllerId)
        runtime = device
        worldSyncCoordinator = if (profile == "expedition-first") null else DeviceSyncCoordinator(device.gateway, RoomSyncAdapter(db, tasks, syncStore, outbox))
        observeGateway(device)
        state = state.copy(connection = DeviceConnection(), deviceState = null, deviceStateAt = null, deviceStateElapsedRealtime = null, lastSync = null)
        return restored
    }
    fun dismissNotice() { state = state.copy(notice = null) }
    fun report(message: String) { state = state.copy(notice = message) }
    fun action(success: String? = null, work: suspend () -> Unit) {
        if (state.busy) return
        viewModelScope.launch {
            state = state.copy(busy = true)
            try { work(); if (success != null) report(success) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { report(e.message ?: "操作未完成，请重试") }
            finally { state = state.copy(busy = false) }
        }
    }
    fun saveTask(edit: TaskEdit, recurrence: String = "NONE", weekdays: Set<Int> = emptySet(), endDate: String? = null, onSaved: () -> Unit) = action {
        val id = tasks.saveTask(edit)
        if (recurrence != "NONE") tasks.setRecurrence(id, recurrence, weekdays, edit.planDate ?: today(), endDate)
        else if (edit.id != null && state.tasks.templates.any { it.nodeId == edit.id && it.enabled }) tasks.stopRecurrence(id)
        tasks.clearDraft("editor"); onSaved()
    }
    fun saveTaskDraft(edit: TaskEdit) {
        viewModelScope.launch { try { tasks.saveDraft(TaskDraftEntity("editor", edit.id, edit.originalRevision, json.encodeToString(edit), System.currentTimeMillis())) } catch (e: Exception) { report("草稿尚未保存：${e.message}") } }
    }
    fun complete(nodeId: String, complete: Boolean, confirmed: Boolean = false) = action {
        tasks.setCompleted(nodeId, complete, confirmed)
        if (complete) report(if (profile.startsWith("expedition-")) "任务已记录完成；航能由设备内的有效学习积累" else "已完成，额外成长待设备核对")
    }
    fun scan() = action { reconnectPolicy.manualDisconnect(); stopReconnect(); val devices = requireNotNull(runtime).gateway.scan(); state = state.copy(devices = devices); if (devices.isEmpty()) report("未发现设备。请打开硬件的配对窗口后重试。") }
    fun connect(device: DiscoveredDevice) = action {
        stopReconnect(); reconnectPolicy.beginManualConnection(); reconnectLocator = device.id
        state = state.copy(reconnectExhausted = false)
        val gateway = requireNotNull(runtime).gateway
        gateway.connect(device.id)
        val binding = syncStore.binding()
        val hello = gateway.connection.value.hello
        if (binding != null && hello != null && compatible(hello) && binding.stableDeviceId == hello.deviceId && binding.worldId == hello.worldId && binding.worldEpoch == hello.worldEpoch) {
            gateway.confirmIdentity(hello.identity); reconnectPolicy.connected(); synchronize()
        }
    }
    fun connectAndBindAccessory(device: DiscoveredDevice) = action {
        check(profile == "expedition-first")
        stopReconnect(); reconnectPolicy.beginManualConnection(); reconnectLocator = device.id
        val gateway = requireNotNull(runtime).gateway
        gateway.connect(device.id)
        val hello = requireNotNull(gateway.connection.value.hello)
        check(hello.canSyncFocusAccessory) { "该设备不支持专注同步" }
        syncStore.bind(DeviceBindingEntity(hello.deviceId, hello.worldId, hello.worldEpoch, controllerId,
            capabilities = json.encodeToString(hello.capabilities)))
        gateway.confirmIdentity(hello.identity)
        reconnectPolicy.connected()
        synchronize()
    }
    fun acceptDevice() = action {
        val gateway = requireNotNull(runtime).gateway
        val hello = requireNotNull(gateway.connection.value.hello)
        require(compatible(hello)) { "协议、规则或设备能力不兼容，当前只能诊断查看" }
        if (profile != "expedition-first") require(db.dao().worlds().all { it.worldId == hello.worldId && it.worldEpoch == hello.worldEpoch }) { "此档案仍保存另一世界的记录，不能直接更换主设备或合并世界" }
        syncStore.bind(DeviceBindingEntity(hello.deviceId, hello.worldId, hello.worldEpoch, controllerId, capabilities = json.encodeToString(hello.capabilities)))
        gateway.confirmIdentity(hello.identity)
        reconnectPolicy.beginManualConnection(); reconnectPolicy.connected()
        reconnectLocator = reconnectLocator ?: hello.deviceId
        synchronize()
    }
    fun disconnect() = action { reconnectPolicy.manualDisconnect(); stopReconnect(); runtime?.gateway?.disconnect(); state = state.copy(connection = DeviceConnection()) }
    fun retryConnection() = action {
        val binding = syncStore.binding() ?: error("请先搜索并接收设备档案")
        val locator = reconnectLocator ?: error("请先搜索设备，再手动连接")
        stopReconnect(); reconnectPolicy.beginManualConnection(); state = state.copy(reconnectExhausted = false)
        val gateway = requireNotNull(runtime).gateway
        gateway.connect(locator)
        val hello = requireNotNull(gateway.connection.value.hello)
        require(hello.identity == DeviceIdentity(binding.stableDeviceId, binding.worldId, binding.worldEpoch)) { "设备身份不匹配" }
        require(compatible(hello)) { "设备能力不兼容" }
        gateway.confirmIdentity(hello.identity); reconnectPolicy.connected(); synchronize()
    }
    /** Called only by the explicit confirmation dialog. Does not send any hardware reset. */
    fun unbindDevice() = action {
        val binding = syncStore.binding() ?: return@action
        reconnectPolicy.manualDisconnect(); stopReconnect()
        val gateway = requireNotNull(runtime).gateway
        val online = gateway.connection.value.phase == ConnectionPhase.READY
        var sessionState = state.deviceState
        if (online) {
            synchronize()
            val hello = requireNotNull(gateway.connection.value.hello)
            val response = gateway.exchange(ProtocolEnvelope(type = "GET_SESSION_STATE").addressedTo(hello.identity))
            check(response.type == "SESSION_STATE") { "未取得设备会话状态，暂未解除关联" }
            sessionState = response.payload
            state = state.copy(deviceState = sessionState, deviceStateAt = System.currentTimeMillis(), deviceStateElapsedRealtime = SystemClock.elapsedRealtime())
        }
        val phase = sessionState?.get("phase")?.jsonPrimitive?.content
        require(phase !in setOf("PREPARING", "WAIT_DRAWER", "LOCKING", "FOCUSING", "PAUSED", "SETTLING", "RECOVERY")) { "设备会话尚未结束，请在设备上结束并同步后再解除关联" }
        syncStore.unbind(binding.stableDeviceId)
        gateway.disconnect(); gateway.clearIdentityConfirmation(); reconnectLocator = null
        state = state.copy(binding = null, connection = DeviceConnection(), deviceState = null, deviceStateAt = null, deviceStateElapsedRealtime = null, reconnectExhausted = false)
        report(if (online) "已完成同步并解除本地关联，任务、历史和家园仍保留" else "已解除本地关联；离线期间未完成最终同步，任务、历史和家园仍保留")
    }
    fun syncNow() = action { synchronize() }
    fun resolveRestoredCommand(commandId: String, abandon: Boolean) = action {
        val result = requireNotNull(worldSyncCoordinator).resolveRestoredCommand(commandId, abandon)
        val resumed = requireNotNull(worldSyncCoordinator).syncNow()
        val detail = when {
            result.code == "USER_CANCELLED" -> "设备已确认撤销，未执行原操作"
            result.code == "RESULT_EXPIRED" -> "原结果已压缩，已以设备最新家园核对"
            result.status != CommandStatus.REJECTED -> "设备已执行原操作，结果已核对"
            else -> "设备已拒绝原操作：${result.code}"
        }
        report(detail + if (resumed.success) "，后续同步已完成" else if (resumed.errorCode == "COMMAND_REVIEW_REQUIRED") "；请继续逐条核对其他恢复操作" else "；后续同步尚未完成：${resumed.errorCode}")
    }
    suspend fun synchronize() {
        if (profile == "expedition-first") {
            val alreadyBusy = state.busy
            state = state.copy(busy = true)
            try {
                val result = requireNotNull(focusAccessorySynchronizer) { "专注存档仍在加载，请稍后重试" }.invoke()
                state = state.copy(lastSync = result.completedAt, accessoryResult = result, accessoryError = null,
                    deviceState = json.encodeToJsonElement(result.session).jsonObject,
                    deviceStateAt = result.completedAt, deviceStateElapsedRealtime = SystemClock.elapsedRealtime())
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { state = state.copy(accessoryError = e.message); throw e }
            finally { state = state.copy(busy = alreadyBusy) }
            return
        }
        val result = requireNotNull(worldSyncCoordinator).syncNow()
        check(result.success) { worldSyncCoordinator?.state?.value?.detail ?: result.errorCode ?: "同步未完成" }
        state = state.copy(lastSync = System.currentTimeMillis())
    }
    fun queueCommand(kind: WorldCommandKind, targetId: String? = null, plotId: String? = null, placements: List<Placement> = emptyList(), partnerName: String? = null) = action {
        val world = state.world
        val command = WorldCommand(UUID.randomUUID().toString(), 0, controllerId, world.worldId, world.worldEpoch, world.revision, kind = kind, targetId = targetId, plotId = plotId, placements = placements, partnerName = partnerName)
        val payload = json.encodeToString(command)
        if (state.connection.phase != ConnectionPhase.READY || world.environment == WorldEnvironment.PREVIEW) {
            outbox.savePreview(PendingPreviewEntity(UUID.randomUUID().toString(), world.worldId, kind.name, world.revision, payload, System.currentTimeMillis()))
            report("草稿已保留，连接设备后请核对并确认")
        } else {
            outbox.enqueueWorldCommand(command)
            synchronize()
            val result = db.dao().outbox().lastOrNull()
            report(if (result?.state == "CONFIRMED") "设备已确认" else if (result?.state == "REJECTED") "设备未接受本次操作，详情已保留在设备页" else "操作已提交，请查看设备确认结果")
        }
    }
    fun submitPreview(preview: PendingPreviewEntity) = action {
        require(state.connection.phase == ConnectionPhase.READY) { "请先连接设备" }
        val world = state.world
        val old = json.decodeFromString<WorldCommand>(preview.payload)
        outbox.enqueueWorldCommand(old.copy(commandId = UUID.randomUUID().toString(), controllerId = controllerId, worldId = world.worldId, worldEpoch = world.worldEpoch, expectedRevision = world.revision))
        outbox.clearPreview(preview.id); synchronize()
    }
    fun setting(name: String, value: JsonPrimitive) = action {
        require(name in setOf("brightness", "vibration")) { "不支持的设备设置" }
        val gateway = requireNotNull(runtime).gateway
        val identity = requireNotNull(gateway.connection.value.hello).identity
        val response = gateway.exchange(ProtocolEnvelope(type = "SETTINGS_UPDATE", payload = buildJsonObject { put(name, value) }).addressedTo(identity))
        check(response.type != "ERROR") { response.payload["message"]?.jsonPrimitive?.content ?: response.payload["code"]?.jsonPrimitive?.content ?: "设备未接受设置" }
        report("设备设置已确认")
    }
    fun lowMotion(enabled: Boolean) {
        state = state.copy(lowMotion = enabled)
        viewModelScope.launch { context.studyPalPreferences.edit { it[lowMotionPreference] = enabled } }
    }
    fun refreshTasks() = action { tasks.generateOccurrences() }
    override fun onCleared() { reconnectPolicy.manualDisconnect(); stopReconnect(); automaticSync?.cancel(); runtime?.dispose?.invoke(); super.onCleared() }
    companion object { fun today() = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString() }
}

/** Retry decisions are independent of Android timing so foreground/manual-stop rules are tested. */
internal class ForegroundReconnectPolicy {
    var foreground = true
    private var enabled = false
    var attempts = 0; private set
    fun nextDelayMillis(): Long? = if (foreground && enabled) delays.getOrNull(attempts) else null
    fun consumeAttempt() { check(nextDelayMillis() != null); attempts++ }
    fun beginManualConnection() { enabled = true; attempts = 0 }
    fun connected() { attempts = 0 }
    fun manualDisconnect() { enabled = false; attempts = 0 }
    companion object { private val delays = longArrayOf(1000, 2000, 5000, 10000, 30000) }
}
