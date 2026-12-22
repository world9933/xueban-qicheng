package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.model.*
import com.example.studyrpg.expedition.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/** Real elapsed-time accounting with a controllable clock; demo acceleration is tested separately. */
class ExpeditionRuntimeTest {
    @get:Rule val temporary = TemporaryFolder()
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private class Rig(val clock: ManualExpeditionClock, val store: MemoryExpeditionStore, val device: ExpeditionDevice)
    private fun rig(profile: String = "expedition-simulator"): Rig {
        val clock = ManualExpeditionClock()
        val store = MemoryExpeditionStore()
        return Rig(clock, store, legacyExpeditionDevice(content, store, clock, profile, "controller"))
    }
    private fun action(device: ExpeditionDevice, kind: ExpeditionActionKind, expedition: Int? = null): ExpeditionAction {
        val s = device.state.snapshot
        return ExpeditionAction("test-${s.lastActionSeq + 1}", s.lastActionSeq + 1, s.worldId,
            s.worldEpoch, kind, expeditionId = expedition)
    }
    private fun selectFirst(device: ExpeditionDevice) {
        assertTrue(device.applyHardwareAction(action(device, ExpeditionActionKind.SKIP_TUTORIAL)).result.accepted)
        assertTrue(device.applyHardwareAction(action(device, ExpeditionActionKind.SELECT_EXPEDITION, 1)).result.accepted)
    }
    private fun balanced(device: ExpeditionDevice, seconds: Long, allocated: Long, reserve: Long) {
        val snapshot = device.durableState().snapshot
        val ledger = snapshot.v5!!
        V5FocusAccounting.validate(snapshot)
        assertEquals(seconds, ledger.study.totalEffectiveSeconds)
        assertEquals(allocated * 2, ledger.energy.netSpentUnits)
        assertEquals(reserve * 2, ledger.energy.balanceUnits)
        assertEquals(seconds, ledger.study.watermarks.values.sumOf { it.effectiveSeconds })
    }
    private fun rejects(block: () -> Unit): Exception {
        try { block() } catch (error: Exception) { return error }
        throw AssertionError("Expected operation to be rejected")
    }

    @Test fun F01_twentyFiveRealMinutesBankAllTimeWithoutUnlockingDuringFocus() {
        val (clock, _, device) = rig().let { Triple(it.clock, it.store, it.device) }
        selectFirst(device)
        device.start(25 * 60)
        clock.advance(20 * 60_000); device.poll()
        assertNull(device.state.snapshot.active)
        assertEquals(DeviceSessionPhase.FOCUSING, device.state.phase)
        assertEquals("FOCUS_BLOCKED", device.applyHardwareAction(action(device, ExpeditionActionKind.ENTER_MAP)).result.code)
        clock.advance(5 * 60_000); device.poll()
        balanced(device, 1500, 0, 1500)
        assertEquals(DeviceSessionPhase.RESULT, device.state.phase)
        val session = device.state.sessions.single()
        assertEquals(1500L, session.effectiveSeconds)
        assertEquals(session.effectiveSeconds, session.committedEffectiveSeconds)
        assertEquals(1500L, session.segments.sumOf { it.effectiveSeconds })
        assertEquals(SessionEndReason.TARGET_REACHED, session.endReason)
        assertEquals(0L, session.baseStardust + session.lockBonusStardust)
        val durable = device.durableState()
        repeat(3) { clock.advance(60_000); device.poll() }
        assertEquals(durable, device.durableState())
    }

