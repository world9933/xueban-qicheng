package com.example.studyrpg.feature.device

import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.feature.tasks.TaskQueueSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.util.UUID

data class SyncOutboxCommand(val commandId: String, val commandSeq: Long, val controllerId: String, val payload: JsonObject, val state: String)

/** All implementations must commit each page as one transaction before returning its cursor. */
interface TransactionalSyncStore {
    suspend fun controllerId(): String? = null
    suspend fun worldTimezone(identity: DeviceIdentity): String = "Asia/Shanghai"
    suspend fun cursor(identity: DeviceIdentity): Long
    suspend fun canAcknowledge(identity: DeviceIdentity, sequence: Long): Boolean = true
    suspend fun historyIncomplete(identity: DeviceIdentity): Boolean = false
    suspend fun applyEventPage(identity: DeviceIdentity, page: DeviceEventPage, snapshot: WorldSnapshot? = null): Long
    suspend fun saveSnapshot(identity: DeviceIdentity, snapshot: WorldSnapshot)
    suspend fun recordHistoryGap(identity: DeviceIdentity, firstAvailableSeq: Long)
    suspend fun pendingCommands(identity: DeviceIdentity): List<SyncOutboxCommand>
    suspend fun markCommandSending(command: SyncOutboxCommand)
    suspend fun markCommandUnknown(command: SyncOutboxCommand)
    suspend fun saveCommandResult(command: SyncOutboxCommand, result: CommandResult)
    suspend fun recordRestoredDecision(command: SyncOutboxCommand, abandon: Boolean) { throw ProtocolException("COMMAND_REVIEW_UNAVAILABLE") }
    suspend fun isAbandonPending(command: SyncOutboxCommand): Boolean = false
    suspend fun alignControllerHighWater(identity: DeviceIdentity, highWater: Long)
    suspend fun prepareCompletionClaim(identity: DeviceIdentity): SyncOutboxCommand? = null
    suspend fun taskQueue(capacity: Int): TaskQueueSnapshot
    suspend fun markTaskQueueSynced(queue: TaskQueueSnapshot)
    suspend fun handleTaskCompletionRequest(payload: JsonObject): Boolean
    suspend fun syncCompleted(identity: DeviceIdentity, timestamp: Long)
}

enum class SyncPhase { IDLE, VERIFYING, EVENTS, WORLD, RECONCILING, TASKS, COMMANDS, COMPLETE, ERROR }
data class SyncState(val phase: SyncPhase = SyncPhase.IDLE, val lastCompletedAt: Long? = null, val errorCode: String? = null, val detail: String? = null, val historyIncomplete: Boolean = false)
data class SyncResult(val success: Boolean, val errorCode: String? = null)

class DeviceSyncCoordinator(private val gateway: DeviceGateway, private val store: TransactionalSyncStore) {
    private val lock = Mutex()
    private val mutableState = MutableStateFlow(SyncState())
    val state = mutableState.asStateFlow()
    private val json = StudyPalProtocol.json

