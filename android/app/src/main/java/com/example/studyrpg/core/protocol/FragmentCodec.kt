package com.example.studyrpg.core.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A frame's 12-byte header is little endian; lengths always count UTF-8 bytes. */
object FragmentCodec {
    fun split(body: ByteArray, msgSeq: Long, mtu: Int = 23): List<ByteArray> {
        require(msgSeq in 0..0xffff_ffffL)
        require(body.size in 1..StudyPalProtocol.MAX_MESSAGE_BYTES)
        require(mtu in 23..517)
        val capacity = mtu - 3 - StudyPalProtocol.HEADER_BYTES
        val count = (body.size + capacity - 1) / capacity
        require(count <= StudyPalProtocol.MAX_PARTS)
        return List(count) { index ->
            val start = index * capacity
            val size = minOf(capacity, body.size - start)
            ByteBuffer.allocate(StudyPalProtocol.HEADER_BYTES + size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(msgSeq.toInt()).putShort(index.toShort()).putShort(count.toShort()).putInt(body.size)
                .put(body, start, size).array()
        }
    }
}

/** One in-flight message per direction. No allocation follows an unvalidated peer length. */
class FragmentReassembler(private val clockMillis: () -> Long) {
    private var sequence: Long? = null
    private var total = 0
    private var startedAt = 0L
    private var parts = arrayOfNulls<ByteArray>(0)
    private var receivedBytes = 0

    @Synchronized fun reset() { sequence = null; total = 0; parts = arrayOfNulls(0); receivedBytes = 0 }

    @Synchronized fun expire(): Boolean {
        if (sequence != null && clockMillis() - startedAt >= StudyPalProtocol.FRAGMENT_TIMEOUT_MS) {
            reset()
            return true
        }
        return false
    }

    @Synchronized fun accept(frame: ByteArray, mtu: Int = 23): ByteArray? {
        expire()
        require(frame.size > StudyPalProtocol.HEADER_BYTES && frame.size <= mtu - 3) { "INVALID_FRAME_LENGTH" }
        val buffer = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        val seq = buffer.int.toLong() and 0xffff_ffffL
        val index = buffer.short.toInt() and 0xffff
        val count = buffer.short.toInt() and 0xffff
        val length = buffer.int.toLong() and 0xffff_ffffL
        require(count in 1..StudyPalProtocol.MAX_PARTS && index < count) { "INVALID_PART_INDEX" }
        require(length in 1..StudyPalProtocol.MAX_MESSAGE_BYTES.toLong() && count <= length) { "INVALID_MESSAGE_LENGTH" }
        val payload = ByteArray(buffer.remaining()).also { buffer.get(it) }
        if (sequence == null) {
            sequence = seq; total = length.toInt(); startedAt = clockMillis(); parts = arrayOfNulls(count)
        }
        require(sequence == seq) { "FRAGMENT_BUSY" }
        if (parts.size != count || total != length.toInt()) { reset(); throw IllegalArgumentException("FRAGMENT_METADATA_MISMATCH") }
        val prior = parts[index]
        if (prior != null) {
            if (!prior.contentEquals(payload)) { reset(); throw IllegalArgumentException("FRAGMENT_PAYLOAD_MISMATCH") }
            return null
        }
        if (receivedBytes + payload.size > total) { reset(); throw IllegalArgumentException("FRAGMENT_LENGTH_OVERFLOW") }
        parts[index] = payload
        receivedBytes += payload.size
        if (parts.any { it == null }) return null
        if (receivedBytes != total) { reset(); throw IllegalArgumentException("FRAGMENT_TOTAL_MISMATCH") }
        val output = ByteArray(total)
        var offset = 0
        parts.forEach { part -> part!!.copyInto(output, offset); offset += part.size }
        reset()
        return output
    }
}
