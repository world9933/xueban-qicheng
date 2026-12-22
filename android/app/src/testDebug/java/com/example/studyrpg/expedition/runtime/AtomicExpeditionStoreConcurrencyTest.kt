package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.expedition.core.ExpeditionContent
import com.example.studyrpg.expedition.core.ExpeditionReducer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AtomicExpeditionStoreConcurrencyTest {
    @get:Rule val temporary = TemporaryFolder()
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private fun seed() = ExpeditionDeviceState(ExpeditionReducer(content).newWorldV5("store-world", "store-device", "controller", "expedition-simulator"))

    @Test fun separateInstancesAndCanonicalAliasesReadCompleteGenerationsDuringRotation() {
        val directory = temporary.newFolder("concurrent-read")
        val alias = File(directory, "../${directory.name}/.")
        val seed = seed()
        AtomicExpeditionStore(directory).write(seed)
        val pool = Executors.newFixedThreadPool(3)
        val barrier = CyclicBarrier(3)
        val rounds = 128
        try {
            val writer = pool.submit {
                val store = AtomicExpeditionStore(directory)
                for (revision in 1..rounds) {
                    barrier.await(30, TimeUnit.SECONDS)
                    store.write(seed.copy(queueRevision = revision.toLong(), plannedSeconds = 60L + revision,
                        lowMotion = revision % 2 == 0))
                    barrier.await(30, TimeUnit.SECONDS)
                }
            }
            val readers = (0..1).map { reader -> pool.submit {
                var lastRevision = 0L
                repeat(rounds) {
                    barrier.await(30, TimeUnit.SECONDS)
                    // The UI/instrumentation opens a new store for each poll; it does not share a store monitor.
                    val loaded = requireNotNull(AtomicExpeditionStore(if (reader == 0) directory else alias).read())
                    assertTrue("A reader must not roll back a published generation", loaded.queueRevision >= lastRevision)
                    if (loaded.queueRevision > 0) {
                        assertEquals(60L + loaded.queueRevision, loaded.plannedSeconds)
                        assertEquals(loaded.queueRevision % 2L == 0L, loaded.lowMotion)
                    }
                    assertEquals(seed.snapshot, loaded.snapshot)
                    lastRevision = loaded.queueRevision
                    barrier.await(30, TimeUnit.SECONDS)
                }
            } }
            (listOf(writer) + readers).forEach { it.get(60, TimeUnit.SECONDS) }
            assertEquals(rounds.toLong(), AtomicExpeditionStore(alias).read()!!.queueRevision)
            val generations = (0..1).map { index ->
                expeditionJson.parseToJsonElement(File(directory, "expedition.slot$index.json").readText()).jsonObject.getValue("generation").jsonPrimitive.long
            }.sorted()
            assertEquals(listOf(rounds.toLong(), rounds + 1L), generations)
        } finally {
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test fun simultaneousWritersDoNotSharePendingFileOrReuseGenerations() {
        val directory = temporary.newFolder("concurrent-write")
        val seed = seed()
        AtomicExpeditionStore(directory).write(seed)
        val pool = Executors.newFixedThreadPool(2)
        val barrier = CyclicBarrier(2)
        val rounds = 40
        try {
            val writers = (0..1).map { writer -> pool.submit {
                val store = AtomicExpeditionStore(if (writer == 0) directory else File(directory, "../${directory.name}"))
                repeat(rounds) { index ->
                    barrier.await(30, TimeUnit.SECONDS)
                    store.write(seed.copy(queueRevision = (writer * rounds + index + 1).toLong()))
                    barrier.await(30, TimeUnit.SECONDS)
                }
            } }
            writers.forEach { it.get(60, TimeUnit.SECONDS) }
            assertNotNull(AtomicExpeditionStore(directory).read())
            val generations = (0..1).map { index ->
                expeditionJson.parseToJsonElement(File(directory, "expedition.slot$index.json").readText()).jsonObject.getValue("generation").jsonPrimitive.long
            }.sorted()
            assertEquals(listOf(rounds * 2L, rounds * 2L + 1L), generations)
            assertFalse(File(directory, "expedition.pending").exists())
        } finally {
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test fun newReaderStillBlocksOnAnActuallyCorruptedCommittedSlot() {
        val directory = temporary.newFolder("real-damage")
        val store = AtomicExpeditionStore(directory)
        val seed = seed()
        store.write(seed)
        store.write(seed.copy(queueRevision = 1))
        val damaged = File(directory, "expedition.slot0.json")
        damaged.writeText("incomplete committed payload")
        val original = damaged.readBytes()
        val error = runCatching { AtomicExpeditionStore(File(directory, ".")).read() }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("损坏的已提交版本"))
        assertArrayEquals(original, damaged.readBytes())
        assertTrue(runCatching { store.write(seed) }.isFailure)
    }

    @Test fun legacyPlaybackPreferenceIsIgnoredWithoutLosingSavedState() {
        val directory = temporary.newFolder("legacy-preference")
        val store = AtomicExpeditionStore(directory)
        val saved = seed().copy(queueRevision = 12, plannedSeconds = 2700, lowMotion = true)
        store.write(saved)
        val slot = File(directory, "expedition.slot1.json")
        val original = expeditionJson.parseToJsonElement(slot.readText()).jsonObject
        val payload = expeditionJson.parseToJsonElement(original.getValue("payload").jsonPrimitive.content).jsonObject
        val legacyPayload = JsonObject(payload + ("soundEnabled" to JsonPrimitive(true))).toString()
        slot.writeText(JsonObject(original + mapOf(
            "payload" to JsonPrimitive(legacyPayload),
            "sha256" to JsonPrimitive(expeditionSha(legacyPayload.toByteArray(Charsets.UTF_8)))
        )).toString())

        assertEquals(saved, store.read())
        store.write(requireNotNull(store.read()))
        val rewritten = expeditionJson.parseToJsonElement(File(directory, "expedition.slot0.json").readText()).jsonObject
        val rewrittenPayload = expeditionJson.parseToJsonElement(rewritten.getValue("payload").jsonPrimitive.content).jsonObject
        assertFalse(rewrittenPayload.containsKey("soundEnabled"))
        assertEquals(saved, store.read())
    }
}
