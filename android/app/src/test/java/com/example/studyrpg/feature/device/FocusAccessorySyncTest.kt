package com.example.studyrpg.feature.device

import com.example.studyrpg.core.database.*
import com.example.studyrpg.core.model.*
import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*
import com.example.studyrpg.feature.tasks.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.UUID

class FocusAccessorySyncTest {
    private val json = StudyPalProtocol.json
    private val identity = DeviceIdentity("device", "world", 1)
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private fun event(seq: Long = 1, sessionId: String = "session"): DeviceEvent {
        val s = FocusSession(sessionId, identity.deviceId, identity.worldId, occurrenceId = "occ", taskId = "math",
            taskTitle = "高等数学", listName = "学习", plannedSeconds = 60, effectiveSeconds = 60,
            committedEffectiveSeconds = 60, lockMode = LockMode.UNLOCKED, endReason = SessionEndReason.TARGET_REACHED,
            rulesVersion = 6, settled = true, segments = listOf(FocusSegment("$sessionId:0", 0, 60, localDate = "2026-09-22")))
        return DeviceEvent("event-$seq", seq, identity.worldId, 1, seq, "FOCUS_SESSION_COMMITTED", sessionId,
            rulesVersion = 6, payload = buildJsonObject { put("session", json.encodeToJsonElement(s)) })
    }
    private fun completion(index: Int): FocusTaskCompletionRequest = FocusTaskCompletionRequest(
        schemaVersion = 1,
        eventId = UUID.nameUUIDFromBytes("completion-$index".toByteArray()).toString(),
        deviceId = identity.deviceId,
        worldId = identity.worldId,
        worldEpoch = identity.worldEpoch,
        taskId = "task-$index",
        occurrenceId = "occurrence-$index",
        taskRevision = index.toLong(),
        completionVersion = 0,
        createdAtUtc = null,
        clockQuality = ClockQuality.UNKNOWN,
        bootId = UUID.nameUUIDFromBytes("boot-$index".toByteArray()).toString(),
    )
    private inner class Store : FocusAccessoryPersistence {
        val events = mutableMapOf<Long, DeviceEventEntity>()
        val sessions = mutableMapOf<String, FocusSessionEntity>()
        val metadata = mutableMapOf<String, String>()
        var roomCursor = 0L
        var failRoom = false; var failMeta = false; var failCompletion = false
        var completionApplyCount = 0
        val completionRecords = mutableMapOf<String, Pair<FocusTaskCompletionRequest, FocusTaskCompletionReceipt>>()
        var items = emptyList<DeviceTaskSummary>()
        override suspend fun binding() = DeviceBindingEntity(identity.deviceId, identity.worldId, 1, "controller")
        override suspend fun queue(date: LocalDate) = TaskQueueSnapshot(1, items, items.size, 50)
        override suspend fun queueSynced(queue: TaskQueueSnapshot) { }
        override suspend fun cursor(identity: DeviceIdentity) = roomCursor
        override suspend fun meta(key: String) = metadata[key]
        override suspend fun putMeta(key: String, value: String) { check(!failMeta) { "meta failure" }; metadata[key] = value }
        override suspend fun event(identity: DeviceIdentity, seq: Long) = events[seq]
        override suspend fun session(id: String) = sessions[id]
        override suspend fun completed(identity: DeviceIdentity, time: Long) { }
        override suspend fun acceptCompletion(identity: DeviceIdentity, request: FocusTaskCompletionRequest): FocusTaskCompletionReceipt {
            check(!failCompletion) { "completion failure" }
            completionRecords[request.eventId]?.let { (saved, receipt) ->
                check(saved == request) { "completion conflict" }
                return receipt
            }
            completionApplyCount++
            return FocusTaskCompletionReceipt(request.eventId, FocusTaskCompletionStatus.APPLIED, "任务已完成并同步")
                .also { completionRecords[request.eventId] = request to it }
        }
        override suspend fun applyPage(identity: DeviceIdentity, page: DeviceEventPage): Long {
            check(!failRoom) { "room failure" }
            page.events.forEach { e ->
                events[e.eventSeq] = DeviceEventEntity(e.eventId,e.worldId,e.worldEpoch,e.eventSeq,e.worldRevision,e.kind,e.sessionId,json.encodeToString(e))
                val s = json.decodeFromJsonElement<FocusSession>(e.payload.getValue("session"))
                sessions[s.sessionId] = FocusSessionEntity(s.sessionId,s.deviceId,s.worldId,1,effectiveSeconds=s.effectiveSeconds,
                    worldRevision=e.worldRevision,payload=json.encodeToString(s))
            }
            roomCursor = page.toSeq
            return roomCursor
        }
    }
    private inner class Gateway : DeviceGateway {
        var events = listOf(event())
        var completions = emptyList<FocusTaskCompletionRequest>()
        var ack = 0L
        var failAck = false; var failStage = false; var failCompletionAck = false; var dropCompletionAckResponse = false
        var taskCompletionCapability = false; var clientCompletionCapability = false
        val requests = mutableListOf<String>()
        val staged = mutableMapOf<Int, List<DeviceTaskSummary>>()
        val completionReceipts = mutableMapOf<String, FocusTaskCompletionReceipt>()
        fun hello() = DeviceHello(firmwareVersion="test",rulesVersion=6,contentVersion=1,assetVersion=1,
            deviceId=identity.deviceId,worldId=identity.worldId,worldEpoch=1,worldRevision=events.lastOrNull()?.eventSeq ?: 0,
            lastEventSeq=events.lastOrNull()?.eventSeq ?: 0,firstAvailableEventSeq=ack+1,protocolMinor=1,worldMode="FOCUS_V1",
            capabilities=DeviceCapabilities(timer=true,screen=true,transactionalTaskQueue=true,focusAccessory=true,
                taskCompletionRequests=taskCompletionCapability,maxTaskItems=50))
        override val connection = MutableStateFlow(DeviceConnection(ConnectionPhase.READY, hello(), bonded=true, identityConfirmed=true))
        override val messages = emptyFlow<ProtocolEnvelope>()
        override suspend fun scan() = emptyList<DiscoveredDevice>()
        override suspend fun connect(deviceId: String) { }
        override suspend fun disconnect() { clientCompletionCapability=false }
        override fun confirmIdentity(identity: DeviceIdentity) { }
        override fun clearIdentityConfirmation() { }
        override suspend fun exchange(request: ProtocolEnvelope): ProtocolEnvelope {
            requests += request.type
            assertEquals(ProtocolVersion(1,1),request.protocol)
            var type = ""
            val body: JsonElement = when(request.type) {
                "HELLO" -> { type="HELLO_RESULT";json.encodeToJsonElement(hello()) }
                "SET_CLIENT_CAPABILITIES" -> {
                    type="CLIENT_CAPABILITIES_RESULT"
                    val p=json.decodeFromJsonElement<FocusClientCapabilities>(request.payload)
                    check(taskCompletionCapability && p.taskCompletionRequests)
                    clientCompletionCapability=true
                    json.encodeToJsonElement(FocusClientCapabilities(true))
                }
                "TIME_SYNC" -> { type="TIME_SYNC_RESULT";val p=json.decodeFromJsonElement<TimeSyncPayload>(request.payload);json.encodeToJsonElement(TimeSyncResult(p.utcMillis,p.timezone,true)) }
                "TASK_QUEUE_STAGE" -> {
                    check(!failStage) { "stage failure" };type="TASK_QUEUE_STAGE_RESULT"
                    val p=json.decodeFromJsonElement<FocusTaskQueueStagePayload>(request.payload);staged[p.partIndex]=p.items
                    json.encodeToJsonElement(FocusTaskQueueStageResult(p.taskRevision,p.partIndex,p.partCount,staged.values.sumOf { it.size }))
                }
                "TASK_QUEUE_COMMIT" -> {
                    type="TASK_QUEUE_COMMIT_RESULT";val p=json.decodeFromJsonElement<FocusTaskQueueCommitPayload>(request.payload)
                    val items=staged.toSortedMap().values.flatten()
                    assertEquals(items.size,p.itemCount);assertEquals(FocusAccessoryProtocol.queueSha256(items),p.sha256)
                    json.encodeToJsonElement(FocusTaskQueueCommitResult(p.taskRevision,p.itemCount,p.sha256,true,false))
                }
                "GET_SESSION_STATE" -> { type="SESSION_STATE";json.encodeToJsonElement(FocusAccessorySessionState(FocusAccessoryUiState.SETUP,FocusAccessoryMode.FREE,plannedSeconds=0,effectiveSeconds=0,remainingSeconds=0,relayOn=false)) }
                "GET_EVENTS" -> {
                    type="EVENTS_PAGE";val p=json.decodeFromJsonElement<FocusGetEventsPayload>(request.payload)
                    val page=events.filter { it.eventSeq>p.afterSeq && it.eventSeq<=p.throughSeq }.take(20)
                    json.encodeToJsonElement(DeviceEventPage(p.afterSeq+1,page.last().eventSeq,page,page.last().eventSeq<p.throughSeq,events.last().worldRevision))
                }
                "ACK_EVENTS" -> {
                    check(!failAck) { "ack failure" };type="ACK_RESULT"
                    ack=json.decodeFromJsonElement<FocusAckEventsPayload>(request.payload).throughSeq
                    json.encodeToJsonElement(FocusAckResult(ack,ack+1,events.count { it.eventSeq>ack }))
                }
                "GET_TASK_COMPLETIONS" -> {
                    check(clientCompletionCapability);type="TASK_COMPLETIONS_PAGE"
                    val p=json.decodeFromJsonElement<FocusGetTaskCompletionsPayload>(request.payload)
                    val pending=completions.filter { it.eventId !in completionReceipts }
                    val selected=pending.take(p.maxItems)
                    json.encodeToJsonElement(FocusTaskCompletionsPage(selected,pending.size>selected.size))
                }
                "ACK_TASK_COMPLETIONS" -> {
                    check(clientCompletionCapability && !failCompletionAck);type="TASK_COMPLETIONS_ACK_RESULT"
                    val p=json.decodeFromJsonElement<FocusAckTaskCompletionsPayload>(request.payload)
                    p.receipts.forEach { receipt ->
                        val previous=completionReceipts[receipt.eventId]
                        check(previous == null || previous == receipt)
                        completionReceipts[receipt.eventId]=receipt
                    }
                    if(dropCompletionAckResponse) { dropCompletionAckResponse=false;error("lost completion ACK response") }
                    json.encodeToJsonElement(FocusTaskCompletionsAckResult(p.receipts.map { it.eventId }))
                }
                else -> error("Forbidden request ${request.type}")
            }
            return request.copy(type=type,deviceId=identity.deviceId,worldId=identity.worldId,worldEpoch=1,payload=body.jsonObject)
        }
    }
    private inner class Fixture {
        val store=Store();val gateway=Gateway();val disk=MemoryExpeditionStore()
        var device=ExpeditionDevice(content,disk,ManualExpeditionClock(),"expedition-first","controller")
        fun coordinator()=FocusAccessorySyncCoordinator(gateway,store,device)
        fun restart() { device=ExpeditionDevice(content,disk,ManualExpeditionClock(),"expedition-first","controller") }
        fun total()=device.state.snapshot.v5!!.study.totalEffectiveSeconds
        suspend fun fail(block:suspend ()->Unit) { try { block();fail("Expected failure") } catch (_:IllegalStateException) { } }
    }
    @Test fun queueEmptyChineseAndFiftyPreservesOrderAndHash()=runBlocking {
        for(count in listOf(0,2,50)) {
            val f=Fixture();f.gateway.events=emptyList()
            f.store.items=(0 until count).map { DeviceTaskSummary("o-$it","n-$it","数学复习 $it","学习","课程",0,false,1,0) }
            val result=f.coordinator().synchronize()
            assertEquals(count,result.queue.itemCount)
            assertEquals(f.store.items,f.gateway.staged.toSortedMap().values.flatten())
        }
    }
    @Test fun failedStageNeverCommitsOrAcknowledges()=runBlocking {
        val f=Fixture();f.gateway.failStage=true;f.fail { f.coordinator().pushTaskQueue() }
        assertFalse(f.gateway.requests.contains("TASK_QUEUE_COMMIT"));assertEquals(0L,f.gateway.ack)
    }
    @Test fun roomFailureNeverCreditsOrAcknowledges()=runBlocking {
        val f=Fixture();f.store.failRoom=true;f.fail { f.coordinator().pullAndCreditEvents() }
        assertEquals(0L,f.total());assertEquals(0L,f.gateway.ack);assertTrue(f.store.metadata.isEmpty())
    }
    @Test fun localCommitFailureRecoversPersistedRoomPageAfterRestart()=runBlocking {
        val f=Fixture();f.device.failNextWrite=true;f.fail { f.coordinator().pullAndCreditEvents() }
        assertEquals(1L,f.store.roomCursor);assertEquals(0L,f.total());assertEquals(0L,f.gateway.ack);assertTrue(f.store.metadata.isEmpty())
        f.restart();f.coordinator().pullAndCreditEvents();assertEquals(60L,f.total());assertEquals(1L,f.gateway.ack)
    }
    @Test fun metadataFailureReplaysWithoutSecondReward()=runBlocking {
        val f=Fixture();f.store.failMeta=true;f.fail { f.coordinator().pullAndCreditEvents() }
        assertEquals(60L,f.total());assertEquals(0L,f.gateway.ack)
        f.store.failMeta=false;f.restart();f.coordinator().pullAndCreditEvents();assertEquals(60L,f.total());assertEquals(1L,f.gateway.ack)
    }
    @Test fun ackFailureAndThreeRetriesAndRestartCreditOnlyOnce()=runBlocking {
        val f=Fixture();f.gateway.failAck=true;f.fail { f.coordinator().pullAndCreditEvents() }
        assertEquals("1",f.store.metadata.values.single());assertEquals(60L,f.total())
        f.gateway.failAck=false;repeat(3) { f.coordinator().pullAndCreditEvents() }
        f.restart();f.coordinator().pullAndCreditEvents();assertEquals(60L,f.total());assertEquals(1L,f.gateway.ack)
        assertTrue(f.device.state.taskCompletions.isEmpty())
    }
    @Test fun conflictingSessionAndInvalidFieldsNeverAcknowledged()=runBlocking {
        val f=Fixture();f.coordinator().pullAndCreditEvents()
        val changed=event(2).let { e -> val s=json.decodeFromJsonElement<FocusSession>(e.payload.getValue("session"));e.copy(payload=buildJsonObject { put("session",json.encodeToJsonElement(s.copy(taskId="other"))) }) }
        f.gateway.events=listOf(event(),changed);f.fail { f.coordinator().pullAndCreditEvents() };assertEquals(1L,f.gateway.ack)
        val original=json.decodeFromJsonElement<FocusSession>(event().payload.getValue("session"))
        val invalid=listOf(original.copy(plannedSeconds=61),original.copy(lockRequested=true),original.copy(rulesVersion=5),original.copy(sessionId="wrong"),original.copy(committedEffectiveSeconds=59))
        for(s in invalid) {
            val x=Fixture();x.gateway.events=listOf(event().copy(payload=buildJsonObject { put("session",json.encodeToJsonElement(s)) }))
            x.fail { x.coordinator().pullAndCreditEvents() };assertEquals(0L,x.gateway.ack);assertEquals(0L,x.store.roomCursor)
        }
    }
    @Test fun identicalSessionAtTwoSequencesStillCreditsOnce()=runBlocking {
        val f=Fixture();f.gateway.events=listOf(event(),event(2))
        f.coordinator().pullAndCreditEvents()
        assertEquals(60L,f.total());assertEquals(2L,f.gateway.ack)
        f.restart();f.coordinator().pullAndCreditEvents();assertEquals(60L,f.total())
    }
    @Test fun aheadMetadataAndOutOfOrderPageStopBeforeAck()=runBlocking {
        val f=Fixture();f.store.metadata["focusAccessoryAppliedSeq:device:1"]="2"
        f.fail { f.coordinator().pullAndCreditEvents() };assertEquals(0L,f.gateway.ack)
        val g=Fixture();g.gateway.events=listOf(event(2))
        g.fail { g.coordinator().pullAndCreditEvents() };assertEquals(0L,g.gateway.ack);assertEquals(0L,g.store.roomCursor)
    }
    @Test fun datedSegmentsAcrossMidnightPreserveTotalAndUnknownTimeStaysUndated() {
        val e=event();val s=json.decodeFromJsonElement<FocusSession>(e.payload.getValue("session"))
        val split=s.copy(segments=listOf(FocusSegment("session:0",0,20,localDate="2026-09-21"),FocusSegment("session:1",1,40,localDate="2026-09-22")))
        val cp=FocusAccessoryEventValidator.checkpoint(identity,e.copy(payload=buildJsonObject { put("session",json.encodeToJsonElement(split)) }))
        assertEquals(mapOf("2026-09-21" to 20L,"2026-09-22" to 40L),cp.effectiveDateSeconds)
        val unknown=s.copy(segments=listOf(FocusSegment("session:0",0,60)))
        assertTrue(FocusAccessoryEventValidator.checkpoint(identity,e.copy(payload=buildJsonObject { put("session",json.encodeToJsonElement(unknown)) })).effectiveDateSeconds.isEmpty())
    }

