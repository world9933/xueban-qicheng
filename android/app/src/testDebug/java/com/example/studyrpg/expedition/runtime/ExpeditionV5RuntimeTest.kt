package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.model.*
import com.example.studyrpg.expedition.core.*
import org.junit.Assert.*
import org.junit.Test

class ExpeditionV5RuntimeTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private data class Rig(val clock: ManualExpeditionClock, val store: MemoryExpeditionStore, val device: ExpeditionDevice)
    private fun rig(demo: Boolean = true): Rig {
        val clock = ManualExpeditionClock(); val store = MemoryExpeditionStore()
        return Rig(clock, store, legacyExpeditionDevice(content, store, clock, if (demo) "expedition-demo" else "expedition-simulator", "controller"))
    }
    private fun rejects(block: () -> Unit) { assertTrue(runCatching(block).isFailure) }
    private fun startLocked(r: Rig, seconds: Long = 1500) {
        r.device.simulateSensors(SlotOccupancy.OCCUPIED, DrawerPosition.CLOSED, BoltPosition.UNLOCKED)
        r.device.start(seconds, LockMode.LOCKBOX)
        assertEquals(LockFlowStage.LOCKING, r.device.state.lockFlow.stage)
        assertEquals(0L, r.device.state.session!!.effectiveSeconds)
        r.device.simulateSensors(bolt = BoltPosition.LOCKED)
        assertEquals(DeviceSessionPhase.FOCUSING, r.device.state.phase)
        assertEquals(LockFlowStage.VERIFIED, r.device.state.lockFlow.stage)
    }
    private fun tick(r: Rig, seconds: Long) { r.clock.advance(seconds * 1000); r.device.poll() }
    /** Unit-test adapter fixture only, not evidence that any physical sensor was connected. */
    private fun hardwareRig(): Rig {
        val clock = ManualExpeditionClock(); val store = MemoryExpeditionStore()
        val d = legacyExpeditionDevice(content, store, clock, "expedition-simulator", "controller",
            lockCapabilities = LockSensorCapabilities(occupancy = true, drawer = true, boltFeedback = true, actuator = true))
        return Rig(clock, store, d)
    }
    private fun hardwareSample(r: Rig, at: Long = r.clock.elapsed, occupancy: SlotOccupancy = SlotOccupancy.OCCUPIED,
        drawer: DrawerPosition = DrawerPosition.CLOSED, bolt: BoltPosition = BoltPosition.LOCKED): LockSensorSample =
        LockSensorSample(r.device.state.sensors.sequence + 1, r.clock.utc - (r.clock.elapsed - at), at,
            r.clock.bootId(), SensorSource.HARDWARE, occupancy, drawer, bolt, r.device.state.lockFlow.commandId)
    private fun startHardwareFixture(r: Rig) {
        r.device.acceptSensorSample(hardwareSample(r, bolt = BoltPosition.UNLOCKED))
        r.device.start(1500, LockMode.LOCKBOX)
        r.device.acceptSensorSample(hardwareSample(r))
        assertEquals(DeviceSessionPhase.FOCUSING, r.device.state.phase)
    }
    private fun ownedYayaFixture(r: Rig) {
        val s = r.device.state.snapshot
        // Previously earned ownership fixture; this helper grants no study or collaboration seconds.
        r.store.value = r.device.state.copy(snapshot = s.copy(base = s.base.copy(companions = setOf("yaya")),
            v5 = s.v5!!.copy(companions = mapOf("yaya" to CompanionProgress("yaya")), selectedCompanionId = "yaya")))
        r.device.reboot()
    }

    @Test fun ordinaryAndVerifiedTwentyFiveMinutesHaveSameChartButDifferentExactResources() {
        val ordinary = rig(false); ordinary.device.start(1500, LockMode.UNLOCKED); tick(ordinary, 1500)
        val locked = rig(); startLocked(locked); tick(locked, 1500)
        val a = ordinary.device.state.snapshot.v5!!; val b = locked.device.state.snapshot.v5!!
        assertEquals(1500L, a.study.totalEffectiveSeconds); assertEquals(a.chart.totalSurveySeconds, b.chart.totalSurveySeconds)
        assertEquals(1L, a.chart.completedCells); assertEquals(1L, b.chart.completedCells)
        assertEquals(3000L, a.energy.balanceUnits); assertEquals(4500L, b.energy.balanceUnits)
        assertEquals(0L, a.lockResources.balance); assertEquals(1L, b.lockResources.balance)
        assertEquals(1500L, locked.device.state.session!!.segments.sumOf { it.verifiedLockSeconds })
        assertEquals("SIMULATED", locked.device.state.session!!.verificationSource)
        assertEquals(LockFlowStage.UNLOCKING, locked.device.state.lockFlow.stage)
    }
    @Test fun emptyDrawerOpenAndUnknownNeverStartAndTransitionInOrder() {
        val r = rig(); r.device.start(1500, LockMode.LOCKBOX)
        assertEquals(LockFlowStage.UNKNOWN, r.device.state.lockFlow.stage)
        r.device.simulateSensors(SlotOccupancy.EMPTY, DrawerPosition.OPEN, BoltPosition.UNLOCKED)
        assertEquals(LockFlowStage.WAITING_SLOT, r.device.state.lockFlow.stage); tick(r, 30)
        r.device.simulateSensors(occupancy = SlotOccupancy.OCCUPIED)
        assertEquals(LockFlowStage.WAITING_DRAWER, r.device.state.lockFlow.stage); tick(r, 30)
        r.device.simulateSensors(drawer = DrawerPosition.CLOSED)
        assertEquals(LockFlowStage.LOCKING, r.device.state.lockFlow.stage)
        assertEquals(0L, r.device.state.session!!.effectiveSeconds)
        r.device.simulateSensors(bolt = BoltPosition.LOCKED); tick(r, 60)
        assertEquals(60L, r.device.state.snapshot.v5!!.study.totalVerifiedLockSeconds)
    }
    @Test fun normalProfileLacksEvidenceAndCannotUseSimulatorInputsOrBonus() {
        val r = rig(false); r.device.start(60, LockMode.LOCKBOX)
        assertEquals(LockFlowStage.UNSUPPORTED, r.device.state.lockFlow.stage)
        rejects { r.device.simulateSensors(SlotOccupancy.OCCUPIED, DrawerPosition.CLOSED, BoltPosition.LOCKED) }
        tick(r, 90); assertEquals(0L, r.device.state.session!!.effectiveSeconds)
        r.device.switchToOrdinary(); tick(r, 60)
        assertEquals(120L, r.device.state.snapshot.v5!!.energy.balanceUnits)
        assertEquals(0L, r.device.state.snapshot.v5!!.lockResources.totalVerifiedSeconds)
        assertTrue(r.device.state.session!!.lockRequested)
        assertEquals(LockMode.LOCKBOX, r.device.state.selectedLockMode)
    }
    @Test fun mixedSessionPreservesProofAndNeverBackfillsUnverifiedTime() {
        val r = rig(); startLocked(r, 1800); tick(r, 600)
        r.device.simulateSensors(occupancy = SlotOccupancy.EMPTY)
        assertEquals(DeviceSessionPhase.PAUSED, r.device.state.phase); tick(r, 120)
        r.device.switchToOrdinary(); assertEquals(LockFlowStage.UNLOCKING, r.device.state.lockFlow.stage)
        r.device.simulateSensors(bolt = BoltPosition.UNLOCKED); tick(r, 1200)
        val session = r.device.state.session!!; val v = r.device.state.snapshot.v5!!
        assertEquals(1800L, session.effectiveSeconds); assertEquals(600L, session.verifiedLockSeconds)
        assertEquals(4200L, v.energy.balanceUnits); assertEquals(600L, v.lockResources.remainderSeconds)
        assertEquals(setOf(true, false), session.segments.map { it.lockVerified }.toSet())
        val before = r.device.durableState(); r.device.checkpoint(); assertEquals(before, r.device.durableState())
    }
    @Test fun crystalRemainderCarriesAcrossSessionsAndTaskCheckCannotMint() {
        val r = rig(); val task = ExpeditionTask("occ", "task", "复习", lockRequired = true)
        r.device.setQueue(listOf(task), 1)
        repeat(2) {
            r.device.simulateSensors(SlotOccupancy.OCCUPIED, DrawerPosition.CLOSED, BoltPosition.UNLOCKED)
            r.device.start(750, LockMode.LOCKBOX, task.occurrenceId)
            r.device.simulateSensors(bolt = BoltPosition.LOCKED); tick(r, 750)
            val before = r.device.state.snapshot.v5!!; r.device.confirmTaskCompleted(); r.device.confirmTaskCompleted()
            assertEquals(before, r.device.state.snapshot.v5)
            r.device.simulateSensors(bolt = BoltPosition.UNLOCKED); r.device.idle()
        }
        assertEquals(1L, r.device.state.snapshot.v5!!.lockResources.balance)
        assertEquals(0L, r.device.state.snapshot.v5!!.lockResources.remainderSeconds)
    }
    @Test fun lockTimeoutAndFaultOfferOrdinaryWithoutEarning() {
        val r = rig(); r.device.simulateSensors(SlotOccupancy.OCCUPIED, DrawerPosition.CLOSED, BoltPosition.UNLOCKED)
        r.device.start(60, LockMode.LOCKBOX); r.device.simulateSensors(timeout = true); tick(r, 5)
        assertEquals(LockFlowStage.LOCK_TIMEOUT, r.device.state.lockFlow.stage)
        assertEquals(0L, r.device.state.session!!.effectiveSeconds)
        r.device.simulateSensors(fault = true); r.device.retryLockDetection()
        assertEquals(LockFlowStage.FAULT, r.device.state.lockFlow.stage)
        r.device.end(); assertEquals(DeviceSessionPhase.RESULT, r.device.state.phase)
        assertEquals(0L, r.device.state.snapshot.v5!!.energy.balanceUnits)
    }
    @Test fun oldLockedFlagNeverBecomesProofAndSourceIsNotRewritten() {
        val clock = ManualExpeditionClock(); val store = MemoryExpeditionStore()
        val old = ExpeditionReducer(content).newWorld("world", "device", "controller", "expedition-simulator")
        val session = FocusSession("old", "device", "world", plannedSeconds = 1500, effectiveSeconds = 60,
            committedEffectiveSeconds = 60, lockMode = LockMode.LOCKBOX, lockFlowEligible = true, rulesVersion = 4)
        store.value = ExpeditionDeviceState(old.copy(focus = FocusAccounting.credit(old.focus, FocusCheckpoint("old", 60))),
            phase = DeviceSessionPhase.FOCUSING, session = session)
        val d = legacyExpeditionDevice(content, store, clock, "expedition-simulator", "controller")
        assertEquals(5, d.state.snapshot.rulesVersion); assertEquals(4, d.state.session!!.rulesVersion)
        assertEquals(DeviceSessionPhase.RECOVERY, d.state.phase)
        clock.advance(3600_000); d.poll(); d.settleRecovery()
        assertEquals(60L, d.state.snapshot.v5!!.study.totalEffectiveSeconds)
        assertEquals(0L, d.state.snapshot.v5!!.study.totalVerifiedLockSeconds)
        assertEquals(120L, d.state.snapshot.v5!!.energy.balanceUnits)
        assertNull(d.state.snapshot.v5!!.study.sources.getValue("old").projectId)
    }
    @Test fun frozenTaskPreferenceProjectAndCompanionSurviveQueueReplacement() {
        val r = rig(false); val task = ExpeditionTask("occ", "task", "高数", lockRequired = true, projectId = "gateway", companionId = "yaya")
        ownedYayaFixture(r)
        r.device.setQueue(listOf(task), 1); assertEquals(DevicePage.STUDY, r.device.state.page)
        assertEquals(task.occurrenceId, r.device.state.selectedOccurrenceId)
        r.device.startSelected(); r.device.switchToOrdinary()
        r.device.setQueue(listOf(task.copy(lockRequired = false, projectId = "greenhouse", companionId = "other")), 2)
        tick(r, 60); r.device.end()
        val session = r.device.state.session!!; val source = r.device.state.snapshot.v5!!.study.sources.getValue(session.sessionId)
        assertTrue(session.lockRequested); assertEquals("gateway", source.projectId); assertEquals("yaya", source.companionId)
        assertEquals(task, r.device.state.sessionTask)
    }
    @Test fun preflightPauseAndPowerLossNeverCreditOfflineInterval() {
        val r = rig(); startLocked(r); tick(r, 65); r.device.pause(); val saved = r.device.durableState()
        r.clock.advance(3600_000); r.device.reboot()
        assertEquals(DeviceSessionPhase.RECOVERY, r.device.state.phase)
        assertEquals(saved.snapshot.v5!!.study, r.device.state.snapshot.v5!!.study)
        assertEquals(SensorSource.UNKNOWN, r.device.state.sensors.source)
        r.device.settleRecovery(); assertEquals(65L, r.device.state.session!!.verifiedLockSeconds)
    }
    @Test fun emergencyRequestBypassesFailedRewardWriteWithoutClaimingUnlocked() {
        val r = rig(); startLocked(r); tick(r, 20)
        val durable = r.device.durableState(); r.store.failNextWrite = true
        r.device.emergencyUnlock()
        assertNotNull(r.device.storageFailure)
        assertEquals(durable, r.device.durableState())
        assertEquals("UNLOCK", r.device.state.lockFlow.command); assertTrue(r.device.state.lockFlow.emergency)
        assertEquals(LockFlowStage.UNLOCKING, r.device.state.lockFlow.stage)
    }
    @Test fun partialQueueConflictsAndFailedCommitRetainExactOldQueue() {
        val r = rig(false); val old = ExpeditionTask("old", "old", "旧任务"); r.device.setQueue(listOf(old), 1)
        val items = listOf(ExpeditionTask("a", "a", "任务甲", lockRequired = true), ExpeditionTask("b", "b", "任务乙"))
        val s = r.device.state.snapshot
        val m = QueueTransactionManifest("tx", s.deviceId, s.worldId, s.worldEpoch, 2, 12, "2026-09-13", 2, queueDigest(items))
        r.device.beginQueueTransaction(m); r.device.receiveQueueItem(QueueTransactionItem(m.id, 1, items[1]))
        rejects { r.device.commitQueueTransaction(m.id) }; assertEquals(listOf(old), r.device.durableState().taskQueue)
        rejects { r.device.receiveQueueItem(QueueTransactionItem(m.id, 1, items[0])) }
        r.device.receiveQueueItem(QueueTransactionItem(m.id, 0, items[0])); r.store.failNextWrite = true
        rejects { r.device.commitQueueTransaction(m.id) }; assertEquals(listOf(old), r.device.durableState().taskQueue)
        r.device.reboot(); rejects { r.device.commitQueueTransaction(m.id) }
        val link = ExpeditionLink(r.device); link.sendQueue(items, 2, 12, "2026-09-13")
        assertEquals(items, r.device.durableState().taskQueue)
    }
    @Test fun lostQueueCommitResponseCanReplayIdentityWithoutSecondMutation() {
        val r = rig(false); val link = ExpeditionLink(r.device); val items = listOf(ExpeditionTask("a", "a", "任务", lockRequired = true))
        link.dropNextQueueCommitResponse = true; rejects { link.sendQueue(items, 1, 4, "2026-09-13") }
        val committed = r.device.durableState(); assertEquals(items, committed.taskQueue)
        link.sendQueue(items, 1, 4, "2026-09-13")
        assertEquals(committed, r.device.durableState())
        assertTrue(link.hello().capabilities.transactionalTaskQueue); assertEquals("UNKNOWN", link.hello().capabilities.sensorSource)
    }
    @Test fun simulatorConstructionOffsetCannotGenerateLearningOrMoveToNormalProfile() {
        val r = rig(); val before = r.device.state.snapshot.v5!!
        r.device.advanceConstructionDemo(7200)
        assertEquals(before, r.device.state.snapshot.v5)
        r.device.start(60, LockMode.UNLOCKED); rejects { r.device.advanceConstructionDemo(300) }
        rejects { rig(false).device.advanceConstructionDemo(300) }
        assertEquals(0L, r.device.state.session!!.effectiveSeconds)
    }
    @Test fun staleSequenceAndBootEvidenceCannotResumeOrGenerateVerifiedTime() {
        val r = rig(); startLocked(r); tick(r, 60)
        val sample = r.device.state.sensors
        rejects { r.device.acceptSensorSample(sample.copy(occupancy = SlotOccupancy.EMPTY)) }
        rejects { r.device.acceptSensorSample(sample.copy(sequence = sample.sequence + 1, bootId = "other-boot")) }
        rejects { r.device.acceptSensorSample(sample.copy(sequence = sample.sequence + 1, sampledAtMonotonic = r.clock.elapsed + 1)) }
        r.device.simulateSensors(timeout = true); tick(r, 4)
        assertEquals(DeviceSessionPhase.PAUSED, r.device.state.phase)
        assertEquals(60L, r.device.state.snapshot.v5!!.study.totalVerifiedLockSeconds)
        assertEquals(180L, r.device.state.snapshot.v5!!.energy.balanceUnits)
    }
    @Test fun constructionCompletesOnRealClockAfterReopenWithoutLearningOrSecondPayment() {
        val r = rig(false); val snapshot = r.device.state.snapshot
        val job = BuildJob("build-workshop", "workshop", 1, 300_000, r.clock.utc, r.clock.utc + 300_000,
            r.clock.utc, r.clock.elapsed, r.clock.bootId())
        // The fixture represents an already-paid job; no fake study checkpoint supplies this time.
        r.store.value = r.device.state.copy(snapshot = snapshot.copy(scene = ExpeditionScene.BASE,
            v5 = snapshot.v5!!.copy(buildJobs = listOf(job))))
        r.clock.advance(300_000)
        val reopened = legacyExpeditionDevice(content, r.store, r.clock, "expedition-simulator", "controller")
        assertTrue(reopened.state.snapshot.v5!!.buildJobs.single().completed)
        assertEquals(1, reopened.state.snapshot.v5!!.buildings["workshop"])
        assertEquals(snapshot.inventory, reopened.state.snapshot.inventory)
        assertEquals(snapshot.v5!!.study, reopened.state.snapshot.v5!!.study)
        assertEquals(snapshot.v5!!.energy, reopened.state.snapshot.v5!!.energy)
        val completed = reopened.durableState(); reopened.reboot(); reopened.poll()
        assertEquals(completed, reopened.durableState())
    }
    @Test fun longConstructionDoesNotWriteAtEveryRenderPollAndTeachingStillReachesDeadline() {
        val r = rig(false); val snapshot = r.device.state.snapshot
        val job = BuildJob("build-long", "workshop", 1, 300_000, r.clock.utc, r.clock.utc + 300_000,
            r.clock.utc, r.clock.elapsed, r.clock.bootId())
        r.store.value = r.device.state.copy(snapshot = snapshot.copy(scene = ExpeditionScene.BASE, v5 = snapshot.v5!!.copy(buildJobs = listOf(job))))
        val d = legacyExpeditionDevice(content, r.store, r.clock, "expedition-simulator", "controller")
        val initial = d.durableState()
        repeat(116) { r.clock.advance(250); d.poll() }
        assertEquals(initial, d.durableState())
        r.clock.advance(1000); d.poll()
        assertEquals(30_000L, d.durableState().snapshot.v5!!.buildJobs.single().elapsedMillis)
        assertEquals(0L, d.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }
    @Test fun replayingTimedBuildKeepsOriginalAuthorityTimeAndCannotAlterTarget() {
        val r = rig(false); val s = r.device.state.snapshot
        r.store.value = r.device.state.copy(snapshot = s.copy(scene = ExpeditionScene.BASE))
        val d = legacyExpeditionDevice(content, r.store, r.clock, "expedition-simulator", "controller")
        val action = ExpeditionAction("build-light", d.state.snapshot.lastActionSeq + 1, s.worldId, s.worldEpoch,
            ExpeditionActionKind.BUILD, itemId = "base_lights", utcMillis = 1)
        assertTrue(d.applyHardwareAction(action).result.accepted)
        val original = d.durableState(); r.clock.advance(1_000)
        assertTrue(d.applyHardwareAction(action).result.accepted)
        assertEquals(original, d.durableState())
        rejects { d.applyHardwareAction(action.copy(itemId = "workshop")) }
        assertEquals(r.clock.utc - 1_000, original.snapshot.v5!!.buildJobs.single().startedAtUtcMillis)
    }
    @Test fun higherSequenceCannotReusePreCommandLockObservationOrReverseSampleTime() {
        val r = hardwareRig()
        r.device.acceptSensorSample(hardwareSample(r, bolt = BoltPosition.UNLOCKED))
        r.clock.advance(1_000); r.device.start(1500, LockMode.LOCKBOX)
        // A buggy adapter attaches the new command identity to a cached observation from before LOCK.
        r.device.acceptSensorSample(hardwareSample(r, at = 999))
        assertEquals(LockFlowStage.LOCKING, r.device.state.lockFlow.stage)
        assertEquals(0L, r.device.state.session!!.effectiveSeconds)
        rejects { r.device.acceptSensorSample(hardwareSample(r, at = 998)) }
        r.device.acceptSensorSample(hardwareSample(r, at = 1_000))
        assertEquals(LockFlowStage.VERIFIED, r.device.state.lockFlow.stage)
    }
    @Test fun delayedBadSampleNeverCreditsBeyondLastConfirmedPhysicalSample() {
        val r = hardwareRig(); startHardwareFixture(r)
        r.clock.advance(1_000); r.device.acceptSensorSample(hardwareSample(r))
        assertEquals(1L, r.device.state.session!!.verifiedLockSeconds)
        // Door opens at 1.2 s, message arrives at 2.5 s. No poll may count the delivery delay as proof.
        r.clock.advance(1_500); r.device.acceptSensorSample(hardwareSample(r, at = 1_200, drawer = DrawerPosition.OPEN))
        assertEquals(DeviceSessionPhase.PAUSED, r.device.state.phase)
        assertEquals(1L, r.device.state.session!!.effectiveSeconds)
        assertEquals(1L, r.device.state.session!!.verifiedLockSeconds)
        assertEquals(3L, r.device.state.snapshot.v5!!.energy.balanceUnits)
    }
    @Test fun physicalPollingWaitsForConfirmationAndDeliveryLatencyDoesNotBecomeCredit() {
        val r = hardwareRig(); startHardwareFixture(r)
        r.clock.advance(2_000); r.device.poll()
        assertEquals(0L, r.device.state.session!!.verifiedLockSeconds)
        r.device.acceptSensorSample(hardwareSample(r, at = 1_000))
        assertEquals(1L, r.device.state.session!!.verifiedLockSeconds)
        assertEquals(r.clock.utc - 1_000, r.device.state.session!!.segments.single().endedAtUtc)
        r.device.acceptSensorSample(r.device.state.sensors) // exact duplicate does not move the timestamp
        assertEquals(1L, r.device.state.session!!.verifiedLockSeconds)
        r.clock.advance(4_000); r.device.acceptSensorSample(hardwareSample(r))
        assertEquals(DeviceSessionPhase.PAUSED, r.device.state.phase)
        assertEquals(1L, r.device.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }
    @Test fun ordinaryResumeCannotBypassPendingOrTimedOutUnlockAndEmergencyRemainsAvailable() {
        val r = rig(); startLocked(r); tick(r, 60)
        r.device.switchToOrdinary()
        rejects { r.device.resume() }
        assertEquals(DeviceSessionPhase.PAUSED, r.device.state.phase)
        tick(r, 5); assertEquals(LockFlowStage.UNLOCK_TIMEOUT, r.device.state.lockFlow.stage)
        rejects { r.device.resume() }
        val oldCommand = r.device.state.lockFlow.commandId
        r.device.emergencyUnlock()
        assertEquals(LockFlowStage.UNLOCKING, r.device.state.lockFlow.stage)
        assertNotEquals(oldCommand, r.device.state.lockFlow.commandId)
        r.device.simulateSensors(bolt = BoltPosition.UNLOCKED)
        r.device.resume(); tick(r, 60)
        assertEquals(120L, r.device.state.session!!.effectiveSeconds)
        assertEquals(60L, r.device.state.session!!.verifiedLockSeconds)
    }
    @Test fun studyingBeforeRescueDoesNotClaimOrGrantTheDefaultOrTaskReferencedCompanion() {
        val r = rig(false)
        assertEquals("yaya", r.device.state.snapshot.v5!!.selectedCompanionId)
        assertTrue(r.device.state.snapshot.v5!!.companions.isEmpty())
        assertNull(resolveStudyCompanionId(r.device.state.snapshot, null))
        r.device.start(60, LockMode.UNLOCKED); tick(r, 60)
        val first = r.device.state.session!!
        assertNull(first.companionId)
        assertNull(r.device.state.snapshot.v5!!.study.sources.getValue(first.sessionId).companionId)
        r.device.idle()
        val future = ExpeditionTask("future", "future", "提前指定伙伴", companionId = "lanlan")
        r.device.setQueue(listOf(future), 1)
        assertNull(resolveStudyCompanionId(r.device.state.snapshot, future))
        r.device.start(60, LockMode.UNLOCKED, future.occurrenceId); tick(r, 60)
        assertNull(r.device.state.session!!.companionId)
        assertTrue(r.device.state.snapshot.v5!!.companions.isEmpty())
        assertEquals(120L, r.device.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }
    @Test fun obtainedSelectedCompanionGetsFrozenCollaborationButUnownedExplicitTaskDoesNotFallback() {
        val r = rig(false); ownedYayaFixture(r)
        assertEquals("yaya", resolveStudyCompanionId(r.device.state.snapshot, null))
        r.device.start(60, LockMode.UNLOCKED); tick(r, 60)
        val first = r.device.state.session!!
        assertEquals("yaya", first.companionId)
        assertEquals("yaya", r.device.state.snapshot.v5!!.study.sources.getValue(first.sessionId).companionId)
        assertEquals(60L, r.device.state.snapshot.v5!!.companions.getValue("yaya").collaborationSeconds)
        r.device.idle()
        val future = ExpeditionTask("future", "future", "尚未获得的同行者", companionId = "lanlan")
        r.device.setQueue(listOf(future), 1)
        r.device.start(60, LockMode.UNLOCKED, future.occurrenceId); tick(r, 60)
        assertNull(r.device.state.session!!.companionId)
        assertFalse("lanlan" in r.device.state.snapshot.v5!!.companions)
        assertEquals(60L, r.device.state.snapshot.v5!!.companions.getValue("yaya").collaborationSeconds)
        assertEquals("yaya", r.device.state.sessions.first().companionId)
    }
}
