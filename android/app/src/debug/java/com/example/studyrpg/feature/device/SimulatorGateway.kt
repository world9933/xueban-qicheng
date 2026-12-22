package com.example.studyrpg.feature.device

import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.debug.deviceSimulator.DeviceSimulator
import com.example.studyrpg.debug.deviceSimulator.SimulatorPersistentState
import com.example.studyrpg.feature.tasks.DeviceTaskSummary
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.util.UUID

/** Debug-only peripheral adapter. Requests and responses traverse the real frame codec. */
class SimulatorGateway(val simulator: DeviceSimulator, private val transportMtu: Int = 23) : DeviceGateway {
    private val current = MutableStateFlow(DeviceConnection())
    override val connection = current.asStateFlow()
    private val events = MutableSharedFlow<ProtocolEnvelope>(extraBufferCapacity = 32)
    override val messages = events.asSharedFlow()
    private val lock = Mutex()
    private val json = StudyPalProtocol.json
    private var confirmed: DeviceIdentity? = null
    private var msgSeq = 0L
    private var stagedRevision: Long? = null
    private var stagedCount = 0
    private val stagedParts = mutableMapOf<Int, JsonArray>()
    private var snapshotPages = emptyList<SnapshotChunk>()
    private var eventPages = emptyList<SnapshotChunk>()

    override suspend fun scan() = listOf(DiscoveredDevice(simulator.world.deviceId, "开发模拟设备（非真实硬件）", 0, true))
    override suspend fun connect(deviceId: String) {
        require(deviceId == simulator.world.deviceId || deviceId == "simulator")
        simulator.reconnect()
        val hello = hello()
        current.value = DeviceConnection(if (confirmed == hello.identity) ConnectionPhase.READY else ConnectionPhase.AWAITING_CONFIRMATION,
            hello, bonded = true, identityConfirmed = confirmed == hello.identity, mtu = transportMtu, detail = "开发模拟器 · ${simulator.environment}")
    }
    override fun confirmIdentity(identity: DeviceIdentity) {
        require(identity == hello().identity)
        confirmed = identity
        current.value = current.value.copy(phase = ConnectionPhase.READY, identityConfirmed = true)
    }
    override fun clearIdentityConfirmation() {
        confirmed = null
        current.value = current.value.copy(identityConfirmed = false,
            phase = if (current.value.phase == ConnectionPhase.READY) ConnectionPhase.AWAITING_CONFIRMATION else current.value.phase)
    }
    override suspend fun disconnect() { current.value = DeviceConnection(); stagedParts.clear(); stagedRevision = null; snapshotPages = emptyList(); eventPages = emptyList() }

    override suspend fun exchange(request: ProtocolEnvelope): ProtocolEnvelope = lock.withLock {
        if (!simulator.connected || current.value.phase == ConnectionPhase.DISCONNECTED) {
            current.value = current.value.copy(phase = ConnectionPhase.DISCONNECTED)
            throw ProtocolException("DISCONNECTED")
        }
        val decodedRequest = roundTrip(request)
        if (decodedRequest.type != "HELLO") {
            val identity = hello().identity
            if (decodedRequest.deviceId != identity.deviceId || decodedRequest.worldId != identity.worldId || decodedRequest.worldEpoch != identity.worldEpoch) throw ProtocolException("IDENTITY_MISMATCH")
            if (!current.value.identityConfirmed) throw ProtocolException("IDENTITY_NOT_CONFIRMED")
        }
        val response = handle(decodedRequest)
        val decodedResponse = roundTrip(response)
        current.value = current.value.copy(hello = hello(), lastMessageAt = System.currentTimeMillis())
        events.emit(decodedResponse)
        decodedResponse
    }

    private fun roundTrip(envelope: ProtocolEnvelope): ProtocolEnvelope {
        msgSeq = (msgSeq + 1) and 0xffff_ffffL
        val assembler = FragmentReassembler { System.nanoTime() / 1_000_000 }
        var body: ByteArray? = null
        FragmentCodec.split(StudyPalProtocol.encode(envelope), msgSeq, transportMtu).forEach { frame -> assembler.accept(frame, transportMtu)?.let { body = it } }
        return StudyPalProtocol.decode(requireNotNull(body))
    }

