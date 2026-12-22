package com.example.studyrpg.feature.device

import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.expedition.core.FocusCheckpoint
import com.example.studyrpg.expedition.runtime.ExpeditionDevice
import com.example.studyrpg.feature.tasks.TaskRepository
import com.example.studyrpg.feature.tasks.TaskQueueSnapshot
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** Room first, atomic V6 credit second, applied cursor third, hardware ACK last. */
internal interface FocusAccessoryPersistence {
    suspend fun binding(): DeviceBindingEntity?
    suspend fun queue(date: LocalDate): TaskQueueSnapshot
    suspend fun queueSynced(queue: TaskQueueSnapshot)
    suspend fun cursor(identity: DeviceIdentity): Long
    suspend fun meta(key: String): String?
    suspend fun putMeta(key: String, value: String)
    suspend fun event(identity: DeviceIdentity, seq: Long): DeviceEventEntity?
    suspend fun session(id: String): FocusSessionEntity?
    suspend fun applyPage(identity: DeviceIdentity, page: DeviceEventPage): Long
    suspend fun acceptCompletion(identity: DeviceIdentity, request: FocusTaskCompletionRequest): FocusTaskCompletionReceipt
    suspend fun completed(identity: DeviceIdentity, time: Long)
}
private class RoomAccessoryPersistence(db: StudyDatabase, private val tasks: TaskRepository,
    private val room: RoomSyncAdapter) : FocusAccessoryPersistence {
    private val dao = db.dao()
    private val completionInbox = FocusTaskCompletionInbox(db)
    override suspend fun binding() = dao.bindings().singleOrNull()
    override suspend fun queue(date: LocalDate) = tasks.deviceQueue(50, date)
    override suspend fun queueSynced(queue: TaskQueueSnapshot) = tasks.markQueueSynced(queue)
    override suspend fun cursor(identity: DeviceIdentity) = dao.cursor(identity.worldId, identity.worldEpoch)?.contiguousEventSeq ?: 0L
    override suspend fun meta(key: String) = dao.meta(key)
    override suspend fun putMeta(key: String, value: String) = dao.putMeta(MetadataEntity(key, value))
    override suspend fun event(identity: DeviceIdentity, seq: Long) = dao.eventAt(identity.worldId, identity.worldEpoch, seq)
    override suspend fun session(id: String) = dao.session(id)
    override suspend fun applyPage(identity: DeviceIdentity, page: DeviceEventPage) = room.applyEventPage(identity, page, null)
    override suspend fun acceptCompletion(identity: DeviceIdentity, request: FocusTaskCompletionRequest) =
        completionInbox.accept(identity, request)
    override suspend fun completed(identity: DeviceIdentity, time: Long) = room.syncCompleted(identity, time)
}
class FocusAccessorySyncCoordinator internal constructor(
    private val gateway: DeviceGateway,
    private val persistence: FocusAccessoryPersistence,
    private val device: ExpeditionDevice,
    private val clock: Clock = Clock.systemUTC(),
    private val json: Json = StudyPalProtocol.json,
) {
    constructor(gateway: DeviceGateway, db: StudyDatabase, tasks: TaskRepository, room: RoomSyncAdapter,
        device: ExpeditionDevice, clock: Clock = Clock.systemUTC(), json: Json = StudyPalProtocol.json) :
        this(gateway, RoomAccessoryPersistence(db, tasks, room), device, clock, json)
    private val mutex = Mutex()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val version = ProtocolVersion(1, 1)

    suspend fun synchronize(): FocusAccessorySyncResult = mutex.withLock {
        val hello = verifiedHello()
        val taskCompletionsEnabled = negotiateTaskCompletions(hello)
        val time = request<TimeSyncResult>(hello.identity, "TIME_SYNC", "TIME_SYNC_RESULT",
            json.encodeToJsonElement(TimeSyncPayload(clock.millis(), zone.id)).jsonObject)
        check(time.accepted && time.timezone == zone.id) { "FOCUS_TIME_REJECTED" }
        val events = pullEvents(hello)
        val completions = if (taskCompletionsEnabled) pullTaskCompletions(hello.identity)
            else TaskCompletionSyncResult(supported = false)
        val queue = pushQueue(hello.identity)
        val session = sessionState(hello.identity)
        val completed = clock.millis()
        persistence.completed(hello.identity, completed)
        FocusAccessorySyncResult(queue, session, events, completed, completions)
    }
    suspend fun readSessionState(): FocusAccessorySessionState = mutex.withLock { sessionState(verifiedHello().identity) }
    suspend fun pushTaskQueue(): TaskQueueSyncResult = mutex.withLock { pushQueue(verifiedHello().identity) }
    suspend fun pullAndCreditEvents(): EventSyncResult = mutex.withLock { pullEvents(verifiedHello()) }
    suspend fun pollTaskCompletions(): FocusAccessoryCompletionPollResult = mutex.withLock {
        val hello = verifiedHello()
        if (!negotiateTaskCompletions(hello)) {
            return@withLock FocusAccessoryCompletionPollResult(TaskCompletionSyncResult(supported = false))
        }
        val roomCursor = cursor(hello.identity)
        val rawApplied = persistence.meta(key(hello.identity))
        val applied = rawApplied?.toLongOrNull()
            ?: if (rawApplied == null) 0L else throw ProtocolException("FOCUS_INVALID_APPLIED_CURSOR")
        val learningSyncRequired = applied !in 0..roomCursor || roomCursor != applied ||
            hello.lastEventSeq > applied || hello.firstAvailableEventSeq <= applied
        if (learningSyncRequired) {
            return@withLock FocusAccessoryCompletionPollResult(
                TaskCompletionSyncResult(supported = true), requiresFullSync = true)
        }
        val completions = pullTaskCompletions(hello.identity)
        FocusAccessoryCompletionPollResult(completions,
            requiresFullSync = completions.receivedCount > 0)
    }

    private suspend fun verifiedHello(): DeviceHello {
        val hello = request<DeviceHello>(null, "HELLO", "HELLO_RESULT")
        check(hello.canSyncFocusAccessory) { "FOCUS_CAPABILITY_MISMATCH" }
        val binding = persistence.binding() ?: error("FOCUS_NOT_BOUND")
        check(binding.stableDeviceId == hello.deviceId && binding.worldId == hello.worldId &&
            binding.worldEpoch == hello.worldEpoch) { "FOCUS_IDENTITY_MISMATCH" }
        check(gateway.connection.value.identityConfirmed) { "FOCUS_IDENTITY_NOT_CONFIRMED" }
        check(hello.lastEventSeq >= 0 && hello.firstAvailableEventSeq in 1..hello.lastEventSeq + 1) { "FOCUS_INVALID_CURSOR" }
        return hello
    }
    private suspend inline fun <reified T> request(identity: DeviceIdentity?, type: String, expected: String,
        payload: JsonObject = FocusAccessoryProtocol.emptyPayload()): T {
        val envelope = ProtocolEnvelope(protocol = version, type = type, payload = payload)
            .let { if (identity == null) it else it.addressedTo(identity) }
        val response = gateway.exchange(envelope)
        check(response.messageId == envelope.messageId && response.protocol.major == 1 && response.protocol.minor >= 1) { "FOCUS_INVALID_RESPONSE" }
        if (identity != null) check(response.deviceId == identity.deviceId && response.worldId == identity.worldId &&
            response.worldEpoch == identity.worldEpoch) { "FOCUS_IDENTITY_MISMATCH" }
        if (response.type == "ERROR") {
            val error = json.decodeFromJsonElement<FocusProtocolError>(response.payload)
            throw ProtocolException(error.code, error.detail)
        }
        check(response.type == expected) { "FOCUS_UNEXPECTED_RESPONSE" }
        if (type == "HELLO") {
            val hello = json.decodeFromJsonElement<DeviceHello>(response.payload)
            check(response.deviceId == hello.deviceId && response.worldId == hello.worldId && response.worldEpoch == hello.worldEpoch) { "FOCUS_IDENTITY_MISMATCH" }
        }
        return json.decodeFromJsonElement(response.payload)
    }
    private suspend fun sessionState(identity: DeviceIdentity) =
        request<FocusAccessorySessionState>(identity, "GET_SESSION_STATE", "SESSION_STATE")

    private suspend fun negotiateTaskCompletions(hello: DeviceHello): Boolean {
        if (!hello.capabilities.taskCompletionRequests) return false
        val result = request<FocusClientCapabilities>(hello.identity, "SET_CLIENT_CAPABILITIES", "CLIENT_CAPABILITIES_RESULT",
            json.encodeToJsonElement(FocusClientCapabilities(taskCompletionRequests = true)).jsonObject)
        check(result.taskCompletionRequests) { "FOCUS_COMPLETION_CAPABILITY_REJECTED" }
        return true
    }

    private suspend fun pullTaskCompletions(identity: DeviceIdentity): TaskCompletionSyncResult {
        val query = FocusGetTaskCompletionsPayload(maxItems = 10, maxBytes = StudyPalProtocol.MAX_MESSAGE_BYTES)
        FocusAccessoryProtocol.validateGetTaskCompletions(query)
        val seen = mutableSetOf<String>()
        var received = 0
        var acknowledged = 0
        while (true) {
            val page = request<FocusTaskCompletionsPage>(identity, "GET_TASK_COMPLETIONS", "TASK_COMPLETIONS_PAGE",
                json.encodeToJsonElement(query).jsonObject)
            FocusAccessoryProtocol.validateTaskCompletionsPage(identity, page)
            check(page.items.none { it.eventId in seen }) { "FOCUS_COMPLETION_PAGE_REPLAY" }
            if (page.items.isEmpty()) break
            val receipts = page.items.map { request -> persistence.acceptCompletion(identity, request) }
            FocusAccessoryProtocol.validateTaskCompletionReceipts(receipts)
            val result = request<FocusTaskCompletionsAckResult>(identity, "ACK_TASK_COMPLETIONS", "TASK_COMPLETIONS_ACK_RESULT",
                json.encodeToJsonElement(FocusAckTaskCompletionsPayload(receipts)).jsonObject)
            val ids = receipts.map { it.eventId }
            FocusAccessoryProtocol.validateTaskCompletionAck(ids, result)
            seen += ids
            received += page.items.size
            acknowledged += result.acknowledgedIds.size
            if (!page.more) break
        }
        return TaskCompletionSyncResult(supported = true, receivedCount = received, acknowledgedCount = acknowledged)
    }

    private suspend fun pushQueue(identity: DeviceIdentity): TaskQueueSyncResult {
        // Repository already selects only open, send-to-device leaf occurrences in stable queue order.
        val queue = persistence.queue(LocalDate.now(clock.withZone(zone)))
        FocusAccessoryProtocol.validateTaskQueue(queue.items)
        check(queue.items.none { it.completed }) { "FOCUS_COMPLETED_TASK" }
        val items = queue.items.map { json.encodeToJsonElement(it).jsonObject }
        val pages = ProtocolPages.splitItems(items) { part -> ProtocolEnvelope(protocol = version, type = "TASK_QUEUE_STAGE",
            payload = buildJsonObject { put("taskRevision", queue.taskRevision); put("partIndex", 49); put("partCount", 50); put("items", JsonArray(part)) }).addressedTo(identity) }
        var staged = 0
        pages.forEachIndexed { index, part ->
            val result = request<FocusTaskQueueStageResult>(identity, "TASK_QUEUE_STAGE", "TASK_QUEUE_STAGE_RESULT",
                buildJsonObject { put("taskRevision", queue.taskRevision); put("partIndex", index); put("partCount", pages.size); put("items", JsonArray(part)) })
            staged += part.size
            check(result.taskRevision == queue.taskRevision && result.partIndex == index && result.partCount == pages.size &&
                result.stagedItemCount in staged..items.size) { "FOCUS_STAGE_MISMATCH" }
        }
        val hash = ProtocolPages.digest(json.encodeToString(queue.items).toByteArray(Charsets.UTF_8))
        val committed = request<FocusTaskQueueCommitResult>(identity, "TASK_QUEUE_COMMIT", "TASK_QUEUE_COMMIT_RESULT",
            json.encodeToJsonElement(FocusTaskQueueCommitPayload(queue.taskRevision, pages.size, items.size, hash)).jsonObject)
        check(committed.taskRevision == queue.taskRevision && committed.itemCount == items.size && committed.sha256 == hash &&
            committed.applied != committed.deferred) { "FOCUS_COMMIT_MISMATCH" }
        persistence.queueSynced(queue)
        return TaskQueueSyncResult(queue.taskRevision, items.size, committed.deferred, queue.items.map { it.nodeId }.toSet())
    }
    private fun key(identity: DeviceIdentity) = "focusAccessoryAppliedSeq:${identity.deviceId}:${identity.worldEpoch}"
    private suspend fun cursor(identity: DeviceIdentity) = persistence.cursor(identity)
    private suspend fun recover(identity: DeviceIdentity): Pair<Long, Int> {
        val cursor = cursor(identity)
        var applied = persistence.meta(key(identity))?.let { it.toLongOrNull() ?: error("FOCUS_INVALID_APPLIED_CURSOR") } ?: 0L
        check(applied in 0..cursor) { "FOCUS_APPLIED_CURSOR_AHEAD" }
        var credited = 0
        while (applied < cursor) {
            val event = persistence.event(identity, applied + 1) ?: error("FOCUS_EVENT_MISSING")
            val raw = json.decodeFromString<DeviceEvent>(event.payload)
            check(raw.eventSeq == applied + 1 && raw.eventId == event.eventId) { "FOCUS_EVENT_CURSOR_MISMATCH" }
            val checkpoint = FocusAccessoryEventValidator.checkpoint(identity, raw, json)
            if (device.creditExternalCheckpoint(checkpoint)) credited++
            check((device.state.snapshot.v5?.study?.watermarks?.get(checkpoint.sessionId)?.effectiveSeconds ?: 0L) ==
                checkpoint.committedEffectiveSeconds) { "FOCUS_COMMIT_NOT_VISIBLE" }
            applied++
            persistence.putMeta(key(identity), applied.toString())
        }
        return applied to credited
    }
    private suspend fun pullEvents(hello: DeviceHello): EventSyncResult {
        val identity = hello.identity
        var (applied, credited) = recover(identity)
        check(applied <= hello.lastEventSeq && applied >= hello.firstAvailableEventSeq - 1) { "FOCUS_EVENT_HISTORY_GAP" }
        var received = 0
        var pending = (hello.lastEventSeq - hello.firstAvailableEventSeq + 1).toInt()
        // Replay an ACK lost after local commit, without fetching an already persisted page.
        suspend fun acknowledge(through: Long) {
            val ack = request<FocusAckResult>(identity, "ACK_EVENTS", "ACK_RESULT",
                json.encodeToJsonElement(FocusAckEventsPayload(through)).jsonObject)
            check(ack.throughSeq == through && ack.firstAvailableEventSeq == through + 1 && ack.pendingCount >= 0) { "FOCUS_ACK_MISMATCH" }
            pending = ack.pendingCount
        }
        if (applied >= hello.firstAvailableEventSeq) acknowledge(applied)
        while (applied < hello.lastEventSeq) {
            val page = request<DeviceEventPage>(identity, "GET_EVENTS", "EVENTS_PAGE",
                json.encodeToJsonElement(FocusGetEventsPayload(applied, 8192, 20, hello.lastEventSeq)).jsonObject)
            check(page.events.isNotEmpty() && page.fromSeq == applied + 1 && page.toSeq == page.events.last().eventSeq &&
                page.toSeq <= hello.lastEventSeq && page.more == (page.toSeq < hello.lastEventSeq)) { "FOCUS_PAGE_GAP" }
            val pageSessions = mutableMapOf<String, JsonElement>()
            page.events.forEachIndexed { index, event ->
                check(event.eventSeq == applied + index + 1) { "FOCUS_PAGE_GAP" }
                FocusAccessoryEventValidator.checkpoint(identity, event, json)
                val sessionId = requireNotNull(event.sessionId)
                val canonical = json.encodeToJsonElement(json.decodeFromJsonElement<FocusSession>(event.payload.getValue("session")))
                val previous = persistence.session(sessionId)?.let { json.encodeToJsonElement(json.decodeFromString<FocusSession>(it.payload)) }
                check(previous == null || previous == canonical) { "FOCUS_SOURCE_CONFLICT" }
                check(pageSessions[sessionId] == null || pageSessions[sessionId] == canonical) { "FOCUS_SOURCE_CONFLICT" }
                pageSessions[sessionId] = canonical
            }
            check(persistence.applyPage(identity, page) == page.toSeq) { "FOCUS_ROOM_CURSOR_MISMATCH" }
            val recovered = recover(identity); applied = recovered.first; credited += recovered.second
            check(applied == page.toSeq) { "FOCUS_APPLIED_CURSOR_MISMATCH" }
            received += page.events.size
            acknowledge(applied)
        }
        return EventSyncResult(received, credited, applied, pending)
    }
}