    @Test fun F02_fiveSevenEightMinutesBankThreeFrozenSourcesBeforeAnyPurchase() {
        val rig = rig(); selectFirst(rig.device)
        listOf(5L, 7L, 8L).forEachIndexed { index, minutes ->
            val task = ExpeditionTask("occ-$index", "task-$index", "第${index + 1}项", listOf("数学", "练习"), "学习", index.toLong())
            rig.device.setQueue(listOf(task), index + 1L)
            rig.device.start(minutes * 60, taskId = task.occurrenceId)
            rig.clock.advance(minutes * 60_000); rig.device.poll()
            assertEquals(task.title, rig.device.state.sessions.last().taskTitle)
            assertEquals(task.path, rig.device.state.sessions.last().taskPath)
            rig.device.idle()
        }
        balanced(rig.device, 1200, 0, 1200)
        assertNull(rig.device.state.snapshot.active)
        assertEquals(3, rig.device.state.snapshot.v5!!.study.sources.size)
        assertEquals(listOf(300L, 420L, 480L), rig.device.state.sessions.map { it.effectiveSeconds })
        assertEquals(setOf("task-0", "task-1", "task-2"), rig.device.state.snapshot.v5!!.energy.lots.map { it.source.taskId }.toSet())
    }

    @Test fun F06_pauseRestAndCalendarJumpsNeverCreateEffectiveTime() {
        val rig = rig(); rig.device.start(600)
        rig.clock.advance(61_500); rig.device.poll(); rig.device.pause()
        rig.clock.utc += 7 * 86_400_000L; rig.device.poll()
        rig.clock.advance(120_000); rig.device.poll()
        assertEquals(61L, rig.device.state.session!!.effectiveSeconds)
        rig.device.resume()
        rig.clock.advance(38_500); rig.device.poll(); rig.device.end()
        balanced(rig.device, 100, 0, 100)
        rig.device.rest(); rig.clock.advance(300_000); rig.device.poll()
        assertEquals(DeviceSessionPhase.IDLE, rig.device.state.phase)
        rig.clock.utc -= 30 * 86_400_000L; rig.device.poll()
        balanced(rig.device, 100, 0, 100)
    }

    @Test fun F06_drawerWaitAndPauseLimitDoNotBecomeFocus() {
        val rig = rig(); rig.device.start(600, LockMode.LOCKBOX)
        rig.clock.advance(600_000); rig.device.poll()
        balanced(rig.device, 0, 0, 0)
        assertEquals(LockFlowStage.UNSUPPORTED, rig.device.state.lockFlow.stage)
        rig.device.switchToOrdinary(); rig.clock.advance(60_000); rig.device.poll(); rig.device.pause()
        rig.clock.advance(300_000); rig.device.poll()
        balanced(rig.device, 60, 0, 60)
        assertEquals(SessionEndReason.PAUSE_LIMIT, rig.device.state.sessions.single().endReason)
        assertFalse(rig.device.state.sessions.single().lockFlowEligible)
    }

    @Test fun F09_twoHourSessionKeepsEverySecondAndClampsLatePollToTarget() {
        val rig = rig(); selectFirst(rig.device); rig.device.start(7200)
        rig.clock.advance(3600_000); rig.device.poll()
        balanced(rig.device, 3600, 0, 3600)
        rig.clock.advance(10 * 3600_000L); rig.device.poll()
        balanced(rig.device, 7200, 0, 7200)
        assertEquals(7200L, rig.device.state.sessions.single().segments.sumOf { it.effectiveSeconds })
    }

    @Test fun midnightPollSplitsDatesAndLateArrivalEndsAtTheEffectiveTarget() {
        val rig = rig()
        val start = Instant.parse("2026-09-12T15:59:30Z").toEpochMilli()
        rig.clock.utc = start; rig.device.start(60)
        rig.clock.advance(90_000); rig.device.poll()
        val segments = rig.device.state.sessions.single().segments
        assertEquals(listOf("2026-09-12", "2026-09-13"), segments.map { it.localDate })
        assertEquals(listOf(30L, 30L), segments.map { it.effectiveSeconds })
        assertEquals(start, segments.first().startedAtUtc)
        assertEquals(start + 30_000, segments.first().endedAtUtc)
        assertEquals(segments.first().endedAtUtc, segments.last().startedAtUtc)
        assertEquals(start + 60_000, segments.last().endedAtUtc)
        assertEquals(listOf(0L, 30_000L), segments.map { it.monotonicStartMillis })
        balanced(rig.device, 60, 0, 60)
    }