    private fun hello(): DeviceHello {
        val snapshot = simulator.snapshot()
        val world = snapshot.world
        return DeviceHello(firmwareVersion = "simulator-v2", rulesVersion = world.rulesVersion,
        contentVersion = world.contentVersion, assetVersion = 1, deviceId = world.deviceId,
        worldId = world.worldId, worldEpoch = world.worldEpoch, worldRevision = world.revision,
        lastEventSeq = world.lastEventSeq, firstAvailableEventSeq = snapshot.events.firstOrNull()?.eventSeq ?: world.lastEventSeq + 1,
        controllerHighWater = world.commandHighWater,
        capabilities = DeviceCapabilities(timer = true, lockControl = true, drawerSensor = true, lockFeedback = false,
            screen = true, worldEngine = true, maxTaskItems = 50, displayWidth = 800, displayHeight = 480, commandAbandon = true),
        currentSession = sessionPayload(snapshot))
    }

    private fun sessionPayload(snapshot: SimulatorPersistentState = simulator.snapshot()) = buildJsonObject {
        put("phase", snapshot.phase.name)
        put("monotonicMillis", System.nanoTime() / 1_000_000)
        put("brightness", snapshot.brightness)
        snapshot.activeSession?.let { put("session", json.encodeToJsonElement(it.copy(segments = emptyList()))) }
    }
    private inline fun <reified T> objectOf(value: T) = json.encodeToJsonElement(value).jsonObject
    private fun reply(request: ProtocolEnvelope, type: String, payload: JsonObject = JsonObject(emptyMap())) =
        ProtocolEnvelope(messageId = request.messageId, type = type, payload = payload).addressedTo(hello().identity)
    private fun error(request: ProtocolEnvelope, code: String) = reply(request, "ERROR", buildJsonObject { put("code", code) })

    private fun handle(request: ProtocolEnvelope): ProtocolEnvelope {
        val payload = request.payload
        return when (request.type) {
            "HELLO" -> reply(request, "HELLO_RESULT", objectOf(hello()))
            "GET_SESSION_STATE" -> reply(request, "SESSION_STATE", sessionPayload())
            "GET_WORLD" -> worldPage(request)
            "GET_EVENTS" -> eventPage(request)
            "ACK_EVENTS" -> {
                simulator.acknowledgeEvents(payload.getValue("throughSeq").jsonPrimitive.long)
                reply(request, "ACK_RESULT", buildJsonObject { put("throughSeq", simulator.acknowledgedEventSeq) })
            }
            "GET_COMMAND_STATUS" -> {
                val result = simulator.commandStatus(payload.getValue("controllerId").jsonPrimitive.content, payload.getValue("commandSeq").jsonPrimitive.long)
                val known = result.code != "COMMAND_NOT_FOUND"
                reply(request, "COMMAND_STATUS", objectOf(CommandStatusReply(known, simulator.world.commandHighWater, if (known) result else null)))
            }
            "WORLD_COMMAND" -> {
                val command = json.decodeFromJsonElement<WorldCommand>(payload)
                try { reply(request, "COMMAND_RESULT", objectOf(simulator.command(command))) }
                catch (failure: Exception) { throw ProtocolException("RESULT_UNKNOWN", failure.message ?: "模拟设备结果待确认", failure) }
            }
            "ABANDON_COMMAND" -> {
                val command = json.decodeFromJsonElement<WorldCommand>(payload)
                try { reply(request, "COMMAND_RESULT", objectOf(simulator.abandonCommand(command))) }
                catch (failure: Exception) { throw ProtocolException("RESULT_UNKNOWN", failure.message ?: "撤销结果待设备确认", failure) }
            }
            "TASK_QUEUE_STAGE" -> stageTasks(request)
            "TASK_QUEUE_COMMIT" -> commitTasks(request)
            "TIME_SYNC" -> {
                if (simulator.phase in setOf(DeviceSessionPhase.FOCUSING, DeviceSessionPhase.PAUSED, DeviceSessionPhase.PREPARING, DeviceSessionPhase.WAIT_DRAWER, DeviceSessionPhase.LOCKING)) error(request, "BUSY_SESSION")
                else { simulator.syncTime(payload.getValue("utcMillis").jsonPrimitive.long, payload.getValue("timezone").jsonPrimitive.content); reply(request, "TIME_SYNC_RESULT") }
            }
            "SETTINGS_UPDATE" -> {
                if (payload.keys != setOf("brightness")) error(request, "UNSUPPORTED_CAPABILITY")
                else {
                    val brightness = payload["brightness"]?.jsonPrimitive?.intOrNull
                    if (brightness == null || brightness !in 10..100) error(request, "INVALID_SETTINGS")
                    else { simulator.updateSettings(brightness); reply(request, "SETTINGS_RESULT", buildJsonObject { put("brightness", simulator.snapshot().brightness) }) }
                }
            }
            else -> error(request, "UNSUPPORTED_MESSAGE")
        }
    }