    @Test fun oldCapabilitySkipsEveryCompletionCommand()=runBlocking {
        val f=Fixture();f.gateway.events=emptyList()
        val result=f.coordinator().synchronize()
        assertFalse(result.completions.supported)
        assertFalse(FocusAccessoryPollingPolicy.requiresFullSync(f.gateway.hello(),0,
            result.queue.revision,result.queue.revision))
        assertFalse(FocusAccessoryPollingPolicy.shouldPollTaskCompletions(f.gateway.hello()))
        assertFalse(f.gateway.requests.any { it in setOf("SET_CLIENT_CAPABILITIES","GET_TASK_COMPLETIONS","ACK_TASK_COMPLETIONS") })
        assertEquals(listOf("HELLO","TIME_SYNC","TASK_QUEUE_STAGE","TASK_QUEUE_COMMIT","GET_SESSION_STATE"),f.gateway.requests)
    }

    @Test fun completionCapablePollingPullsNewRequestWithEventsAndQueueAlreadySynced()=runBlocking {
        val f=Fixture();f.gateway.events=emptyList();f.gateway.taskCompletionCapability=true
        f.gateway.completions=listOf(completion(1))
        assertFalse(FocusAccessoryPollingPolicy.requiresFullSync(f.gateway.hello(),0,1,1))
        assertTrue(FocusAccessoryPollingPolicy.shouldPollTaskCompletions(f.gateway.hello()))
        val polled=f.coordinator().pollTaskCompletions()
        assertTrue(polled.requiresFullSync)
        assertEquals(TaskCompletionSyncResult(true,1,1),polled.completions)
        assertEquals(1,f.store.completionApplyCount)
        assertEquals(listOf("HELLO","SET_CLIENT_CAPABILITIES","GET_TASK_COMPLETIONS","ACK_TASK_COMPLETIONS"),f.gateway.requests)
        assertFalse(f.gateway.requests.any { it.startsWith("TASK_QUEUE_") })
        f.gateway.requests.clear()
        val closed=f.coordinator().synchronize()
        assertEquals(TaskCompletionSyncResult(true,0,0),closed.completions)
        assertEquals(1,f.store.completionApplyCount)
        assertEquals(listOf("HELLO","SET_CLIENT_CAPABILITIES","TIME_SYNC","GET_TASK_COMPLETIONS",
            "TASK_QUEUE_STAGE","TASK_QUEUE_COMMIT","GET_SESSION_STATE"),f.gateway.requests)
    }

