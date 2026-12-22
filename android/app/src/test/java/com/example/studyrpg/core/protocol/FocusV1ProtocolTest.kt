package com.example.studyrpg.core.protocol

import com.example.studyrpg.core.model.ClockQuality
import com.example.studyrpg.core.model.FocusSession
import com.example.studyrpg.core.model.LockMode
import com.example.studyrpg.feature.tasks.DeviceTaskSummary
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FocusV1ProtocolTest {
    private val identity = mapOf(
        "deviceId" to "11111111-1111-4111-8111-111111111111",
        "worldId" to "22222222-2222-4222-8222-222222222222",
        "worldEpoch" to "1",
    )

    private fun sampleTask(index: Int): DeviceTaskSummary = DeviceTaskSummary(
        occurrenceId = "occ-${index.toString().padStart(3, '0')}",
        nodeId = if (index % 2 == 1) "node-math" else "node-iot",
        title = if (index % 2 == 1) "复习高等数学" else "完成物联网实验",
        listName = if (index % 2 == 1) "学习" else "实验",
        ancestorPath = if (index % 2 == 1) "课程 / 高等数学" else "课程 / 物联网",
        priority = if (index % 2 == 1) 1 else 2,
        completed = false,
        taskRevision = 7,
        completionVersion = 0,
        scheduledDate = "2026-09-18",
        lockRequired = true,
        projectId = "project-study",
        companionId = "companion-yaya",
        voyageGoalId = "goal-first",
        plannedMinutes = if (index % 2 == 1) 45 else 60,
    )

    private val sampleQueue = listOf(sampleTask(1), sampleTask(2))

    private fun readExample(name: String): ProtocolEnvelope =
        StudyPalProtocol.json.decodeFromString(
            javaClass.classLoader!!.getResource("protocol/examples/focus-v1/$name")!!.readText()
        )

    private fun expectProtocol(code: String, action: () -> Unit) {
        val error = assertThrows(ProtocolException::class.java, action)
        assertEquals(code, error.code)
    }

    private fun baseHello(capabilities: DeviceCapabilities = DeviceCapabilities(
        timer = true,
        screen = true,
        transactionalTaskQueue = true,
        focusAccessory = true,
    )) = DeviceHello(
        protocolMinor = 1,
        firmwareVersion = "test",
        rulesVersion = 6,
        contentVersion = 1,
        assetVersion = 1,
        deviceId = identity.getValue("deviceId"),
        worldId = identity.getValue("worldId"),
        worldEpoch = 1,
        worldRevision = 42,
        lastEventSeq = 42,
        firstAvailableEventSeq = 42,
        capabilities = capabilities,
        worldMode = FocusAccessoryProtocol.WORLD_MODE,
    )

    @Test fun focusCapabilityRequiresEveryContractCondition() {
        assertTrue(baseHello().canSyncFocusAccessory)
        val failures = listOf(
            baseHello().copy(protocolMajor = 0),
            baseHello().copy(protocolMinor = 0),
            baseHello().copy(rulesVersion = 5),
            baseHello().copy(worldMode = "HOME_V1"),
            baseHello(capabilities = baseHello().capabilities.copy(timer = false)),
            baseHello(capabilities = baseHello().capabilities.copy(screen = false)),
            baseHello(capabilities = baseHello().capabilities.copy(transactionalTaskQueue = false)),
            baseHello(capabilities = baseHello().capabilities.copy(focusAccessory = false)),
            baseHello(capabilities = baseHello().capabilities.copy(worldEngine = true)),
            baseHello(capabilities = baseHello().capabilities.copy(expedition = true)),
        )
        assertEquals(10, failures.size)
        failures.forEach { assertFalse(it.canSyncFocusAccessory) }
        assertFalse(baseHello().canWriteWorld)
    }

    @Test fun mappingUsesOnlyTheFrozenFocusV1Pairs() {
        assertEquals(
            listOf(
                "HELLO/HELLO_RESULT", "SET_CLIENT_CAPABILITIES/CLIENT_CAPABILITIES_RESULT",
                "TIME_SYNC/TIME_SYNC_RESULT",
                "TASK_QUEUE_STAGE/TASK_QUEUE_STAGE_RESULT", "TASK_QUEUE_COMMIT/TASK_QUEUE_COMMIT_RESULT",
                "GET_SESSION_STATE/SESSION_STATE", "GET_EVENTS/EVENTS_PAGE", "ACK_EVENTS/ACK_RESULT",
                "GET_TASK_COMPLETIONS/TASK_COMPLETIONS_PAGE",
                "ACK_TASK_COMPLETIONS/TASK_COMPLETIONS_ACK_RESULT",
            ),
            FocusAccessoryProtocol.messageMappings.map { "${it.requestType}/${it.responseType}" },
        )
        val empty = FocusAccessoryProtocol.emptyPayload()
        assertTrue(empty.isEmpty())
        assertTrue(FocusAccessoryProtocol.decodeEmptyPayload(empty).reserved == null)
        assertFalse(StudyPalProtocol.json.encodeToString(empty).contains("reserved"))
    }

    @Test fun everyFocusExampleRoundTripsAndEveryResponseEchoesRequestId() {
        val pairs = listOf(
            "01-hello.request.json" to "01-hello.result.json",
            "02-time-sync.request.json" to "02-time-sync.result.json",
            "03-task-stage.request.json" to "03-task-stage.result.json",
            "04-task-commit.request.json" to "04-task-commit.result.json",
            "05-session-state.request.json" to "05-session-state.result.json",
            "06-get-events.request.json" to "06-get-events.result.json",
            "07-ack-events.request.json" to "07-ack-events.result.json",
        )
        pairs.forEach { (requestName, resultName) ->
            val request = readExample(requestName)
            val result = readExample(resultName)
            assertEquals(request.messageId, result.messageId)
            listOf(request, result).forEach { envelope ->
                val roundTrip = StudyPalProtocol.json.decodeFromString<ProtocolEnvelope>(
                    StudyPalProtocol.json.encodeToString(envelope)
                )
                assertEquals(envelope, roundTrip)
                assertEquals(identity.getValue("deviceId"), envelope.deviceId)
                assertEquals(identity.getValue("worldId"), envelope.worldId)
                assertEquals(1L, envelope.worldEpoch)
            }
            when (request.type) {
                "HELLO" -> FocusAccessoryProtocol.decodeEmptyPayload(request.payload)
                "TIME_SYNC" -> StudyPalProtocol.json.decodeFromJsonElement<TimeSyncPayload>(request.payload)
                "TASK_QUEUE_STAGE" -> StudyPalProtocol.json.decodeFromJsonElement<FocusTaskQueueStagePayload>(request.payload)
                "TASK_QUEUE_COMMIT" -> StudyPalProtocol.json.decodeFromJsonElement<FocusTaskQueueCommitPayload>(request.payload)
                "GET_SESSION_STATE" -> FocusAccessoryProtocol.decodeEmptyPayload(request.payload)
                "GET_EVENTS" -> StudyPalProtocol.json.decodeFromJsonElement<FocusGetEventsPayload>(request.payload)
                "ACK_EVENTS" -> StudyPalProtocol.json.decodeFromJsonElement<FocusAckEventsPayload>(request.payload)
            }
            when (result.type) {
                "HELLO_RESULT" -> StudyPalProtocol.json.decodeFromJsonElement<DeviceHello>(result.payload)
                "TIME_SYNC_RESULT" -> StudyPalProtocol.json.decodeFromJsonElement<TimeSyncResult>(result.payload)
                "TASK_QUEUE_STAGE_RESULT" -> StudyPalProtocol.json.decodeFromJsonElement<FocusTaskQueueStageResult>(result.payload)
                "TASK_QUEUE_COMMIT_RESULT" -> StudyPalProtocol.json.decodeFromJsonElement<FocusTaskQueueCommitResult>(result.payload)
                "SESSION_STATE" -> StudyPalProtocol.json.decodeFromJsonElement<FocusAccessorySessionState>(result.payload)
                "EVENTS_PAGE" -> StudyPalProtocol.json.decodeFromJsonElement<DeviceEventPage>(result.payload)
                "ACK_RESULT" -> StudyPalProtocol.json.decodeFromJsonElement<FocusAckResult>(result.payload)
            }
        }
        val errorNames = listOf(
            "invalid_envelope", "unsupported_message", "identity_mismatch", "message_too_large",
            "fragment_timeout", "invalid_task_stage", "task_hash_mismatch", "task_revision_conflict",
            "task_queue_too_large", "event_cursor_invalid", "ack_out_of_range", "busy_focusing",
            "storage_full", "event_storage_full", "invalid_session", "message_id_conflict",
        )
        errorNames.forEach { code ->
            val error = readExample("error-$code.json")
            assertEquals("ERROR", error.type)
            assertEquals(code.uppercase(), StudyPalProtocol.json.decodeFromJsonElement<FocusProtocolError>(error.payload).code)
            assertEquals(identity.getValue("deviceId"), error.deviceId)
            assertEquals(
                error,
                StudyPalProtocol.json.decodeFromString<ProtocolEnvelope>(StudyPalProtocol.json.encodeToString(error)),
            )
        }
    }

    @Test fun sampleTaskOrderFieldsAndRuntimeHashAreStable() {
        val stage = StudyPalProtocol.json.decodeFromJsonElement<FocusTaskQueueStagePayload>(readExample("03-task-stage.request.json").payload)
        assertEquals(sampleQueue, stage.items)
        assertEquals(listOf("复习高等数学", "完成物联网实验"), stage.items.map { it.title })
        stage.items.forEach {
            assertEquals(7, it.taskRevision)
            assertTrue(it.listName.isNotBlank() && it.ancestorPath.isNotBlank())
            assertTrue(it.plannedMinutes > 0)
            assertNotNull(it.scheduledDate)
            assertNotNull(it.projectId)
            assertNotNull(it.companionId)
            assertNotNull(it.voyageGoalId)
        }
        val request = StudyPalProtocol.json.decodeFromJsonElement<FocusTaskQueueCommitPayload>(readExample("04-task-commit.request.json").payload)
        val result = StudyPalProtocol.json.decodeFromJsonElement<FocusTaskQueueCommitResult>(readExample("04-task-commit.result.json").payload)
        val actual = FocusAccessoryProtocol.queueSha256(stage.items)
        assertEquals(actual, request.sha256)
        assertEquals(actual, result.sha256)
        assertEquals(64, actual.length)
    }

    @Test fun sessionAndEventFollowFixedFocusSemantics() {
        val state = StudyPalProtocol.json.decodeFromJsonElement<FocusAccessorySessionState>(readExample("05-session-state.result.json").payload)
        assertEquals(FocusAccessoryUiState.RESULT, state.state)
        assertEquals(FocusAccessoryMode.TIMED, state.mode)
        assertEquals(1800, state.plannedSeconds)
        assertEquals(1800, state.effectiveSeconds)
        assertEquals(0, state.remainingSeconds)
        assertFalse(state.relayOn)

        val page = StudyPalProtocol.json.decodeFromJsonElement<DeviceEventPage>(readExample("06-get-events.result.json").payload)
        assertEquals(42, page.worldRevision)
        val event = page.events.single()
        assertEquals("FOCUS_SESSION_COMMITTED", event.kind)
        assertEquals(42, event.worldRevision)
        assertEquals(1789705800000, event.occurredAt)
        val session = StudyPalProtocol.json.decodeFromJsonElement<FocusSession>(event.payload.getValue("session"))
        assertEquals(session.sessionId + ":0", session.segments.single().segmentId)
        assertEquals(0, session.segments.single().sequence)
        assertEquals(session.effectiveSeconds, session.committedEffectiveSeconds)
        assertEquals(LockMode.UNLOCKED, session.lockMode)
        assertFalse(session.lockFlowEligible)
        assertFalse(session.lockRequested)
        assertEquals(0, session.verifiedLockSeconds)
        assertEquals(0, session.committedVerifiedLockSeconds)
        assertTrue(session.settled)
        assertEquals(6, session.rulesVersion)
        assertEquals("Asia/Shanghai", session.timezone)
        assertEquals(ClockQuality.SYNCED, session.clockQuality)
    }

    @Test fun queueAndCanonicalJsonBudgetsAreEnforced() {
        FocusAccessoryProtocol.validateTaskQueue(List(50) { sampleTask(it + 1) })
        expectProtocol("TASK_QUEUE_TOO_LARGE") {
            FocusAccessoryProtocol.validateTaskQueue(List(51) { sampleTask(it + 1) })
        }
        FocusAccessoryProtocol.requireCanonicalJsonSize(ByteArray(32_768))
        expectProtocol("MESSAGE_TOO_LARGE") {
            FocusAccessoryProtocol.requireCanonicalJsonSize(ByteArray(32_769))
        }
    }

    @Test fun fragmentHeaderIsLittleEndianAndUsesTheFrozenTwelveBytes() {
        val body = ByteArray(40) { it.toByte() }
        val frames = FragmentCodec.split(body, 0x01020304, 23)
        assertEquals(StudyPalProtocol.HEADER_BYTES, 12)
        assertTrue(frames.size > 1)
        val header = ByteBuffer.wrap(frames.first()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x01020304, header.int)
        assertEquals(0, header.short.toInt())
        assertEquals(frames.size, header.short.toInt())
        assertEquals(body.size, header.int)
        val payload = ByteArray(frames.first().size - StudyPalProtocol.HEADER_BYTES)
        header.get(payload)
        assertArrayEquals(body.copyOf(payload.size), payload)
        assertEquals(23 - 3, frames.first().size)
        assertEquals(StudyPalProtocol.HEADER_BYTES + 1, FragmentCodec.split(ByteArray(1), 1, 517).first().size)
        assertEquals(10_000L, StudyPalProtocol.FRAGMENT_TIMEOUT_MS)
        assertEquals(5_000L, StudyPalProtocol.RESPONSE_TIMEOUT_MS)
        assertEquals(3, StudyPalProtocol.MAX_ATTEMPTS)
    }

    @Test fun messageIdRetryAndAckRangeAreDeterministic() {
        val request = readExample("03-task-stage.request.json")
        assertEquals(FocusMessageIdOutcome.RETRY, FocusAccessoryProtocol.messageIdOutcome(request, request.copy()))
        val conflict = request.copy(payload = JsonObject(request.payload + ("partIndex" to JsonPrimitive(1))))
        assertEquals(FocusMessageIdOutcome.MESSAGE_ID_CONFLICT, FocusAccessoryProtocol.messageIdOutcome(request, conflict))
        FocusAccessoryProtocol.validateAck(42, 42, 42)
        FocusAccessoryProtocol.validateAck(41, 42, 42)
        expectProtocol("ACK_OUT_OF_RANGE") { FocusAccessoryProtocol.validateAck(40, 42, 42) }
        expectProtocol("ACK_OUT_OF_RANGE") { FocusAccessoryProtocol.validateAck(43, 42, 42) }
    }
}
