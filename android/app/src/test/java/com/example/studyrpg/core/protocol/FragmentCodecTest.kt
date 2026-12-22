package com.example.studyrpg.core.protocol

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.int
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class FragmentCodecTest {
    @Test fun sharedFirmwareFrameVectorsMatchKotlinCodec() {
        val fixture = javaClass.classLoader!!.getResource("protocol/frame-vectors.json")!!.readText()
        val vectors = StudyPalProtocol.json.parseToJsonElement(fixture).jsonObject.getValue("vectors").jsonArray
        for (entry in vectors) {
            val value = entry.jsonObject
            val frames = FragmentCodec.split(value.getValue("bodyUtf8").jsonPrimitive.content.toByteArray(Charsets.UTF_8),
                value.getValue("msgSeq").jsonPrimitive.long, value.getValue("mtu").jsonPrimitive.int)
            val encoded = frames.map { frame -> frame.joinToString("") { "%02x".format(it) } }
            assertEquals(value.getValue("framesHex").jsonArray.map { it.jsonPrimitive.content }, encoded)
        }
    }

    @Test fun mtu23CarriesMaximumMessageIn1024Parts() {
        val source = ByteArray(8192) { (it % 251).toByte() }
        val frames = FragmentCodec.split(source, 0xffff_ffffL, 23)
        assertEquals(1024, frames.size); assertTrue(frames.all { it.size == 20 })
        val reassembler = FragmentReassembler { 0L }
        var decoded: ByteArray? = null
        frames.forEach { reassembler.accept(it)?.let { result -> decoded = result } }
        assertArrayEquals(source, decoded)
        assertEquals(0xff, frames.first()[0].toInt() and 0xff)
    }

    @Test fun chineseMultiByteDataSurvivesOutOfOrderAndDuplicateParts() {
        val message = ProtocolEnvelope(type = "TEST", payload = buildJsonObject { put("title", "高数第二章练习🌱".repeat(100)) })
        val bytes = StudyPalProtocol.encode(message)
        val frames = FragmentCodec.split(bytes, 7)
        val assembler = FragmentReassembler { 10L }
        assertNull(assembler.accept(frames[0])); assertNull(assembler.accept(frames[0]))
        var decoded: ByteArray? = null
        frames.drop(1).shuffled(Random(88)).forEach { assembler.accept(it)?.let { full -> decoded = full } }
        assertEquals(message, StudyPalProtocol.decode(requireNotNull(decoded)))
    }

    @Test fun missingFragmentExpiresWithoutReturningPartialBody() {
        var clock = 0L
        val assembler = FragmentReassembler { clock }
        val frames = FragmentCodec.split(ByteArray(32), 1)
        assertNull(assembler.accept(frames[0]))
        clock = 9999; assertFalse(assembler.expire())
        clock = 10000; assertTrue(assembler.expire())
        assertNull(assembler.accept(frames[1])); assertNull(assembler.accept(frames[2])); assertNull(assembler.accept(frames[3]))
    }

    @Test fun malformedHeaderCannotAllocateHugeBuffer() {
        val frame = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN).putInt(1).putShort(0).putShort(1).putInt(-1).put(0).array()
        assertThrows(IllegalArgumentException::class.java) { FragmentReassembler { 0 }.accept(frame) }
    }

    @Test fun conflictingDuplicateIsRejectedAndClearsAssembly() {
        val frames = FragmentCodec.split(ByteArray(40) { 5 }, 2)
        val assembler = FragmentReassembler { 0 }
        assembler.accept(frames[0])
        assertThrows(IllegalArgumentException::class.java) { assembler.accept(frames[0].copyOf().also { it[12] = 9 }) }
        assertNull(assembler.accept(frames[1]))
    }

    @Test fun interleavedMessagesNeverMix() {
        val assembler = FragmentReassembler { 0 }
        assembler.accept(FragmentCodec.split(ByteArray(32), 1)[0])
        assertThrows(IllegalArgumentException::class.java) { assembler.accept(FragmentCodec.split(ByteArray(32), 2)[1]) }
    }

    @Test fun largeMtuUsesNegotiatedSizeAndUtf8RejectsCorruption() {
        assertEquals(3, FragmentCodec.split(ByteArray(1024), 1, 517).size)
        assertThrows(Exception::class.java) { StudyPalProtocol.decode(byteArrayOf(0xc3.toByte(), 0x28)) }
    }

    @Test fun byteBoundedPagesStayBelowLimitWithChineseTaskSummaries() {
        val items = List(50) { buildJsonObject { put("id", it); put("title", "汉".repeat(500)) } }
        val makeEnvelope: (List<kotlinx.serialization.json.JsonObject>) -> ProtocolEnvelope = { page ->
            ProtocolEnvelope(type = "TASK_QUEUE_STAGE", payload = buildJsonObject { put("items", kotlinx.serialization.json.JsonArray(page)) })
        }
        val pages = ProtocolPages.splitItems(items, makeEnvelope)
        assertEquals(items, pages.flatten())
        assertTrue(pages.all { it.size <= 20 && StudyPalProtocol.encode(makeEnvelope(it)).size <= 8192 })
        assertTrue(pages.size > 3)
    }
}