    @Test fun completionOnlyEmptyPollHasNoAckOrQueueWriteAndRevisionChangeRequestsFullSync()=runBlocking {
        val f=Fixture();f.gateway.events=emptyList();f.gateway.taskCompletionCapability=true
        val polled=f.coordinator().pollTaskCompletions()
        assertEquals(FocusAccessoryCompletionPollResult(TaskCompletionSyncResult(true,0,0)),polled)
        assertEquals(listOf("HELLO","SET_CLIENT_CAPABILITIES","GET_TASK_COMPLETIONS"),f.gateway.requests)
        assertFalse(f.gateway.requests.any { it == "ACK_TASK_COMPLETIONS" || it.startsWith("TASK_QUEUE_") })
        assertTrue(FocusAccessoryPollingPolicy.requiresFullSync(f.gateway.hello(),0,1,2))
    }

    @Test fun legacyCompletionOnlyPollIsUnsupportedAndSendsNoCompletionCommand()=runBlocking {
        val f=Fixture();f.gateway.events=emptyList()
        val polled=f.coordinator().pollTaskCompletions()
        assertEquals(FocusAccessoryCompletionPollResult(TaskCompletionSyncResult(false,0,0)),polled)
        assertEquals(listOf("HELLO"),f.gateway.requests)
        assertFalse(f.gateway.requests.any { it in setOf("SET_CLIENT_CAPABILITIES","GET_TASK_COMPLETIONS","ACK_TASK_COMPLETIONS") })
    }