    suspend fun syncNow(): SyncResult = lock.withLock {
        try {
            setPhase(SyncPhase.VERIFYING)
            val hello = verifiedHello()
            val identity = hello.identity
            if (store.cursor(identity) < hello.firstAvailableEventSeq - 1) {
                store.recordHistoryGap(identity, hello.firstAvailableEventSeq)
                mutableState.value = mutableState.value.copy(historyIncomplete = true)
            }
            mutableState.value = mutableState.value.copy(historyIncomplete = store.historyIncomplete(identity))
            pullWorld(identity)
            if (hello.currentSession?.get("phase")?.jsonPrimitive?.content in setOf("IDLE", "RESULT", "REST")) {
                try {
                    request(identity, "TIME_SYNC", buildJsonObject {
                        put("utcMillis", System.currentTimeMillis()); put("timezone", store.worldTimezone(identity))
                    })
                } catch (failure: ProtocolException) {
                    // A hardware-local start may race the HELLO. Defer calibration until idle.
                    if (failure.code != "BUSY_SESSION") throw failure
                }
            }
            setPhase(SyncPhase.RECONCILING)
            reconcile(identity)
            store.alignControllerHighWater(identity, hello.controllerHighWater)
            setPhase(SyncPhase.TASKS)
            syncTasks(identity, hello.capabilities.maxTaskItems.coerceIn(0, 50))
            setPhase(SyncPhase.COMMANDS)
            submitQueued(identity)
            pullWorld(identity)
            // Completion itself is already persisted by the task authority. Each small reward
            // declaration is an ordinary sequenced command, using the latest device revision.
            for (ignored in 0 until 50) {
                val claim = store.prepareCompletionClaim(identity) ?: break
                val result = sendCommand(identity, claim)
                pullWorld(identity)
                if (result.code in setOf("BUSY_SESSION", "CLOCK_UNCERTAIN", "STALE_REVISION")) break
            }
            request(identity, "GET_SESSION_STATE")
            val completed = System.currentTimeMillis()
            store.syncCompleted(identity, completed)
            mutableState.value = mutableState.value.copy(phase = SyncPhase.COMPLETE, lastCompletedAt = completed, errorCode = null, detail = null)
            SyncResult(true)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            val code = (failure as? ProtocolException)?.code ?: "SYNC_FAILED"
            mutableState.value = mutableState.value.copy(phase = SyncPhase.ERROR, errorCode = code, detail = failure.message)
            SyncResult(false, code)
        }
    }

    /** A UI-confirmed decision for one restored original request. Query before any write. */
    suspend fun resolveRestoredCommand(commandId: String, abandon: Boolean): CommandResult = lock.withLock {
        val hello = verifiedHello()
        val identity = hello.identity
        if (store.cursor(identity) < hello.firstAvailableEventSeq - 1) store.recordHistoryGap(identity, hello.firstAvailableEventSeq)
        pullWorld(identity)
        val command = store.pendingCommands(identity).find { it.commandId == commandId }
            ?: throw ProtocolException("COMMAND_ALREADY_RESOLVED", "该操作已核对，请查看最新记录。")
        require(command.state == "RECONFIRM") { "只能逐条确认从备份恢复的操作" }
        val status = queryCommand(identity, command)
        val result = when {
            status.known -> checkedResult(command, status.result ?: throw ProtocolException("INVALID_COMMAND_STATUS"))
            command.commandSeq <= status.controllerHighWater -> CommandResult(command.commandSeq, CommandStatus.REJECTED, "RESULT_EXPIRED", hello.worldRevision, hello.lastEventSeq)
            else -> {
                if (command.commandSeq != status.controllerHighWater + 1) throw ProtocolException("COMMAND_SEQ_GAP", "请先核对序号更早的恢复操作。")
                if (abandon && !hello.capabilities.commandAbandon) throw ProtocolException("UNSUPPORTED_CAPABILITY", "此固件尚不支持安全撤销；保留操作或更新固件后重试，不能跳过序号。")
                // Intent and recoverable state commit before wire traffic. A cancellation whose
                // reply is lost must never be recovered by executing the original purchase.
                store.recordRestoredDecision(command, abandon)
                sendCommand(identity, command)
            }
        }
        store.saveCommandResult(command, result)
        pullWorld(identity)
        result
    }

    private suspend fun verifiedHello(): DeviceHello {
        val connection = gateway.connection.value
        if (!connection.bonded || !connection.identityConfirmed) throw ProtocolException("IDENTITY_NOT_CONFIRMED")
        val connectedHello = connection.hello ?: throw ProtocolException("NOT_CONNECTED")
        val refreshed = request(connectedHello.identity, "HELLO", buildJsonObject {
            store.controllerId()?.let { put("controllerId", it) }
            put("protocolMajor", 1); put("protocolMinor", 0); put("rulesVersion", 1)
        })
        if (refreshed.type != "HELLO_RESULT") throw ProtocolException("INVALID_HELLO")
        val hello = json.decodeFromJsonElement<DeviceHello>(refreshed.payload)
        if (hello.identity != connectedHello.identity) throw ProtocolException("IDENTITY_MISMATCH")
        if (!hello.canWriteWorld) throw ProtocolException(if (hello.protocolMajor != 1) "UNSUPPORTED_PROTOCOL" else "RULES_MISMATCH")
        return hello
    }

