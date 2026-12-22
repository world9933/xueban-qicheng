package com.example.studyrpg.core.protocol

import com.example.studyrpg.core.model.ClockQuality
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusV3CompletionProtocolTest {
    private val json = StudyPalProtocol.json
    private val identity = DeviceIdentity(
        "11111111-1111-4111-8111-111111111111",
        "22222222-2222-4222-8222-222222222222",
        1,
    )

    private fun example(name: String): ProtocolEnvelope = json.decodeFromString(
        javaClass.classLoader!!.getResource("protocol/examples/focus-v3/$name")!!.readText()
    )

    private fun expectProtocol(code: String, action: () -> Unit) {
        val failure = assertThrows(ProtocolException::class.java, action)
        assertEquals(code, failure.code)
    }

    @Test fun capabilityIsOptInAndMissingFieldDecodesFalse() {
        val capable = json.decodeFromJsonElement<DeviceHello>(example("01-hello-capable.result.json").payload)
        val legacy = json.decodeFromJsonElement<DeviceHello>(example("legacy-hello-no-capability.result.json").payload)
        assertTrue(capable.canSyncFocusAccessory)
        assertTrue(capable.capabilities.taskCompletionRequests)
        assertTrue(legacy.canSyncFocusAccessory)
        assertFalse(legacy.capabilities.taskCompletionRequests)
    }

    @Test fun fixturesDecodeToTheFrozenPayloadsAndStayWithinTransportBudget() {
        val names = listOf(
            "01-hello-capable.result.json",
            "02-client-capabilities.request.json", "02-client-capabilities.result.json",
            "03-completions-empty.request.json", "03-completions-empty.result.json",
            "04-completions-first-page.request.json", "04-completions-first-page.result.json",
            "05-ack-first-page.request.json", "05-ack-first-page.result.json",
            "06-completions-second-page.request.json", "06-completions-second-page.result.json",
            "07-ack-identical-replay.request.json", "07-ack-identical-replay.result.json",
            "08-ack-conflicting-replay.request.json", "08-ack-conflicting-replay.error.json",
            "09-ack-not-served.request.json", "09-ack-not-served.error.json",
            "10-ack-utf8-boundary.request.json", "10-ack-utf8-boundary.result.json",
        )
        names.forEach { name ->
            val envelope = example(name)
            assertTrue(name, StudyPalProtocol.encode(envelope).size <= StudyPalProtocol.MAX_MESSAGE_BYTES)
            assertEquals(envelope, json.decodeFromString<ProtocolEnvelope>(json.encodeToString(envelope)))
        }

        assertTrue(json.decodeFromJsonElement<FocusClientCapabilities>(example("02-client-capabilities.request.json").payload)
            .taskCompletionRequests)
        assertTrue(json.decodeFromJsonElement<FocusClientCapabilities>(example("02-client-capabilities.result.json").payload)
            .taskCompletionRequests)
        val query = json.decodeFromJsonElement<FocusGetTaskCompletionsPayload>(example("03-completions-empty.request.json").payload)
        FocusAccessoryProtocol.validateGetTaskCompletions(query)
        assertEquals(FocusGetTaskCompletionsPayload(10, 8192), query)

        val empty = json.decodeFromJsonElement<FocusTaskCompletionsPage>(example("03-completions-empty.result.json").payload)
        FocusAccessoryProtocol.validateTaskCompletionsPage(identity, empty)
        assertTrue(empty.items.isEmpty()); assertFalse(empty.more)
        val first = json.decodeFromJsonElement<FocusTaskCompletionsPage>(example("04-completions-first-page.result.json").payload)
        val second = json.decodeFromJsonElement<FocusTaskCompletionsPage>(example("06-completions-second-page.result.json").payload)
        FocusAccessoryProtocol.validateTaskCompletionsPage(identity, first)
        FocusAccessoryProtocol.validateTaskCompletionsPage(identity, second)
        assertEquals(10, first.items.size); assertTrue(first.more)
        assertEquals(10, second.items.size); assertFalse(second.more)
        assertTrue(first.items.map { it.eventId }.toSet().intersect(second.items.map { it.eventId }.toSet()).isEmpty())
        assertEquals(setOf(ClockQuality.SYNCED, ClockQuality.UNKNOWN), (first.items + second.items).map { it.clockQuality }.toSet())
        first.items.filter { it.clockQuality == ClockQuality.UNKNOWN }.forEach { assertEquals(null, it.createdAtUtc) }
        first.items.forEach { request ->
            val raw = example("04-completions-first-page.result.json").payload["items"]
            assertFalse(request.taskId.isBlank())
            assertFalse(request.occurrenceId.isBlank())
            assertEquals(1, request.schemaVersion)
            assertTrue(raw != null)
        }

        val ack = json.decodeFromJsonElement<FocusAckTaskCompletionsPayload>(example("05-ack-first-page.request.json").payload)
        FocusAccessoryProtocol.validateTaskCompletionReceipts(ack.receipts)
        val result = json.decodeFromJsonElement<FocusTaskCompletionsAckResult>(example("05-ack-first-page.result.json").payload)
        FocusAccessoryProtocol.validateTaskCompletionAck(ack.receipts.map { it.eventId }, result)
        assertEquals(FocusTaskCompletionStatus.entries.toSet(), ack.receipts.map { it.status }.toSet())
        val boundaryAck = json.decodeFromJsonElement<FocusAckTaskCompletionsPayload>(
            example("10-ack-utf8-boundary.request.json").payload)
        assertEquals(191, boundaryAck.receipts.single().message.toByteArray(Charsets.UTF_8).size)
        FocusAccessoryProtocol.validateTaskCompletionReceipts(boundaryAck.receipts)
        FocusAccessoryProtocol.validateTaskCompletionAck(boundaryAck.receipts.map { it.eventId },
            json.decodeFromJsonElement(example("10-ack-utf8-boundary.result.json").payload))

        val requestKeys = (example("04-completions-first-page.result.json").payload["items"]!!
            .let { it as kotlinx.serialization.json.JsonArray }.first() as JsonObject).keys
        assertEquals(setOf("schemaVersion","eventId","deviceId","worldId","worldEpoch","taskId","occurrenceId",
            "taskRevision","completionVersion","createdAtUtc","clockQuality","bootId"), requestKeys)
        assertFalse("sessionId" in requestKeys)
    }

    @Test fun invalidRangesIdentityClockAndAcknowledgementsAreRejectedLocally() {
        expectProtocol("INVALID_TASK_COMPLETION_REQUEST") {
            FocusAccessoryProtocol.validateGetTaskCompletions(FocusGetTaskCompletionsPayload(0, 8192))
        }
        expectProtocol("INVALID_TASK_COMPLETION_REQUEST") {
            FocusAccessoryProtocol.validateGetTaskCompletions(FocusGetTaskCompletionsPayload(11, 8192))
        }
        val valid = json.decodeFromJsonElement<FocusTaskCompletionsPage>(example("04-completions-first-page.result.json").payload).items.first()
        listOf(
            valid.copy(schemaVersion = 2),
            valid.copy(eventId = "bad"),
            valid.copy(taskRevision = -1),
            valid.copy(clockQuality = ClockQuality.ESTIMATED),
            valid.copy(clockQuality = ClockQuality.UNKNOWN),
            valid.copy(createdAtUtc = null),
            valid.copy(deviceId = "other"),
        ).forEach { invalid ->
            expectProtocol("INVALID_TASK_COMPLETION_REQUEST") {
                FocusAccessoryProtocol.validateTaskCompletion(identity, invalid)
            }
        }
        expectProtocol("INVALID_TASK_COMPLETION_REQUEST") {
            val oversizedEpoch = Long.MAX_VALUE
            FocusAccessoryProtocol.validateTaskCompletion(
                DeviceIdentity(valid.deviceId, valid.worldId, oversizedEpoch),
                valid.copy(worldEpoch = oversizedEpoch),
            )
        }
        expectProtocol("INVALID_TASK_COMPLETION_REQUEST") {
            FocusAccessoryProtocol.validateTaskCompletionsPage(identity, FocusTaskCompletionsPage(emptyList(), true))
        }
        expectProtocol("INVALID_TASK_COMPLETION_REQUEST") {
            FocusAccessoryProtocol.validateTaskCompletionsPage(identity, FocusTaskCompletionsPage(listOf(valid, valid), false))
        }
        expectProtocol("INVALID_TASK_COMPLETION_ACK") {
            FocusAccessoryProtocol.validateTaskCompletionReceipts(emptyList())
        }
        val receipt = FocusTaskCompletionReceipt(valid.eventId, FocusTaskCompletionStatus.APPLIED, "已完成")
        expectProtocol("INVALID_TASK_COMPLETION_ACK") {
            FocusAccessoryProtocol.validateTaskCompletionReceipts(listOf(receipt, receipt))
        }
        val chinese191 = "中".repeat(63) + "ab"
        val emoji191 = "🌱".repeat(47) + "中"
        assertEquals(191, chinese191.toByteArray(Charsets.UTF_8).size)
        assertEquals(191, emoji191.toByteArray(Charsets.UTF_8).size)
        FocusAccessoryProtocol.validateTaskCompletionReceipts(listOf(receipt.copy(message = chinese191)))
        FocusAccessoryProtocol.validateTaskCompletionReceipts(listOf(receipt.copy(message = emoji191)))
        for (message in listOf("", "   ", "\t", chinese191 + "c", emoji191 + "a")) {
            expectProtocol("INVALID_TASK_COMPLETION_ACK") {
                FocusAccessoryProtocol.validateTaskCompletionReceipts(listOf(receipt.copy(message = message)))
            }
        }
        expectProtocol("TASK_COMPLETION_ACK_MISMATCH") {
            FocusAccessoryProtocol.validateTaskCompletionAck(listOf(valid.eventId), FocusTaskCompletionsAckResult(emptyList()))
        }
    }

    @Test fun frozenDeviceErrorsKeepTheirRetryability() {
        val expected = mapOf(
            "error-invalid-client-capabilities.json" to ("INVALID_CLIENT_CAPABILITIES" to false),
            "error-client-capabilities-required.json" to ("CLIENT_CAPABILITIES_REQUIRED" to true),
            "error-invalid-task-completion-request.json" to ("INVALID_TASK_COMPLETION_REQUEST" to false),
            "error-invalid-task-completion-ack.json" to ("INVALID_TASK_COMPLETION_ACK" to false),
            "08-ack-conflicting-replay.error.json" to ("TASK_COMPLETION_ACK_CONFLICT" to false),
            "09-ack-not-served.error.json" to ("TASK_COMPLETION_NOT_SERVED" to true),
            "error-message-too-large.json" to ("MESSAGE_TOO_LARGE" to false),
            "error-storage-full.json" to ("STORAGE_FULL" to true),
        )
        expected.forEach { (name, expectedError) ->
            val envelope = example(name)
            assertEquals("ERROR", envelope.type)
            val error = json.decodeFromJsonElement<FocusProtocolError>(envelope.payload)
            assertEquals(expectedError.first, error.code)
            assertEquals(expectedError.second, error.retryable)
        }
    }
}