    @Test fun completionOnlyPollDefersUntilPendingLearningEventsUseTheFullOrderedSync()=runBlocking {
        val f=Fixture();f.gateway.taskCompletionCapability=true;f.gateway.completions=listOf(completion(1))
        val polled=f.coordinator().pollTaskCompletions()
        assertTrue(polled.requiresFullSync)
        assertEquals(TaskCompletionSyncResult(true,0,0),polled.completions)
        assertEquals(listOf("HELLO","SET_CLIENT_CAPABILITIES"),f.gateway.requests)
        assertEquals(0,f.store.completionApplyCount)
        assertFalse(f.gateway.requests.any { it in setOf("GET_TASK_COMPLETIONS","ACK_TASK_COMPLETIONS") || it.startsWith("TASK_QUEUE_") })
    }

    @Test fun completionRunsAfterLearningAckAndBeforeAuthoritativeQueue()=runBlocking {
        val f=Fixture();f.gateway.taskCompletionCapability=true;f.gateway.completions=listOf(completion(1))
        val result=f.coordinator().synchronize()
        assertEquals(TaskCompletionSyncResult(true,1,1),result.completions)
        assertEquals(1,f.store.completionApplyCount)
        assertEquals(60L,f.total())
        assertEquals(listOf("HELLO","SET_CLIENT_CAPABILITIES","TIME_SYNC","GET_EVENTS","ACK_EVENTS",
            "GET_TASK_COMPLETIONS","ACK_TASK_COMPLETIONS","TASK_QUEUE_STAGE","TASK_QUEUE_COMMIT","GET_SESSION_STATE"),f.gateway.requests)
    }