    suspend fun acceptTaskCompletionRequest(message: ProtocolEnvelope): Boolean {
        val hello = gateway.connection.value.hello ?: return false
        if (message.type != "TASK_COMPLETION_REQUEST" || message.deviceId != hello.deviceId || message.worldId != hello.worldId || message.worldEpoch != hello.worldEpoch) return false
        return store.handleTaskCompletionRequest(message.payload)
    }

    private fun setPhase(phase: SyncPhase) { mutableState.value = mutableState.value.copy(phase = phase, errorCode = null, detail = null) }
    private suspend fun request(identity: DeviceIdentity, type: String, payload: JsonObject = JsonObject(emptyMap())): ProtocolEnvelope {
        val response = gateway.exchange(ProtocolEnvelope(type = type, payload = payload).addressedTo(identity))
        if (response.deviceId != identity.deviceId || response.worldId != identity.worldId || response.worldEpoch != identity.worldEpoch) throw ProtocolException("IDENTITY_MISMATCH")
        if (response.type == "ERROR") throw ProtocolException(response.payload["code"]?.jsonPrimitive?.content ?: "DEVICE_ERROR", response.payload["message"]?.jsonPrimitive?.content ?: "设备拒绝请求")
        return response
    }

    private suspend fun collectEvents(identity: DeviceIdentity, target: Long): List<DeviceEvent> {
        setPhase(SyncPhase.EVENTS)
        var cursor = store.cursor(identity)
        val collected = mutableListOf<DeviceEvent>()
        while (cursor < target) {
            val response = request(identity, "GET_EVENTS", buildJsonObject { put("afterSeq", cursor); put("maxBytes", StudyPalProtocol.MAX_MESSAGE_BYTES); put("maxItems", 20); put("throughSeq", target) })
            val page = when (response.type) {
                "EVENTS_PAGE" -> json.decodeFromJsonElement<DeviceEventPage>(response.payload)
                "EVENTS_PAGE_CHUNK" -> json.decodeFromString<DeviceEventPage>(collectDocument(identity,
                    json.decodeFromJsonElement(response.payload), "GET_EVENTS", "EVENTS_PAGE_CHUNK"))
                else -> throw ProtocolException("INVALID_EVENTS_PAGE")
            }
            if (page.events.isEmpty() || page.events.size > 20 || page.fromSeq != cursor + 1 || page.toSeq != page.events.last().eventSeq || page.toSeq > target) throw ProtocolException("LOG_GAP")
            page.events.forEachIndexed { index, event ->
                if (event.eventSeq != cursor + 1 + index || event.worldId != identity.worldId || event.worldEpoch != identity.worldEpoch) throw ProtocolException("LOG_GAP")
            }
            collected += page.events
            cursor = page.toSeq
        }
        return collected
    }

    private suspend fun pullWorld(identity: DeviceIdentity) {
        setPhase(SyncPhase.WORLD)
        val response = request(identity, "GET_WORLD")
        val snapshot = when (response.type) {
            "WORLD_SNAPSHOT" -> json.decodeFromJsonElement<WorldSnapshot>(response.payload)
            "WORLD_SNAPSHOT_PAGE" -> collectSnapshot(identity, json.decodeFromJsonElement(response.payload))
            else -> throw ProtocolException("INVALID_SNAPSHOT")
        }
        if (snapshot.worldId != identity.worldId || snapshot.deviceId != identity.deviceId || snapshot.worldEpoch != identity.worldEpoch) throw ProtocolException("IDENTITY_MISMATCH")
        val eventBatch = collectEvents(identity, snapshot.lastEventSeq)
        val durable = if (eventBatch.isEmpty()) {
            store.saveSnapshot(identity, snapshot)
            store.cursor(identity)
        } else {
            store.applyEventPage(identity, DeviceEventPage(eventBatch.first().eventSeq, eventBatch.last().eventSeq,
                eventBatch, false, snapshot.revision), snapshot)
        }
        if (durable < snapshot.lastEventSeq) throw ProtocolException("NON_CONTIGUOUS_CURSOR")
        // Facts, sessions, world, awards and cursor have now committed together. ACK is never
        // emitted if decoding, any page, or any database write failed.
        if (store.canAcknowledge(identity, durable)) request(identity, "ACK_EVENTS", buildJsonObject { put("throughSeq", durable) })
    }

