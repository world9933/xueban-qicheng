package com.example.studyrpg.core.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID

object StudyPalProtocol {
    const val SERVICE_UUID = "6dc80001-79b6-4c27-9a18-9820b15f3e40"
    const val RX_UUID = "6dc80002-79b6-4c27-9a18-9820b15f3e40"
    const val TX_UUID = "6dc80003-79b6-4c27-9a18-9820b15f3e40"
    const val CCC_UUID = "00002902-0000-1000-8000-00805f9b34fb"
    const val HEADER_BYTES = 12
    const val MAX_MESSAGE_BYTES = 8192
    const val MAX_PARTS = 1024
    const val FRAGMENT_TIMEOUT_MS = 10_000L
    const val RESPONSE_TIMEOUT_MS = 5_000L
    const val MAX_ATTEMPTS = 3
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    val economicKinds = setOf("START_BUILD", "SET_NEXT_PLANT", "START_CRAFT", "BUY_DECOR", "APPLY_LAYOUT", "EQUIP_PARTNER", "RENAME_PARTNER", "CLAIM_TASK_COMPLETION")

    fun encode(message: ProtocolEnvelope): ByteArray = json.encodeToString(message).toByteArray(Charsets.UTF_8).also {
        require(it.size in 1..MAX_MESSAGE_BYTES) { "MESSAGE_TOO_LARGE" }
    }
    fun decode(bytes: ByteArray): ProtocolEnvelope {
        require(bytes.size in 1..MAX_MESSAGE_BYTES) { "MESSAGE_TOO_LARGE" }
        return json.decodeFromString<ProtocolEnvelope>(decodeUtf8(bytes)).also {
            require(it.messageId.isNotBlank() && it.type.isNotBlank()) { "INVALID_ENVELOPE" }
        }
    }
    fun decodeUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
}

@Serializable data class ProtocolVersion(val major: Int = 1, val minor: Int = 0)

@Serializable data class ProtocolEnvelope(
    val protocol: ProtocolVersion = ProtocolVersion(),
    val messageId: String = UUID.randomUUID().toString(),
    val type: String,
    val deviceId: String? = null,
    val worldId: String? = null,
    val worldEpoch: Long? = null,
    val payload: JsonObject = JsonObject(emptyMap()),
) {
    fun addressedTo(identity: DeviceIdentity) = copy(deviceId = identity.deviceId, worldId = identity.worldId, worldEpoch = identity.worldEpoch)
}

@Serializable data class DeviceIdentity(val deviceId: String, val worldId: String, val worldEpoch: Long) {
    init { require(deviceId.isNotBlank() && worldId.isNotBlank() && worldEpoch >= 1) }
}

@Serializable data class DeviceCapabilities(
    val timer: Boolean = false,
    val lockControl: Boolean = false,
    val drawerSensor: Boolean = false,
    val lockFeedback: Boolean = false,
    val screen: Boolean = false,
    // Legacy HELLO wire field; this edition provides no playback or sound settings.
    val sound: Boolean = false,
    val vibration: Boolean = false,
    val battery: Boolean = false,
    val worldEngine: Boolean = false,
    val maxTaskItems: Int = 0,
    val displayWidth: Int = 0,
    val displayHeight: Int = 0,
    val commandAbandon: Boolean = false,
    val expedition: Boolean = false,
    val slotOccupancySensor: Boolean = false,
    val sensorSequence: Boolean = false,
    val sensorSampleTimestamp: Boolean = false,
    val sensorSource: String = "UNKNOWN",
    val transactionalTaskQueue: Boolean = false,
    val focusAccessory: Boolean = false,
    val taskCompletionRequests: Boolean = false,
)

@Serializable data class DeviceHello(
    val protocolMajor: Int = 1,
    val protocolMinor: Int = 0,
    val firmwareVersion: String,
    val rulesVersion: Int,
    val contentVersion: Int,
    val assetVersion: Int,
    val deviceId: String,
    val worldId: String,
    val worldEpoch: Long,
    val worldRevision: Long,
    val lastEventSeq: Long,
    val firstAvailableEventSeq: Long = 1,
    val controllerHighWater: Long = 0,
    val capabilities: DeviceCapabilities,
    val currentSession: JsonObject? = null,
    val worldMode: String = "HOME_V1",
) {
    val identity get() = DeviceIdentity(deviceId, worldId, worldEpoch)
    val canWriteWorld get() = supportsMode("HOME_V1", 1)
    val canSyncFocusAccessory get() =
        protocolMajor == 1 &&
            protocolMinor >= 1 &&
            rulesVersion == 6 &&
            worldMode == "FOCUS_V1" &&
            capabilities.timer &&
            capabilities.screen &&
            capabilities.transactionalTaskQueue &&
            capabilities.focusAccessory &&
            !capabilities.worldEngine &&
            !capabilities.expedition
    fun supportsMode(mode: String, rules: Int): Boolean = protocolMajor == 1 && worldMode == mode &&
        rulesVersion == rules && capabilities.worldEngine && capabilities.timer && when (mode) {
            "HOME_V1" -> rules == 1
            "EXPEDITION" -> rules in setOf(2, 4, 5, 6) && protocolMinor >= 1 && capabilities.expedition &&
                (rules < 5 || capabilities.transactionalTaskQueue)
            else -> false
        }
}

class ProtocolException(val code: String, detail: String = code, cause: Throwable? = null) : Exception(detail, cause)