    @Test fun latePollIncludesPreviousFractionButNeverArchivesTimeAfterPlannedEnd() {
        val rig = rig(); val start = rig.clock.utc
        rig.device.start(60)
        rig.clock.advance(750); rig.device.poll()
        assertTrue(rig.device.state.session!!.segments.isEmpty())
        rig.clock.advance(120_250); rig.device.poll()
        val segment = rig.device.state.sessions.single().segments.single()
        assertEquals(start, segment.startedAtUtc)
        assertEquals(start + 60_000, segment.endedAtUtc)
        assertEquals(0L, segment.monotonicStartMillis)
        assertEquals(60L, segment.effectiveSeconds)
    }

    @Test fun pauseAcrossMidnightCreatesSeparateEffectiveIntervalsWithoutThePauseGap() {
        val rig = rig(); val start = Instant.parse("2026-09-12T15:59:40Z").toEpochMilli()
        rig.clock.utc = start; rig.device.start(600)
        rig.clock.advance(10_000); rig.device.poll(); rig.device.pause()
        rig.clock.advance(120_000); rig.device.poll(); rig.device.resume()
        rig.clock.advance(10_000); rig.device.poll(); rig.device.end()
        val segments = rig.device.state.sessions.single().segments
        assertEquals(listOf(10L, 10L), segments.map { it.effectiveSeconds })
        assertEquals(listOf("2026-09-12", "2026-09-13"), segments.map { it.localDate })
        assertEquals(120_000L, segments.last().startedAtUtc!! - segments.first().endedAtUtc!!)
        assertEquals(20_000L, segments.sumOf { it.endedAtUtc!! - it.startedAtUtc!! })
        balanced(rig.device, 20, 0, 20)
    }

    @Test fun fractionalMidnightKeepsExactUtcBoundariesAndConservesWholeSeconds() {
        val rig = rig(); val start = Instant.parse("2026-09-12T15:59:59.500Z").toEpochMilli()
        rig.clock.utc = start; rig.device.start(60)
        rig.clock.advance(60_000); rig.device.poll()
        val segments = rig.device.state.sessions.single().segments
        assertEquals(2, segments.size)
        assertEquals(start + 500, segments.first().endedAtUtc)
        assertEquals(segments.first().endedAtUtc, segments.last().startedAtUtc)
        assertEquals(start + 60_000, segments.last().endedAtUtc)
        assertEquals(60L, segments.sumOf { it.effectiveSeconds })
        assertEquals(2, segments.map { it.segmentId }.distinct().size)
    }

    @Test fun repeatedDemoAdvancesUseAContinuousIsolatedTimeline() {
        val rig = rig("expedition-demo"); val start = rig.clock.utc
        rig.device.start(180)
        repeat(3) { rig.device.advanceDemo(60) }
        val segment = rig.device.state.sessions.single().segments.single()
        assertEquals(start, segment.startedAtUtc)
        assertEquals(start + 180_000, segment.endedAtUtc)
        assertEquals(180L, segment.effectiveSeconds)
        assertEquals(0L, rig.clock.monotonicMillis())
        balanced(rig.device, 180, 0, 180)
    }

    @Test fun D04_failedCheckpointRollsBackAndStopsUntilExplicitRecovery() {
        val rig = rig(); rig.device.start(600)
        rig.clock.advance(60_000); rig.device.poll()
        val committed = rig.device.durableState()
        rig.store.failNextWrite = true
        rig.clock.advance(60_000); rejects { rig.device.poll() }
        assertEquals(committed, rig.device.state)
        assertEquals(committed, rig.store.read())
        assertNotNull(rig.device.storageFailure)
        rig.clock.advance(3600_000); rig.device.poll()
        assertEquals(committed, rig.device.state)
        rejects { rig.device.resume() }
        rig.device.reboot()
        assertEquals(DeviceSessionPhase.RECOVERY, rig.device.state.phase)
        rig.device.settleRecovery()
        balanced(rig.device, 60, 0, 60)
        assertEquals(SessionEndReason.POWER_LOSS, rig.device.state.sessions.single().endReason)
    }