internal object FocusAccessoryEventValidator {
    fun checkpoint(identity: DeviceIdentity, event: DeviceEvent, json: Json = StudyPalProtocol.json): FocusCheckpoint {
        check(event.worldId == identity.worldId && event.worldEpoch == identity.worldEpoch && event.eventSeq > 0 &&
            event.worldRevision >= 0 && event.kind == "FOCUS_SESSION_COMMITTED" && event.rulesVersion == 6) { "FOCUS_INVALID_EVENT" }
        val s = json.decodeFromJsonElement<FocusSession>(event.payload.getValue("session"))
        check(s.deviceId == identity.deviceId && s.worldId == identity.worldId && s.sessionId.isNotBlank() &&
            event.sessionId == s.sessionId) { "FOCUS_IDENTITY_MISMATCH" }
        check(s.rulesVersion == 6 && s.settled && s.effectiveSeconds >= 0 && s.effectiveSeconds == s.committedEffectiveSeconds &&
            s.lockMode == LockMode.UNLOCKED && !s.lockRequested && !s.lockFlowEligible && s.verifiedLockSeconds == 0L &&
            s.committedVerifiedLockSeconds == 0L && s.currentSegmentMode == LockMode.UNLOCKED && s.lockBonusStardust == 0L &&
            s.initialLockRemainderSeconds == 0L) { "FOCUS_INVALID_SESSION" }
        check(s.plannedSeconds == 0L || s.plannedSeconds in 60..7200 && s.plannedSeconds % 60 == 0L) { "FOCUS_INVALID_DURATION" }
        check(s.endReason in setOf(SessionEndReason.TARGET_REACHED, SessionEndReason.EARLY_END)) { "FOCUS_INVALID_END_REASON" }
        check(s.segments.isNotEmpty() && s.timezone == "Asia/Shanghai") { "FOCUS_INVALID_SEGMENTS" }
        var seconds = 0L
        val dated = mutableMapOf<String, Long>()
        s.segments.forEachIndexed { index, segment ->
            check(segment.sequence == index && segment.segmentId == "${s.sessionId}:$index" && segment.effectiveSeconds >= 0 &&
                segment.verifiedLockSeconds == 0L && !segment.lockVerified) { "FOCUS_INVALID_SEGMENTS" }
            seconds = Math.addExact(seconds, segment.effectiveSeconds)
            segment.localDate?.let { day ->
                check(LocalDate.parse(day).toString() == day) { "FOCUS_INVALID_DATE" }
                dated[day] = Math.addExact(dated[day] ?: 0L, segment.effectiveSeconds)
            }
        }
        check(seconds == s.effectiveSeconds) { "FOCUS_SEGMENT_TOTAL_MISMATCH" }
        return FocusCheckpoint(s.sessionId, s.committedEffectiveSeconds, s.taskId, s.taskTitle, s.taskPath.joinToString(" / "),
            s.listName.orEmpty(), s.occurrenceId, 0, s.projectId, s.companionId, 6, dated, s.voyageGoalId, event.occurredAt ?: 0)
    }
}