    private fun worldPage(request: ProtocolEnvelope): ProtocolEnvelope {
        val token = request.payload["snapshotId"]?.jsonPrimitive?.content
        if (token == null) {
            // History and command dedup records have independent transport channels. The mirror
            // does not carry engine-private state that can change without worldRevision changes.
            val snapshot = simulator.snapshot().world.copy(sessions = emptyList(), commandReceipts = emptyList(), commandHighWater = 0)
            val simple = reply(request, "WORLD_SNAPSHOT", objectOf(snapshot))
            if (runCatching { StudyPalProtocol.encode(simple) }.isSuccess) { snapshotPages = emptyList(); return simple }
            val bytes = json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
            require(bytes.size <= 8_388_608)
            val count = (bytes.size + 3599) / 3600
            val id = UUID.randomUUID().toString()
            val hash = ProtocolPages.digest(bytes)
            snapshotPages = List(count) { index -> SnapshotChunk(id, snapshot.revision, snapshot.lastEventSeq, index, count, bytes.size, hash,
                ProtocolPages.base64(bytes.copyOfRange(index * 3600, minOf(bytes.size, (index + 1) * 3600)))) }
        } else if (snapshotPages.firstOrNull()?.snapshotId != token) return error(request, "SNAPSHOT_EXPIRED")
        val index = request.payload["partIndex"]?.jsonPrimitive?.int ?: 0
        val part = snapshotPages.getOrNull(index) ?: return error(request, "INVALID_SNAPSHOT_PAGE")
        return reply(request, "WORLD_SNAPSHOT_PAGE", objectOf(part))
    }