    @Test fun D01_failedCollectionKeepsLocationCargoAndClaimTogetherAndRetryIsIdempotent() {
        val rig = rig(); selectFirst(rig.device); rig.device.start(1200)
        rig.clock.advance(1200_000); rig.device.poll(); rig.device.idle()
        assertTrue(rig.device.applyHardwareAction(action(rig.device, ExpeditionActionKind.ENTER_MAP)).result.accepted)
        val map = rig.device.reducer.currentMap(rig.device.state.snapshot)!!
        // Place a legal persisted fixture at A; the transaction under test is the real collection action.
        val original = rig.device.durableState()
        rig.store.value = original.copy(snapshot = original.snapshot.copy(scene = ExpeditionScene.INSPECT,
            inspectionSite = "A", active = original.snapshot.active!!.copy(position = map.find('A'))))
        val device = legacyExpeditionDevice(content, rig.store, rig.clock, "expedition-simulator", "controller")
        val before = device.durableState(); val collect = action(device, ExpeditionActionKind.COLLECT)
        rig.store.failNextWrite = true; rejects { device.applyHardwareAction(collect) }
        assertEquals(before, device.state); assertEquals(before, rig.store.read())
        device.reboot()
        val success = device.applyHardwareAction(collect)
        assertTrue(success.result.accepted)
        val after = device.durableState()
        assertEquals(before.snapshot.active!!.collectionsRemaining, after.snapshot.active!!.collectionsRemaining)
        assertEquals(setOf("A"), after.snapshot.active!!.claimedSites)
        assertEquals(map.loot.getValue("A").materials, after.snapshot.active!!.cargo)
        assertEquals(success.result, device.applyHardwareAction(collect).result)
        assertEquals(after, device.durableState())
    }

    @Test fun rebootCreditsOnlyLastDurableWatermarkAndNeverOfflineOrUnsavedTail() {
        val rig = rig(); rig.device.start(600)
        rig.clock.advance(90_750); rig.device.poll()
        assertEquals(90L, rig.device.durableState().session!!.committedEffectiveSeconds)
        rig.clock.advance(29_000); rig.device.poll()
        assertEquals(119L, rig.device.state.session!!.effectiveSeconds)
        assertEquals(90L, rig.device.durableState().session!!.effectiveSeconds)
        rig.clock.advance(86_400_000); rig.device.reboot()
        assertEquals(DeviceSessionPhase.RECOVERY, rig.device.state.phase)
        assertEquals(90L, rig.device.state.session!!.effectiveSeconds)
        rig.clock.advance(60_000); rig.device.poll(); rig.device.settleRecovery()
        balanced(rig.device, 90, 0, 90)
        assertEquals(SessionEndReason.POWER_LOSS, rig.device.state.sessions.single().endReason)
        val settled = rig.device.durableState(); rig.device.reboot()
        assertEquals(settled, rig.device.durableState())
    }

    @Test fun D09_onlyDemoAcceptsAccelerationAndItStillUsesOneCumulativeWatermark() {
        val real = rig(); real.device.start(600)
        rejects { real.device.advanceDemo(60) }; balanced(real.device, 0, 0, 0)
        val demo = rig("expedition-demo"); demo.device.start(90)
        demo.device.advanceDemo(7200)
        balanced(demo.device, 90, 0, 90)
        assertEquals(0L, demo.clock.monotonicMillis())
        assertEquals(DeviceSessionPhase.RESULT, demo.device.state.phase)
        rejects { demo.device.advanceDemo(60) }
        assertNotEquals(real.device.state.snapshot.worldId, demo.device.state.snapshot.worldId)
        assertEquals("expedition-demo", demo.device.state.snapshot.profile)
    }

    @Test fun mtu23UnicodeQueueAndFrozenSnapshotRoundTripWithoutChangingAuthority() {
        val rig = rig(); val link = ExpeditionLink(rig.device, 23)
        val title = "中文🌱路径".repeat(70)
        val queue = (0..2).map { ExpeditionTask("occ-$it", "task-$it", title, listOf("清单", "父任务"), "学习", 7) }
        link.sendQueue(queue, 7)
        assertEquals(queue, rig.device.state.taskQueue)
        val hello = link.hello()
        assertEquals(1, hello.protocolMinor); assertEquals(5, hello.rulesVersion)
        assertTrue(hello.capabilities.expedition)
        assertFalse(hello.capabilities.sound)
        val raw = rig.device.exportBackup()
        assertTrue(raw.toByteArray(Charsets.UTF_8).size > 2048)
        repeat(2) { assertEquals(raw, link.fetchRaw()) }
        assertEquals(raw, rig.device.exportBackup())
        assertEquals(0L, rig.device.durableState().acknowledgedRevision)
    }

