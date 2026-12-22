package com.example.studyrpg.feature.device

import androidx.room.withTransaction
import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.feature.tasks.TaskQueueSnapshot
import com.example.studyrpg.feature.tasks.TaskRepository
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.util.UUID
import java.time.Instant
import java.time.ZoneId

/** Maps wire facts to Room. This class never invokes the local reward engine. */
class RoomSyncAdapter(
    private val db: StudyDatabase,
    private val tasks: TaskRepository,
    private val sync: SyncStore = SyncStore(db),
    private val outbox: OutboxRepository = OutboxRepository(db),
) : TransactionalSyncStore {
    private val dao = db.dao()
    private val json = StudyPalProtocol.json
    override suspend fun controllerId() = sync.controllerId()
    override suspend fun worldTimezone(identity: DeviceIdentity): String = dao.world(identity.worldId, identity.worldEpoch)
        ?.let { json.decodeFromString<WorldSnapshot>(it.payload).timezone } ?: "Asia/Shanghai"
    private fun floorKey(identity: DeviceIdentity) = "historyFloor:${identity.worldId}:${identity.worldEpoch}"
    private fun retainedKey(identity: DeviceIdentity) = "retainedCursor:${identity.worldId}:${identity.worldEpoch}"
    override suspend fun cursor(identity: DeviceIdentity): Long {
        val original = sync.cursor(identity.worldId, identity.worldEpoch).contiguousEventSeq
        val floor = dao.meta(floorKey(identity))?.toLong() ?: return original
        val retained = requireNotNull(dao.meta(retainedKey(identity))) { "保留日志边界缺失" }.toLong()
        require(floor >= 1 && retained >= floor - 1) { "保留日志边界无效" }
        require(retained == floor - 1 || dao.eventAt(identity.worldId, identity.worldEpoch, retained) != null) { "保留日志游标缺少已持久化事件" }
        return maxOf(original, retained)
    }
    override suspend fun canAcknowledge(identity: DeviceIdentity, sequence: Long): Boolean =
        sequence == 0L || sync.cursor(identity.worldId, identity.worldEpoch).contiguousEventSeq >= sequence ||
            dao.eventAt(identity.worldId, identity.worldEpoch, sequence) != null
    override suspend fun historyIncomplete(identity: DeviceIdentity) = sync.cursor(identity.worldId, identity.worldEpoch).historyIncomplete

    override suspend fun applyEventPage(identity: DeviceIdentity, page: DeviceEventPage, snapshot: WorldSnapshot?): Long = db.withTransaction {
        val before = cursor(identity)
        require(page.fromSeq == before + 1 && page.toSeq == page.events.last().eventSeq)
        require(page.events.withIndex().all { (index, event) -> event.eventSeq == before + index + 1 && event.worldId == identity.worldId && event.worldEpoch == identity.worldEpoch })
        val sessions = page.events.mapNotNull { event ->
            event.payload["session"]?.let { element -> event to json.decodeFromJsonElement<FocusSession>(element) }
        }
        val entities = sessions.map { (event, session) ->
            require(session.deviceId == identity.deviceId && session.worldId == identity.worldId && session.sessionId == event.sessionId)
            FocusSessionEntity(session.sessionId, session.deviceId, session.worldId, identity.worldEpoch,
                session.taskId, session.occurrenceId, session.taskTitle, session.listName.orEmpty(), session.taskPath.joinToString(" / "),
                session.effectiveSeconds, event.worldRevision, json.encodeToString(session))
        }
        val segments = sessions.flatMap { (_, session) -> session.segments.map { segment ->
            FocusSegmentEntity(segment.segmentId, session.sessionId, segment.sequence, segment.effectiveSeconds,
                segment.localDate, segment.startedAtUtc, segment.endedAtUtc, json.encodeToString(segment))
        } }
        val committed = sync.applyPage(page.events.map { event ->
            DeviceEventEntity(event.eventId, event.worldId, event.worldEpoch, event.eventSeq, event.worldRevision,
                event.kind, event.sessionId, json.encodeToString(event))
        }, snapshot = snapshot?.asEntity(), sessions = entities, segments = segments,
            awards = snapshot?.completionAwards?.map { CompletionAwardEntity(it.occurrenceId, it.completionVersion, it.sourceDate, it.eventId) }.orEmpty()).contiguousEventSeq
        if (dao.meta(floorKey(identity)) != null) {
            var retained = before
            while (dao.eventAt(identity.worldId, identity.worldEpoch, Math.addExact(retained, 1)) != null) retained++
            dao.putMeta(MetadataEntity(retainedKey(identity), retained.toString()))
            maxOf(committed, retained)
        } else committed
    }

    override suspend fun saveSnapshot(identity: DeviceIdentity, snapshot: WorldSnapshot) {
        require(snapshot.deviceId == identity.deviceId && snapshot.worldId == identity.worldId && snapshot.worldEpoch == identity.worldEpoch)
        db.withTransaction {
            val accepted = sync.applySnapshot(snapshot.asEntity())
            if (accepted) snapshot.completionAwards.forEach { award ->
                val entity = CompletionAwardEntity(award.occurrenceId, award.completionVersion, award.sourceDate, award.eventId)
                val old = dao.award(award.occurrenceId)
                require(old == null || old == entity)
                if (old == null) dao.insertAward(entity)
                dao.occurrence(award.occurrenceId)?.let { dao.putOccurrence(it.copy(rewardState = "AWARDED")) }
            }
        }
    }

    private fun WorldSnapshot.asEntity() = WorldSnapshotEntity(worldId, worldEpoch, revision, lastEventSeq,
        rulesVersion, contentVersion, simulation = environment != WorldEnvironment.REAL, payload = json.encodeToString(this))

    override suspend fun recordHistoryGap(identity: DeviceIdentity, firstAvailableSeq: Long) = db.withTransaction {
        require(firstAvailableSeq >= 1)
        val previous = cursor(identity)
        sync.recordHistoryGap(identity.worldId, identity.worldEpoch)
        if (previous < firstAvailableSeq - 1) {
            // floor-1 is a read baseline, never a fabricated event or an ACK grant.
            dao.putMeta(MetadataEntity(floorKey(identity), firstAvailableSeq.toString()))
            dao.putMeta(MetadataEntity(retainedKey(identity), (firstAvailableSeq - 1).toString()))
        }
    }

    override suspend fun pendingCommands(identity: DeviceIdentity): List<SyncOutboxCommand> = dao.outbox()
        .filter { it.worldId == identity.worldId && it.worldEpoch == identity.worldEpoch && it.state in setOf("QUEUED", "SENDING", "SENT", "AWAITING_RESULT", "RECONCILE", "RECONFIRM") }
        .map { entity ->
            val original = json.parseToJsonElement(entity.payload).jsonObject
            val payload = JsonObject(original + buildJsonObject {
                put("commandId", entity.commandId); put("commandSeq", entity.commandSeq); put("controllerId", entity.controllerId)
                put("worldId", entity.worldId); put("worldEpoch", entity.worldEpoch); put("expectedRevision", entity.requestRevision)
                if (original["rulesVersion"] == null) put("rulesVersion", 1)
            })
            // Reject malformed persisted intent before sending, not after the device has acted.
            json.decodeFromJsonElement<WorldCommand>(payload)
            SyncOutboxCommand(entity.commandId, entity.commandSeq, entity.controllerId, payload, entity.state)
        }

    override suspend fun markCommandSending(command: SyncOutboxCommand) { outbox.updateState(command.commandId, "SENDING") }
    override suspend fun markCommandUnknown(command: SyncOutboxCommand) { outbox.updateState(command.commandId, "RECONCILE") }
    override suspend fun isAbandonPending(command: SyncOutboxCommand): Boolean =
        dao.meta("commandDecision:${command.commandId}") == "ABANDON"

    override suspend fun recordRestoredDecision(command: SyncOutboxCommand, abandon: Boolean) = db.withTransaction {
        val original = requireNotNull(dao.command(command.commandId))
        require(original.state == "RECONFIRM") { "该操作的确认状态已变化，请重新核对" }
        require(json.decodeFromString<WorldCommand>(original.payload) == json.decodeFromJsonElement<WorldCommand>(command.payload)) { "原操作内容已变化，未发送" }
        val key = "commandDecision:${command.commandId}"
        require(abandon || dao.meta(key) != "ABANDON") { "此操作已保存撤销意图，只能继续核对撤销结果" }
        // This is the sole explicit-user-consent transition out of RECONFIRM. Both the
        // operation mode and original outbox state commit before any BLE write occurs.
        dao.putMeta(MetadataEntity(key, if (abandon) "ABANDON" else "EXECUTE"))
        dao.putCommand(original.copy(state = "RECONCILE", result = if (abandon) "用户已确认撤销，待设备核验原序号" else "用户已重新确认原操作，待设备核验原序号"))
    }
    override suspend fun saveCommandResult(command: SyncOutboxCommand, result: CommandResult) = db.withTransaction {
        val state = when {
            result.code == "RESULT_EXPIRED" -> "RESULT_EXPIRED"
            result.status == CommandStatus.REJECTED -> "REJECTED"
            else -> "CONFIRMED"
        }
        outbox.updateState(command.commandId, state, json.encodeToString(result))
        if (result.status == CommandStatus.REJECTED && result.code in setOf("STALE_REVISION", "BUSY_SESSION", "INSUFFICIENT_RESOURCE", "INVALID_PLACEMENT") &&
            command.payload["kind"]?.jsonPrimitive?.content != "CLAIM_TASK_COMPLETION") {
            val intent = json.decodeFromJsonElement<WorldCommand>(command.payload)
            dao.putPreview(PendingPreviewEntity(command.commandId, intent.worldId, intent.kind.name,
                intent.expectedRevision, json.encodeToString(intent), System.currentTimeMillis()))
        }
        if (command.payload["kind"]?.jsonPrimitive?.content == "CLAIM_TASK_COMPLETION") {
            val occurrenceId = command.payload["occurrenceId"]?.jsonPrimitive?.content
            occurrenceId?.let { id -> dao.occurrence(id)?.let { occurrence ->
                if (occurrence.rewardState != "AWARDED") dao.putOccurrence(occurrence.copy(rewardState =
                    if (result.code in setOf("BUSY_SESSION", "CLOCK_UNCERTAIN", "STALE_REVISION")) "PENDING_DEVICE" else "VERIFIED"))
            } }
        }
    }

    override suspend fun prepareCompletionClaim(identity: DeviceIdentity): SyncOutboxCommand? = db.withTransaction {
        val pending = pendingCommands(identity)
        if (pending.isNotEmpty()) return@withTransaction null
        val nodes = dao.nodes()
        val candidate = dao.occurrences().firstOrNull { occurrence ->
            occurrence.status == "COMPLETED" && occurrence.rewardState == "PENDING_DEVICE" && occurrence.deletedAt == null &&
                nodes.any { it.id == occurrence.nodeId && it.deletedAt == null } && nodes.none { it.parentId == occurrence.nodeId && it.deletedAt == null }
        } ?: return@withTransaction null
        val snapshot = dao.world(identity.worldId, identity.worldEpoch) ?: return@withTransaction null
        val world = json.decodeFromString<WorldSnapshot>(snapshot.payload)
        val command = WorldCommand(UUID.randomUUID().toString(), 0, sync.controllerId(), identity.worldId,
            identity.worldEpoch, snapshot.revision, kind = WorldCommandKind.CLAIM_TASK_COMPLETION,
            occurrenceId = candidate.id, completionVersion = candidate.completionVersion, isLeaf = true,
            sourceDate = candidate.completedAt?.let { Instant.ofEpochMilli(it).atZone(ZoneId.of(world.timezone)).toLocalDate().toString() })
        outbox.enqueueWorldCommand(command)
        pendingCommands(identity).last()
    }

    override suspend fun alignControllerHighWater(identity: DeviceIdentity, highWater: Long) = db.withTransaction {
        require(highWater >= 0)
        val controller = sync.controllerId()
        val key = "commandSeq:$controller"
        val previous = dao.meta(key)?.toLongOrNull() ?: 0
        if (highWater > previous) dao.putMeta(MetadataEntity(key, highWater.toString()))
    }

    override suspend fun taskQueue(capacity: Int) = tasks.deviceQueue(capacity)
    override suspend fun markTaskQueueSynced(queue: TaskQueueSnapshot): Unit = db.withTransaction {
        tasks.markQueueSynced(queue)
        sync.binding()?.let { binding ->
            val cursor = sync.cursor(binding.worldId, binding.worldEpoch)
            dao.putCursor(cursor.copy(taskRevision = maxOf(cursor.taskRevision, queue.taskRevision)))
        }
    }

    override suspend fun handleTaskCompletionRequest(payload: JsonObject): Boolean = db.withTransaction {
        val occurrenceId = payload["occurrenceId"]?.jsonPrimitive?.content ?: return@withTransaction false
        val sourceRevision = payload["taskRevision"]?.jsonPrimitive?.longOrNull ?: return@withTransaction false
        val sourceCompletion = payload["completionVersion"]?.jsonPrimitive?.longOrNull ?: return@withTransaction false
        val occurrence = dao.occurrence(occurrenceId) ?: return@withTransaction false
        val node = dao.node(occurrence.nodeId) ?: return@withTransaction false
        if (occurrence.deletedAt != null || node.deletedAt != null || node.revision != sourceRevision || occurrence.completionVersion != sourceCompletion || occurrence.status != "OPEN") return@withTransaction false
        tasks.completeOccurrence(occurrenceId, true, sourceCompletion)
        true
    }

    override suspend fun syncCompleted(identity: DeviceIdentity, timestamp: Long) {
        val binding = sync.binding() ?: return
        require(binding.stableDeviceId == identity.deviceId && binding.worldId == identity.worldId && binding.worldEpoch == identity.worldEpoch)
        sync.bind(binding.copy(lastSyncAt = timestamp))
    }
}