    @Test fun completionTransactionFailureNeverAcknowledgesOrPushesQueue()=runBlocking {
        val f=Fixture();f.gateway.taskCompletionCapability=true;f.gateway.completions=listOf(completion(1));f.store.failCompletion=true
        f.fail { f.coordinator().synchronize() }
        assertEquals(1L,f.gateway.ack)
        assertTrue(f.gateway.completionReceipts.isEmpty())
        assertFalse(f.gateway.requests.contains("ACK_TASK_COMPLETIONS"))
        assertFalse(f.gateway.requests.contains("TASK_QUEUE_STAGE"))
    }

    @Test fun lostCompletionAckResponseReusesDurableReceiptWithoutSecondApply()=runBlocking {
        val f=Fixture();f.gateway.taskCompletionCapability=true;f.gateway.completions=listOf(completion(1));f.gateway.dropCompletionAckResponse=true
        f.fail { f.coordinator().synchronize() }
        assertEquals(1,f.store.completionApplyCount);assertEquals(1,f.gateway.completionReceipts.size)
        val retry=f.coordinator().synchronize()
        assertEquals(1,f.store.completionApplyCount)
        assertEquals(TaskCompletionSyncResult(true,0,0),retry.completions)
        assertEquals(60L,f.total())
    }

    @Test fun completionAckSendFailureRetriesTheSameDurableReceiptWithoutSecondApply()=runBlocking {
        val f=Fixture();f.gateway.taskCompletionCapability=true;f.gateway.completions=listOf(completion(1));f.gateway.failCompletionAck=true
        f.fail { f.coordinator().synchronize() }
        assertEquals(1,f.store.completionApplyCount)
        assertTrue(f.gateway.completionReceipts.isEmpty())
        f.gateway.failCompletionAck=false
        assertEquals(TaskCompletionSyncResult(true,1,1),f.coordinator().synchronize().completions)
        assertEquals(1,f.store.completionApplyCount)
        assertEquals(1,f.gateway.completionReceipts.size)
        assertEquals(60L,f.total())
    }

    @Test fun completionPagesCoverZeroTenAndTwentyWithoutASecondCursor()=runBlocking {
        for(count in listOf(0,10,20)) {
            val f=Fixture();f.gateway.events=emptyList();f.gateway.taskCompletionCapability=true
            f.gateway.completions=List(count,::completion)
            val result=f.coordinator().synchronize()
            assertEquals(TaskCompletionSyncResult(true,count,count),result.completions)
            assertEquals(count,f.store.completionApplyCount)
            assertEquals(count,f.gateway.completionReceipts.size)
            assertEquals(if(count<11) 1 else 2,f.gateway.requests.count { it == "GET_TASK_COMPLETIONS" })
            assertEquals(if(count==0) 0 else if(count<=10) 1 else 2,f.gateway.requests.count { it == "ACK_TASK_COMPLETIONS" })
        }
    }

}