    @Test fun D05_disconnectAndLostResponseLeaveDeviceDurableAndRetryConverges() {
        val rig = rig(); val link = ExpeditionLink(rig.device)
        rig.device.start(60); link.disconnect()
        rejects { link.fetchRaw() }
        rig.clock.advance(60_000); rig.device.poll()
        val raw = rig.device.exportBackup()
        rejects { link.sendQueue(listOf(ExpeditionTask("occ", "task", "作业")), 1) }
        assertEquals(raw, rig.device.exportBackup())
        link.connect(); link.dropNextResponse = true
        rejects { link.fetchRaw() }
        assertEquals(0L, rig.device.durableState().acknowledgedRevision)
        assertEquals(raw, link.fetchRaw())
        link.acknowledge(rig.device.durableState().snapshot.revision)
        val acknowledged = rig.device.durableState()
        link.acknowledge(acknowledged.snapshot.revision)
        assertEquals(acknowledged, rig.device.durableState())
        balanced(rig.device, 60, 0, 60)
    }

    @Test fun queueRejectsStaleConflictingOversizedOrDuplicateItems() {
        val rig = rig(); val queue = listOf(ExpeditionTask("occ", "task", "原任务"))
        rig.device.setQueue(queue, 2); val original = rig.device.durableState()
        rejects { rig.device.setQueue(queue, 1) }
        rejects { rig.device.setQueue(queue.map { it.copy(title = "改变") }, 2) }
        rejects { rig.device.setQueue(queue + queue, 3) }
        rejects { rig.device.setQueue((0..50).map { ExpeditionTask("occ-$it", "task-$it", "任务") }, 3) }
        rejects { rig.device.acknowledge(original.snapshot.revision + 1) }
        assertEquals(original, rig.device.durableState())
    }

    @Test fun atomicStoreNeverSilentlyRollsBackAnAcknowledgedDebitWhenNewestSlotIsDamaged() {
        val directory = temporary.newFolder("generations")
        val store = AtomicExpeditionStore(directory)
        assertNull(store.read())
        val clock = ManualExpeditionClock()
        val device = legacyExpeditionDevice(content, store, clock, "expedition-simulator", "controller")
        selectFirst(device); device.start(1261); clock.advance(1_261_000); device.poll(); device.idle()
        val beforeDebit = device.durableState()
        assertTrue(device.applyHardwareAction(action(device, ExpeditionActionKind.OPEN_REGION, 1)).result.accepted)
        val afterDebit = device.durableState()
        assertEquals(2522L, beforeDebit.snapshot.v5!!.energy.balanceUnits)
        assertEquals(122L, afterDebit.snapshot.v5!!.energy.balanceUnits)
        assertEquals(afterDebit, AtomicExpeditionStore(directory).read())
        val slots = (0..1).map { File(directory, "expedition.slot$it.json") }
        val newest = slots.maxBy { expeditionJson.parseToJsonElement(it.readText()).jsonObject.getValue("generation").jsonPrimitive.long }
        val previous = slots.single { it != newest }
        newest.writeText("truncated already-committed economic generation")
        val originals = listOf(newest.readBytes(), previous.readBytes())
        assertEquals(beforeDebit, AtomicExpeditionStore(directory).survivingStatesForRecovery().single())
        rejects { AtomicExpeditionStore(directory).read() }
        rejects { AtomicExpeditionStore(directory).write(beforeDebit) }
        rejects { legacyExpeditionDevice(content, AtomicExpeditionStore(directory), ManualExpeditionClock(), "expedition-simulator", "controller") }
        assertArrayEquals(originals[0], newest.readBytes()); assertArrayEquals(originals[1], previous.readBytes())
        previous.writeText("also damaged older generation")
        rejects { AtomicExpeditionStore(directory).read() }
        assertArrayEquals(originals[0], newest.readBytes())
    }