    private suspend fun collectSnapshot(identity: DeviceIdentity, first: SnapshotChunk): WorldSnapshot {
        return json.decodeFromString<WorldSnapshot>(collectDocument(identity, first, "GET_WORLD", "WORLD_SNAPSHOT_PAGE"))
            .also { require(it.revision == first.revision && it.lastEventSeq == first.lastEventSeq) }
    }

    private suspend fun collectDocument(identity: DeviceIdentity, first: SnapshotChunk, requestType: String, responseType: String): String {
        require(first.partIndex == 0 && first.partCount in 1..4096 && first.totalBytes in 1..8_388_608) { "INVALID_SNAPSHOT_PAGE" }
        val parts = ArrayList<ByteArray>(first.partCount)
        var bytes = 0
        for (index in 0 until first.partCount) {
            val chunk = if (index == 0) first else {
                val result = request(identity, requestType, buildJsonObject { put("snapshotId", first.snapshotId); put("partIndex", index) })
                if (result.type != responseType) throw ProtocolException("INVALID_SNAPSHOT_PAGE")
                json.decodeFromJsonElement<SnapshotChunk>(result.payload)
            }
            require(chunk.snapshotId == first.snapshotId && chunk.revision == first.revision && chunk.lastEventSeq == first.lastEventSeq && chunk.partIndex == index && chunk.partCount == first.partCount && chunk.totalBytes == first.totalBytes && chunk.sha256 == first.sha256) { "SNAPSHOT_CHANGED" }
            val part = ProtocolPages.unbase64(chunk.data)
            bytes += part.size
            require(bytes <= first.totalBytes) { "SNAPSHOT_LENGTH_OVERFLOW" }
            parts += part
        }
        require(bytes == first.totalBytes) { "SNAPSHOT_INCOMPLETE" }
        val body = ByteArray(bytes); var offset = 0
        parts.forEach { it.copyInto(body, offset); offset += it.size }
        require(ProtocolPages.digest(body) == first.sha256) { "SNAPSHOT_HASH_MISMATCH" }
        return StudyPalProtocol.decodeUtf8(body)
    }

    private suspend fun reconcile(identity: DeviceIdentity) {
        for (command in store.pendingCommands(identity).filter { it.state != "QUEUED" }) {
            val status = queryCommand(identity, command)
            when {
                status.known -> {
                    val result = status.result ?: throw ProtocolException("INVALID_COMMAND_STATUS")
                    if (result.commandSeq != command.commandSeq) throw ProtocolException("COMMAND_SEQ_MISMATCH")
                    if (result.code in setOf("UNPAIRED", "COMMAND_SEQ_GAP", "SEQ_PAYLOAD_MISMATCH")) throw ProtocolException(result.code)
                    store.saveCommandResult(command, result)
                }
                command.commandSeq <= status.controllerHighWater -> store.saveCommandResult(command, CommandResult(command.commandSeq, CommandStatus.REJECTED, "RESULT_EXPIRED", 0, 0))
                command.state in setOf("RESTORED", "REVIEW_REQUIRED", "NEEDS_CONFIRMATION", "RECONFIRM") -> throw ProtocolException("COMMAND_REVIEW_REQUIRED", "备份中的未执行操作需重新确认。")
                command.commandSeq == status.controllerHighWater + 1 -> sendCommand(identity, command)
                else -> throw ProtocolException("COMMAND_SEQ_GAP")
            }
        }
    }

