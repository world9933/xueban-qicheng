package com.example.studyrpg.core.protocol

import com.example.studyrpg.core.model.CommandResult
import com.example.studyrpg.core.model.DeviceEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.security.MessageDigest

@Serializable data class DeviceEventPage(val fromSeq: Long, val toSeq: Long, val events: List<DeviceEvent>, val more: Boolean, val worldRevision: Long)
@Serializable data class CommandStatusReply(val known: Boolean, val controllerHighWater: Long, val result: CommandResult? = null)
@Serializable data class SnapshotChunk(val snapshotId: String, val revision: Long, val lastEventSeq: Long, val partIndex: Int, val partCount: Int, val totalBytes: Int, val sha256: String, val data: String)

object ProtocolPages {
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    fun base64(bytes: ByteArray): String = kotlin.io.encoding.Base64.Default.encode(bytes)
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    fun unbase64(value: String): ByteArray = kotlin.io.encoding.Base64.Default.decode(value)
    /** Pages are bounded by encoded envelope bytes, including metadata and Chinese UTF-8. */
    fun splitItems(items: List<JsonObject>, envelope: (List<JsonObject>) -> ProtocolEnvelope): List<List<JsonObject>> {
        if (items.isEmpty()) return listOf(emptyList())
        val pages = mutableListOf<List<JsonObject>>()
        var current = mutableListOf<JsonObject>()
        for (item in items) {
            val candidate = current + item
            val fits = candidate.size <= 20 && runCatching { StudyPalProtocol.encode(envelope(candidate)) }.isSuccess
            if (!fits && current.isNotEmpty()) { pages += current.toList(); current = mutableListOf() }
            current += item
            require(current.size <= 20 && runCatching { StudyPalProtocol.encode(envelope(current)) }.isSuccess) { "ITEM_TOO_LARGE" }
        }
        if (current.isNotEmpty()) pages += current
        return pages
    }

    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