    @Test fun validFutureVersionWithUnknownEnumIsNotMisclassifiedAsRecoverableDamage() {
        val directory = temporary.newFolder("future-enum")
        val original = expeditionJson.parseToJsonElement(rig().device.exportBackup()).jsonObject
        val future = JsonObject(original + ("snapshot" to JsonObject(original.getValue("snapshot").jsonObject + mapOf(
            "rulesVersion" to JsonPrimitive(99), "scene" to JsonPrimitive("FUTURE_SCENE")))))
        val payload = future.toString()
        val raw = buildJsonObject { put("generation", 4); put("sha256", expeditionSha(payload.toByteArray())); put("payload", payload) }.toString()
        val slot = File(directory, "expedition.slot0.json").apply { writeText(raw) }
        assertTrue(rejects { AtomicExpeditionStore(directory).read() } is UnsupportedExpeditionStoreVersion)
        assertTrue(rejects { AtomicExpeditionStore(directory).survivingStatesForRecovery() } is UnsupportedExpeditionStoreVersion)
        assertEquals(raw, slot.readText())
    }

    @Test fun atomicStoreIgnoresUncommittedPendingFile() {
        val directory = temporary.newFolder("pending")
        val store = AtomicExpeditionStore(directory)
        val device = legacyExpeditionDevice(content, store, ManualExpeditionClock(), "expedition-simulator", "controller")
        File(directory, "expedition.pending").writeText("partial write")
        assertEquals(device.durableState(), AtomicExpeditionStore(directory).read())
    }

    @Test fun D06_unsupportedVersionsLeaveOriginalGenerationUntouched() {
        val source = rig().device.durableState()
        val versions = listOf(source.snapshot.copy(gameMode = "FUTURE"), source.snapshot.copy(rulesVersion = 99),
            source.snapshot.copy(contentVersion = 99), source.snapshot.copy(snapshotSchemaVersion = 99),
            source.snapshot.copy(assetVersion = 99), source.snapshot.copy(protocolVersion = "9.9"))
        versions.forEachIndexed { index, snapshot ->
            val directory = temporary.newFolder("version-$index")
            AtomicExpeditionStore(directory).write(source.copy(snapshot = snapshot))
            val slot = File(directory, "expedition.slot1.json"); val raw = slot.readBytes()
            rejects { legacyExpeditionDevice(content, AtomicExpeditionStore(directory), ManualExpeditionClock(), "expedition-simulator", "controller") }
            assertArrayEquals(raw, slot.readBytes())
            assertFalse(File(directory, "expedition.slot0.json").exists())
        }
    }

    @Test fun D08_oldWrongIdentityCrossProfileAndChecksumBackupsCannotOverwriteWorld() {
        val rig = rig(); val old = rig.device.exportBackup()
        rig.device.start(60); rig.clock.advance(60_000); rig.device.poll()
        val current = rig.device.durableState()
        rejects { rig.device.restoreBackup(old, expeditionSha(old.toByteArray(Charsets.UTF_8))) }
        val alternatives = listOf(current.copy(snapshot = current.snapshot.copy(worldId = "other-world")),
            current.copy(snapshot = current.snapshot.copy(worldEpoch = current.snapshot.worldEpoch + 1)),
            current.copy(snapshot = current.snapshot.copy(controllerId = "other-controller")),
            current.copy(snapshot = current.snapshot.copy(profile = "expedition-demo")))
        alternatives.forEach { state ->
            val raw = expeditionJson.encodeToString(state)
            rejects { rig.device.restoreBackup(raw, expeditionSha(raw.toByteArray(Charsets.UTF_8))) }
        }
        rejects { rig.device.restoreBackup(rig.device.exportBackup(), "incorrect-checksum") }
        assertEquals(current, rig.device.durableState())
        val same = rig.device.exportBackup()
        rig.device.restoreBackup(same, expeditionSha(same.toByteArray(Charsets.UTF_8)))
        assertEquals(current, rig.device.durableState())
    }
}
