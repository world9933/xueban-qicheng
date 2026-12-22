package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.model.*
import com.example.studyrpg.expedition.core.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class ExpeditionSnapshotTransportTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private val epoch = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
    private fun fresh() = V6Engine.migrate(ExpeditionReducer(content).newWorldV5("transport-world", "transport-device", "controller", "expedition-simulator"), epoch)
    private fun device(state: ExpeditionDeviceState, store: MemoryExpeditionStore = MemoryExpeditionStore()): ExpeditionDevice {
        store.value = state
        return ExpeditionDevice(content, store, ManualExpeditionClock(), "expedition-simulator", "controller", deferBootRecovery = true)
    }

    @Test fun originalIdentityManifestAndOptInGzipBothPreserveUnicodeExactly() {
        val raw = "{\"title\":\"${"中文🌱航图与来源".repeat(2000)}\"}"
        val identity = ExpeditionSnapshotTransport.pack(raw, 7)
        assertEquals("identity", identity.manifest.encoding)
        val old = expeditionJson.decodeFromString<ExpeditionSnapshotManifest>("""{"bytes":${identity.bytes.size},"sha256":"${identity.manifest.sha256}","revision":7}""")
        assertEquals(raw, ExpeditionSnapshotTransport.unpack(old, identity.bytes))
        val gzip = ExpeditionSnapshotTransport.pack(raw, 7, acceptGzip = true)
        assertEquals("gzip", gzip.manifest.encoding)
        assertTrue(gzip.bytes.size < identity.bytes.size)
        assertEquals(raw, ExpeditionSnapshotTransport.unpack(gzip.manifest, gzip.bytes))
        val receiver = ExpeditionSnapshotReceiver(gzip.manifest)
        gzip.bytes.asList().chunked(ExpeditionSnapshotTransport.CHUNK_BYTES).forEachIndexed { index, chunk -> receiver.accept(index, chunk.toByteArray()) }
        assertEquals(raw, receiver.finish())
    }

    @Test fun boundsCorruptionIncompleteChunksAndUnknownEncodingAreRejected() {
        val raw = "abcdef".repeat(2000)
        val gzip = ExpeditionSnapshotTransport.pack(raw, 1, acceptGzip = true)
        assertThrows(IllegalArgumentException::class.java) { ExpeditionSnapshotTransport.pack(raw, 1, true, ExpeditionSnapshotLimits(100000, 100)) }
        assertThrows(IllegalArgumentException::class.java) { ExpeditionSnapshotTransport.unpack(gzip.manifest, gzip.bytes, ExpeditionSnapshotLimits(100000, 100)) }
        // A lying small decoded length must be caught during streaming inflation, before output grows.
        assertThrows(IllegalArgumentException::class.java) { ExpeditionSnapshotTransport.unpack(gzip.manifest.copy(decodedBytes = 32), gzip.bytes) }
        assertThrows(IllegalArgumentException::class.java) { ExpeditionSnapshotReceiver(gzip.manifest.copy(bytes = -1)) }
        assertThrows(IllegalArgumentException::class.java) { ExpeditionSnapshotReceiver(gzip.manifest.copy(encoding = "unknown")) }
        assertThrows(IllegalArgumentException::class.java) { ExpeditionSnapshotReceiver(gzip.manifest.copy(decodedSha256 = null)) }
        val damaged = gzip.bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) { ExpeditionSnapshotTransport.unpack(gzip.manifest, damaged) }
        assertThrows(IllegalArgumentException::class.java) { ExpeditionSnapshotTransport.unpack(gzip.manifest.copy(decodedSha256 = "0".repeat(64)), gzip.bytes) }
        val receiver = ExpeditionSnapshotReceiver(gzip.manifest)
        assertThrows(IllegalArgumentException::class.java) { receiver.finish() }
        assertThrows(IllegalArgumentException::class.java) { receiver.accept(1, gzip.bytes) }
        val truncated = gzip.bytes.copyOf(gzip.bytes.size - 5)
        assertThrows(Exception::class.java) { ExpeditionSnapshotTransport.unpack(gzip.manifest.copy(bytes = truncated.size, sha256 = expeditionSha(truncated)), truncated) }
    }

    @Test fun linkNegotiatesLegacyFallbackAndFailedFetchNeverAcknowledges() {
        val state = ExpeditionDeviceState(fresh(), taskQueue = listOf(ExpeditionTask("occ", "task", "星图中文任务".repeat(300))))
        val device = device(state)
        val expected = device.exportBackup()
        val modern = ExpeditionLink(device, mtu = 23)
        assertEquals(expected, modern.fetchRaw())
        assertEquals("gzip", modern.lastSnapshotTransfer!!.encoding)
        assertEquals(expected, modern.fetchRaw(acceptGzip = false))
        assertEquals("identity", modern.lastSnapshotTransfer!!.encoding)
        val oldSender = ExpeditionLink(device, mtu = 23, supportsSnapshotGzip = false)
        assertEquals(expected, oldSender.fetchRaw())
        assertEquals("identity", oldSender.lastSnapshotTransfer!!.encoding)
        modern.dropNextResponse = true
        assertThrows(Exception::class.java) { modern.fetchRaw() }
        assertEquals(state, device.durableState())
        assertEquals(0L, device.durableState().acknowledgedRevision)
        assertEquals(expected, modern.fetchRaw())
    }

    @Test fun acknowledgementRetainsUnconfirmedHistoryAndIsRetrySafe() {
        val original = ExpeditionDeviceState(fresh().copy(revision = 1100),
            journal = (1L..1100).map { ExpeditionJournalEntry(it, "action-$it", "CREDIT_FOCUS", "OK") })
        val store = MemoryExpeditionStore()
        val d = device(original, store)
        d.acknowledge(1000)
        val partial = d.durableState()
        assertEquals((745L..1100).toList(), partial.journal.map { it.revision })
        assertEquals(100L, partial.journal.count { it.revision > 1000 }.toLong())
        assertEquals(original.snapshot, partial.snapshot)
        assertEquals(original.sessions, partial.sessions); assertEquals(original.receipts, partial.receipts)
        d.acknowledge(1000); d.acknowledge(900)
        assertEquals(partial, d.durableState())
        d.acknowledge(1100)
        assertEquals((845L..1100).toList(), d.durableState().journal.map { it.revision })
        assertThrows(IllegalArgumentException::class.java) { d.acknowledge(1101) }
        val failureStore = MemoryExpeditionStore()
        val failed = device(original, failureStore)
        failureStore.failNextWrite = true
        assertThrows(Exception::class.java) { failed.acknowledge(1000) }
        assertEquals(original, failed.durableState())
    }

    @Test(timeout = 60000) fun reportTenYearDeviceArchiveWithTwoDailySessionsAndMtu23Transfer() {
        val started = System.nanoTime()
        val reducer = ExpeditionReducer(content)
        var snapshot = fresh()
        val sessions = ArrayList<FocusSession>(7300)
        val receipts = ArrayList<FocusVoyageReceipt>(7300)
        val completions = ArrayList<TaskCompletionEvent>()
        fun action(kind: ExpeditionActionKind, checkpoint: FocusCheckpoint? = null, option: String? = null, now: Long): ExpeditionReduction {
            val a = ExpeditionAction("fixture-${snapshot.lastActionSeq + 1}", snapshot.lastActionSeq + 1, snapshot.worldId, snapshot.worldEpoch,
                kind, checkpoint = checkpoint, optionId = option, utcMillis = now)
            return reducer.reduce(snapshot, a).also { assertTrue(it.result.toString(), it.result.accepted); snapshot = it.snapshot }
        }
        repeat(3650) { day -> repeat(2) { slot ->
            val ordinal = day * 2 + slot
            val id = "day-$day-session-$slot"
            val task = "task-${ordinal % 7}"
            val title = "真实任务 ${ordinal % 7} · 阅读与练习"
            val occurrence = "occ-$day-$slot"
            val date = LocalDate.of(2026, 1, 1).plusDays(day.toLong()).toString()
            val startUtc = epoch + day * 86400000L + slot * 7200000L
            val endUtc = startUtc + 5400000
            snapshot = V6Engine.advance(snapshot, startUtc)
            val before = snapshot.v6!!.universe
            action(ExpeditionActionKind.CREDIT_FOCUS, FocusCheckpoint(id, 5400, taskId = task, taskTitle = title,
                taskPath = "长期任务 / 学习", listName = "日常专注", occurrenceId = occurrence, projectId = "workshop",
                rewardRulesVersion = 6, effectiveDateSeconds = mapOf(date to 5400L), utcMillis = endUtc), now = endUtc)
            val after = snapshot.v6!!.universe
            val ids = (before.completedPlanets until after.completedPlanets).map { V6Universe.planet(after, it).id } +
                (before.completedAsteroids until after.completedAsteroids).map { "a$it" }
            sessions += FocusSession(id, snapshot.deviceId, snapshot.worldId, occurrence, task, title,
                taskPath = listOf("长期任务", "学习"), listName = "日常专注", taskRevision = day.toLong() + 1,
                plannedSeconds = 5400, effectiveSeconds = 5400, committedEffectiveSeconds = 5400,
                lockMode = LockMode.UNLOCKED, endReason = SessionEndReason.TARGET_REACHED, rulesVersion = 6,
                clockQuality = ClockQuality.SYNCED, settled = true, projectId = "workshop",
                segments = listOf(FocusSegment("$id:0", 0, 5400, startUtc, endUtc, date, 0)))
            receipts += FocusVoyageReceipt(id, title, endUtc, 5400, 5400, 0, 10800, 0, SessionEndReason.TARGET_REACHED,
                goalSeconds = 5400, celestialIds = ids, surveySeconds = (after.surveyUnits - before.surveyUnits) / 2)
            if (ordinal % 3 == 0) completions += TaskCompletionEvent("complete-$id", id, occurrence, task, day.toLong() + 1, 1,
                title, TaskCompletionStatus.APPLIED, "已归档的任务完成结果", endUtc)
            V6Universe.nextUpgrade(after)?.takeIf { after.totalRealSeconds >= it.requiredRealSeconds }?.let {
                action(ExpeditionActionKind.V6_COMMAND, option = "surveyUpgrade", now = endUtc)
            }
        } }
        val generatedMs = (System.nanoTime() - started) / 1_000_000.0
        val journal = ((snapshot.revision - 255)..snapshot.revision).map { rev ->
            ExpeditionJournalEntry(rev, UUID(0, rev).toString(), "CREDIT_FOCUS", "OK")
        }
        val state = ExpeditionDeviceState(snapshot, sessions = sessions, receipts = receipts, taskCompletions = completions,
            journal = journal, acknowledgedRevision = snapshot.revision, plannedSeconds = 5400, selectedLockMode = LockMode.UNLOCKED)
        assertEquals(10950L * 3600, sessions.sumOf { it.effectiveSeconds })
        assertEquals(7300, state.sessions.size); assertEquals(7300, state.receipts.size)
        assertEquals(5, snapshot.v6!!.universe.arrayLevel)
        assertEquals(26_280, snapshot.v6!!.encounters.size)
        val encodeStart = System.nanoTime()
        val raw = expeditionJson.encodeToString(state)
        val encodeMs = (System.nanoTime() - encodeStart) / 1_000_000.0
        val rawBytes = raw.toByteArray(Charsets.UTF_8).size
        assertTrue("Fixture must cover the old cap regression", rawBytes > 8 * 1024 * 1024)
        assertTrue(rawBytes <= ExpeditionSnapshotLimits().maxDecodedBytes)
        // Count the exact JSON bytes of an explicitly modelled untrimmed diagnostic stream,
        // without allocating a second huge DeviceState or hundred-megabyte string.
        val rawJournalCount = 7300 * 94L // 90 minute checkpoints + 4 start/end/idle lifecycle events.
        var untrimmedJournalBytes = 2L
        for (rev in 1..rawJournalCount) {
            val event = ExpeditionJournalEntry(rev, UUID(0, rev).toString(), if (rev % 94 < 90) "CREDIT_FOCUS" else "SET_FOCUS_STATE", "OK")
            untrimmedJournalBytes += expeditionJson.encodeToString(event).toByteArray(Charsets.UTF_8).size + if (rev == 1L) 0 else 1
        }
        val retainedJournalBytes = expeditionJson.encodeToString(journal).toByteArray(Charsets.UTF_8).size
        val estimatedUntrimmedDeviceBytes = rawBytes.toLong() - retainedJournalBytes + untrimmedJournalBytes
        val packStart = System.nanoTime()
        val packed = ExpeditionSnapshotTransport.pack(raw, snapshot.revision, acceptGzip = true)
        val packMs = (System.nanoTime() - packStart) / 1_000_000.0
        val unpackStart = System.nanoTime()
        assertEquals(raw, ExpeditionSnapshotTransport.unpack(packed.manifest, packed.bytes))
        val unpackMs = (System.nanoTime() - unpackStart) / 1_000_000.0
        val d = device(state)
        val link = ExpeditionLink(d, mtu = 23)
        val transferStart = System.nanoTime()
        assertEquals(raw, link.fetchRaw())
        val transferMs = (System.nanoTime() - transferStart) / 1_000_000.0
        assertEquals(state, d.durableState())
        assertEquals("gzip", link.lastSnapshotTransfer!!.encoding)
        println("V6_DEVICE_ARCHIVE days=3650 dailyMinutes=180 sessions=${sessions.size} segments=${sessions.sumOf { it.segments.size }} receipts=${receipts.size} receiptCelestialIds=${receipts.sumOf { it.celestialIds.size }} taskCompletions=${completions.size} journal=${journal.size} snapshotJsonBytes=${expeditionJson.encodeToString(snapshot).toByteArray(Charsets.UTF_8).size} deviceJsonBytes=$rawBytes gzipBytes=${packed.bytes.size} compressionRatio=${packed.bytes.size.toDouble() / rawBytes} generationMs=$generatedMs jsonEncodeMs=$encodeMs gzipPackMs=$packMs gzipUnpackMs=$unpackMs mtu23RoundTripMs=$transferMs mtu23Frames=${link.lastSnapshotTransfer!!.frames}")
        println("V6_UNTRIMMED_MODEL entries=$rawJournalCount journalJsonBytes=$untrimmedJournalBytes estimatedDeviceJsonBytes=$estimatedUntrimmedDeviceBytes model=90_minute_checkpoints_plus_4_lifecycle_events_per_90min_session actualUntrimmedTransferRun=false")
        println("V6_DEVICE_HOST java=${System.getProperty("java.version")} os=${System.getProperty("os.name")} arch=${System.getProperty("os.arch")} processors=${Runtime.getRuntime().availableProcessors()} elapsedMs=${(System.nanoTime() - started) / 1_000_000.0} androidRuntime=false physicalBle=false diskFsync=false roomAccept=false")
    }
}