    private suspend fun queryCommand(identity: DeviceIdentity, command: SyncOutboxCommand): CommandStatusReply {
        val reply = request(identity, "GET_COMMAND_STATUS", buildJsonObject { put("controllerId", command.controllerId); put("commandSeq", command.commandSeq) })
        if (reply.type != "COMMAND_STATUS") throw ProtocolException("INVALID_COMMAND_STATUS")
        return json.decodeFromJsonElement(reply.payload)
    }

    private fun checkedResult(command: SyncOutboxCommand, result: CommandResult): CommandResult {
        if (result.commandSeq != command.commandSeq) throw ProtocolException("COMMAND_SEQ_MISMATCH")
        if (result.code in setOf("UNPAIRED", "COMMAND_SEQ_GAP", "SEQ_PAYLOAD_MISMATCH")) throw ProtocolException(result.code)
        return result
    }

    private suspend fun submitQueued(identity: DeviceIdentity) {
        for (command in store.pendingCommands(identity).filter { it.state == "QUEUED" }) sendCommand(identity, command)
    }

    private suspend fun sendCommand(identity: DeviceIdentity, command: SyncOutboxCommand): CommandResult {
        store.markCommandSending(command)
        try {
            val abandon = store.isAbandonPending(command)
            if (abandon && gateway.connection.value.hello?.capabilities?.commandAbandon != true) throw ProtocolException("UNSUPPORTED_CAPABILITY")
            val messageId = if (abandon) UUID.nameUUIDFromBytes("abandon:${command.commandId}".toByteArray(Charsets.UTF_8)).toString() else command.commandId
            val envelope = ProtocolEnvelope(messageId = messageId, type = if (abandon) "ABANDON_COMMAND" else "WORLD_COMMAND", payload = command.payload).addressedTo(identity)
            val response = gateway.exchange(envelope)
            if (response.deviceId != identity.deviceId || response.worldId != identity.worldId || response.worldEpoch != identity.worldEpoch) throw ProtocolException("IDENTITY_MISMATCH")
            if (response.type != "COMMAND_RESULT") throw ProtocolException("RESULT_UNKNOWN")
            val result = checkedResult(command, json.decodeFromJsonElement(response.payload))
            store.saveCommandResult(command, result)
            return result
        } catch (failure: Exception) {
            store.markCommandUnknown(command)
            throw failure
        }
    }

    private suspend fun syncTasks(identity: DeviceIdentity, capacity: Int) {
        if (capacity <= 0) return
        val queue = store.taskQueue(capacity)
        val entries = queue.items.map { json.encodeToJsonElement(it).jsonObject }
        val pages = ProtocolPages.splitItems(entries) { items -> ProtocolEnvelope(type = "TASK_QUEUE_STAGE", payload = buildJsonObject {
            put("taskRevision", queue.taskRevision); put("partIndex", 9999); put("partCount", 9999); put("items", JsonArray(items))
        }).addressedTo(identity) }
        val digest = ProtocolPages.digest(json.encodeToString(queue.items).toByteArray(Charsets.UTF_8))
        pages.forEachIndexed { index, items -> request(identity, "TASK_QUEUE_STAGE", buildJsonObject {
            put("taskRevision", queue.taskRevision); put("partIndex", index); put("partCount", pages.size); put("items", JsonArray(items))
        }) }
        val commit = request(identity, "TASK_QUEUE_COMMIT", buildJsonObject { put("taskRevision", queue.taskRevision); put("partCount", pages.size); put("itemCount", entries.size); put("sha256", digest) })
        if (commit.payload["taskRevision"]?.jsonPrimitive?.long != queue.taskRevision) throw ProtocolException("TASK_REVISION_MISMATCH")
        store.markTaskQueueSynced(queue)
    }
}