    private fun eventPage(request: ProtocolEnvelope): ProtocolEnvelope {
        val token = request.payload["snapshotId"]?.jsonPrimitive?.content
        if (token != null) {
            if (eventPages.firstOrNull()?.snapshotId != token) return error(request, "SNAPSHOT_EXPIRED")
            val index = request.payload["partIndex"]?.jsonPrimitive?.int ?: 0
            return eventPages.getOrNull(index)?.let { reply(request, "EVENTS_PAGE_CHUNK", objectOf(it)) } ?: error(request, "INVALID_SNAPSHOT_PAGE")
        }
        val snapshot = simulator.snapshot()
        val after = request.payload.getValue("afterSeq").jsonPrimitive.long
        val target = request.payload["throughSeq"]?.jsonPrimitive?.long ?: snapshot.world.lastEventSeq
        val available = snapshot.events.filter { it.eventSeq > after && it.eventSeq <= target }
        if (after < snapshot.world.lastEventSeq && (available.isEmpty() || available.first().eventSeq != after + 1)) return error(request, "LOG_GAP")
        val selected = mutableListOf<DeviceEvent>()
        for (event in available.take(20)) {
            val next = selected + event
            val response = reply(request, "EVENTS_PAGE", objectOf(DeviceEventPage(after + 1, next.last().eventSeq, next, next.last().eventSeq < target, snapshot.world.revision)))
            if (runCatching { StudyPalProtocol.encode(response) }.isFailure) break
            selected += event
        }
        if (available.isNotEmpty() && selected.isEmpty()) {
            // A single valid session may contain many pause/day segments. Freeze that event in
            // a byte-bounded document transfer rather than truncate its historical intervals.
            val event = available.first()
            val page = DeviceEventPage(after + 1, event.eventSeq, listOf(event), event.eventSeq < target, snapshot.world.revision)
            val bytes = json.encodeToString(page).toByteArray(Charsets.UTF_8)
            if (bytes.size > 8_388_608) return error(request, "ITEM_TOO_LARGE")
            val count = (bytes.size + 3599) / 3600
            val id = UUID.randomUUID().toString(); val hash = ProtocolPages.digest(bytes)
            eventPages = List(count) { index -> SnapshotChunk(id, page.worldRevision, page.toSeq, index, count, bytes.size, hash,
                ProtocolPages.base64(bytes.copyOfRange(index * 3600, minOf(bytes.size, (index + 1) * 3600)))) }
            return reply(request, "EVENTS_PAGE_CHUNK", objectOf(eventPages.first()))
        }
        return reply(request, "EVENTS_PAGE", objectOf(DeviceEventPage(after + 1, selected.lastOrNull()?.eventSeq ?: after, selected, (selected.lastOrNull()?.eventSeq ?: after) < target, snapshot.world.revision)))
    }

    private fun stageTasks(request: ProtocolEnvelope): ProtocolEnvelope {
        val p = request.payload
        val revision = p.getValue("taskRevision").jsonPrimitive.long
        val count = p.getValue("partCount").jsonPrimitive.int
        val index = p.getValue("partIndex").jsonPrimitive.int
        val items = p.getValue("items").jsonArray
        if (revision < simulator.taskRevision || count !in 1..50 || index !in 0 until count || items.size > 20) return error(request, "INVALID_TASK")
        if (stagedRevision != revision) { stagedRevision = revision; stagedCount = count; stagedParts.clear() }
        if (count != stagedCount) return error(request, "INVALID_TASK")
        val existing = stagedParts[index]
        if (existing != null && existing != items) return error(request, "SEQ_PAYLOAD_MISMATCH")
        stagedParts[index] = items
        return reply(request, "TASK_QUEUE_STAGE_RESULT", buildJsonObject { put("taskRevision", revision); put("partIndex", index) })
    }

    private fun commitTasks(request: ProtocolEnvelope): ProtocolEnvelope {
        val p = request.payload
        val revision = p.getValue("taskRevision").jsonPrimitive.long
        if (revision != stagedRevision || p.getValue("partCount").jsonPrimitive.int != stagedCount || stagedParts.size != stagedCount) return error(request, "TASK_QUEUE_INCOMPLETE")
        val items = JsonArray((0 until stagedCount).flatMap { stagedParts[it]!!.toList() })
        if (items.size > 50 || items.size != p.getValue("itemCount").jsonPrimitive.int) return error(request, "QUEUE_CAPACITY")
        if (ProtocolPages.digest(items.toString().toByteArray(Charsets.UTF_8)) != p.getValue("sha256").jsonPrimitive.content) return error(request, "TASK_QUEUE_HASH_MISMATCH")
        val summaries = json.decodeFromJsonElement<List<DeviceTaskSummary>>(items)
        if (summaries.map { it.occurrenceId }.distinct().size != summaries.size || summaries.any { it.title.codePointCount(0, it.title.length) > 48 || it.ancestorPath.codePointCount(0, it.ancestorPath.length) > 80 || it.listName.codePointCount(0, it.listName.length) > 20 }) return error(request, "INVALID_TASK")
        if (revision == simulator.taskRevision && simulator.taskQueue != items) return error(request, "TASK_REVISION_MISMATCH")
        simulator.updateTaskQueue(revision, items)
        return reply(request, "TASK_QUEUE_COMMIT_RESULT", buildJsonObject { put("taskRevision", revision) })
    }
}
