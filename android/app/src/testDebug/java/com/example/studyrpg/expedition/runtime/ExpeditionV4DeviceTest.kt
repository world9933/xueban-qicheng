package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.model.*
import com.example.studyrpg.expedition.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExpeditionV4DeviceTest {
    @get:Rule val temporary = TemporaryFolder()
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private data class Rig(val clock: ManualExpeditionClock, val store: MemoryExpeditionStore, val device: ExpeditionDevice)
    private fun rig(): Rig {
        val clock = ManualExpeditionClock(); val store = MemoryExpeditionStore()
        return Rig(clock, store, legacyExpeditionDevice(content, store, clock, "expedition-simulator", "controller"))
    }
    private fun rejects(work: () -> Unit) { assertTrue(runCatching(work).isFailure) }
    private val task = ExpeditionTask("repeat:math:2026-09-13", "math", "数学错题", listOf("数学", "错题复习"), "备考", 12, 3, "2026-09-13")

    @Test fun screenSelectionDurationLockAndPageSurviveRebootBeforeStarting() {
        val r = rig()
        r.device.setQueue(listOf(task), 1)
        r.device.selectPage(DevicePage.STUDY); r.device.selectTask(task.occurrenceId)
        r.device.configureFocus(2700, LockMode.LOCKBOX); r.device.setLowMotion(true)
        r.device.reboot()
        assertEquals(DevicePage.STUDY, r.device.state.page)
        assertEquals(task.occurrenceId, r.device.state.selectedOccurrenceId)
        assertEquals(2700L, r.device.state.plannedSeconds)
        assertTrue(r.device.state.lowMotion)
        r.device.startSelected()
        assertEquals(LockFlowStage.UNSUPPORTED, r.device.state.lockFlow.stage)
        assertEquals(task, r.device.state.sessionTask)
        r.clock.advance(600_000); r.device.poll()
        assertEquals(0L, r.device.state.snapshot.v5!!.study.totalEffectiveSeconds)
        r.device.switchToOrdinary(); r.clock.advance(61_000); r.device.poll(); r.device.end()
        assertEquals(61L, r.device.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }

    @Test fun sessionSourceAndCompletionVersionsStayFrozenDuringQueueEditsAndDeletion() {
        val r = rig(); r.device.setQueue(listOf(task), 1)
        r.device.start(60, taskId = task.occurrenceId)
        r.device.setQueue(listOf(task.copy(title = "改名", revision = 13, completionVersion = 4)), 2)
        r.device.setQueue(emptyList(), 3)
        r.clock.advance(60_000); r.device.poll()
        val source = r.device.state.snapshot.v5!!.study.sources.values.single()
        assertEquals(task.occurrenceId, source.occurrenceId)
        assertEquals(task.title, source.taskTitle)
        val event = r.device.confirmTaskCompleted()
        assertEquals(task.revision, event.taskRevision); assertEquals(task.completionVersion, event.completionVersion)
        assertEquals(task.occurrenceId, event.occurrenceId)
        assertEquals(TaskCompletionStatus.PENDING, event.status)
        assertEquals(60L, r.device.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }

    @Test fun completionPersistsOfflineAndDuplicateAndLostAckNeverCreditTime() {
        val r = rig(); r.device.setQueue(listOf(task), 1)
        r.device.start(60, taskId = task.occurrenceId); r.clock.advance(60_000); r.device.poll()
        val before = r.device.state.snapshot.v5
        val event = r.device.confirmTaskCompleted()
        assertEquals(event, r.device.confirmTaskCompleted())
        r.device.reboot()
        assertEquals(listOf(event), r.device.state.taskCompletions)
        val link = ExpeditionLink(r.device); link.disconnect()
        val result = event.copy(status = TaskCompletionStatus.APPLIED, message = "已完成")
        rejects { link.acknowledgeTaskCompletion(result) }
        assertEquals(TaskCompletionStatus.PENDING, r.device.state.taskCompletions.single().status)
        link.connect(); link.dropNextResponse = true
        rejects { link.acknowledgeTaskCompletion(result) }
        link.acknowledgeTaskCompletion(result); link.acknowledgeTaskCompletion(result)
        assertEquals(listOf(result), r.device.state.taskCompletions)
        assertEquals(before, r.device.state.snapshot.v5)
    }

    @Test fun failedCompletionCommitDoesNotExposeSuccessAndCanBeRetriedAfterRecovery() {
        val r = rig(); r.device.setQueue(listOf(task), 1)
        r.device.start(60, taskId = task.occurrenceId); r.clock.advance(60_000); r.device.poll()
        val before = r.device.durableState(); r.store.failNextWrite = true
        rejects { r.device.confirmTaskCompleted() }
        assertEquals(before, r.device.state); assertTrue(r.device.state.taskCompletions.isEmpty())
        r.device.reboot(); r.device.confirmTaskCompleted()
        assertEquals(1, r.device.state.taskCompletions.size)
        assertEquals(60L, r.device.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }

    @Test fun pausingDoesNotUnlockGameNavigationAndContinueKeepsSameTask() {
        val r = rig(); r.device.setQueue(listOf(task), 1)
        r.device.start(60, taskId = task.occurrenceId)
        r.clock.advance(20_000); r.device.poll(); r.device.pause()
        rejects { r.device.selectPage(DevicePage.EXPLORE) }
        rejects { r.device.selectTask(null) }
        r.device.end(); r.device.continueTask()
        assertEquals(DeviceSessionPhase.IDLE, r.device.state.phase)
        assertEquals(DevicePage.STUDY, r.device.state.page)
        assertEquals(task.occurrenceId, r.device.state.selectedOccurrenceId)
        r.device.startSelected(); r.clock.advance(60_000); r.device.poll()
        assertEquals(listOf(20L, 60L), r.device.state.sessions.map { it.effectiveSeconds })
        assertEquals(80L, r.device.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }

    @Test fun directionalDeviceInputsOperateLearningWithoutExternalForm() {
        val r = rig(); r.device.setQueue(listOf(task), 1)
        r.device.selectPage(DevicePage.STUDY)
        r.device.deviceInput(DeviceInput.UP)
        r.device.deviceInput(DeviceInput.DOWN)
        assertEquals(task.occurrenceId, r.device.state.selectedOccurrenceId)
        r.device.deviceInput(DeviceInput.LEFT)
        assertEquals(900L, r.device.state.plannedSeconds)
        r.device.deviceInput(DeviceInput.CONFIRM)
        assertEquals(DeviceSessionPhase.FOCUSING, r.device.state.phase)
        r.clock.advance(61_000); r.device.poll()
        r.device.deviceInput(DeviceInput.PAUSE)
        r.device.deviceInput(DeviceInput.RIGHT); r.device.deviceInput(DeviceInput.CONFIRM)
        assertEquals(DeviceSessionPhase.PAUSED, r.device.state.phase)
        r.device.deviceInput(DeviceInput.CONFIRM)
        assertEquals(DeviceSessionPhase.FOCUSING, r.device.state.phase)
        r.device.deviceInput(DeviceInput.BACK); r.device.deviceInput(DeviceInput.RIGHT); r.device.deviceInput(DeviceInput.CONFIRM)
        assertEquals(DeviceSessionPhase.RESULT, r.device.state.phase)
        assertEquals(61L, r.device.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }

    @Test fun queuedDateChangesWithIndependentTransportRevisionAndDoesNotRewriteActiveSource() {
        val r = rig(); val link = ExpeditionLink(r.device)
        link.sendQueue(listOf(task), 1, taskRevision = 12, queueDate = "2026-09-13")
        r.device.start(60, taskId = task.occurrenceId)
        val tomorrow = task.copy(occurrenceId = "repeat:math:2026-09-14", scheduledDate = "2026-09-14")
        link.sendQueue(listOf(tomorrow), 2, taskRevision = 12, queueDate = "2026-09-14")
        assertEquals(12L, r.device.state.lastTaskRevision)
        assertEquals(2L, r.device.state.queueRevision)
        assertEquals(task.occurrenceId, r.device.state.session!!.occurrenceId)
        assertEquals(tomorrow, r.device.state.taskQueue.single())
    }

    @Test fun migrationArchivesOldChecksummedStateAndRefundsPreparationExactlyOnce() {
        val original = ExpeditionSnapshot("world", "device", "controller", "expedition-simulator", revision = 7)
        val focus = FocusAccounting.allocate(FocusAccounting.credit(original.focus, FocusCheckpoint("old-session", 1279)), "old-run", 1200)
        val old = ExpeditionDeviceState(original.copy(focus = focus,
            active = ExpeditionRun("old-run", 1, ExpeditionStatus.READY, allocatedSeconds = 1200)))
        val directory = temporary.newFolder("migration")
        val store = AtomicExpeditionStore(directory); store.write(old)
        val device = legacyExpeditionDevice(content, store, ManualExpeditionClock(), "expedition-simulator", "controller")
        assertEquals(5, device.state.snapshot.rulesVersion)
        assertEquals(1279L, device.state.snapshot.focus.reserveSeconds)
        assertEquals(0L, device.state.snapshot.focus.netAllocatedSeconds)
        assertTrue(device.state.snapshot.revision > 7)
        assertEquals(1, directory.listFiles()!!.count { it.name.startsWith("before-v5-") })
        val migrated = device.durableState(); device.reboot()
        assertEquals(migrated, device.durableState())
    }

    @Test fun migrationKeepsEnteredLegacyMapPositionCargoClaimsAndPaidAccess() {
        val original = ExpeditionSnapshot("world", "device", "controller", "expedition-simulator")
        val focus = FocusAccounting.allocate(FocusAccounting.credit(original.focus, FocusCheckpoint("old", 1229)), "run", 1200)
        val run = ExpeditionRun("run", 1, ExpeditionStatus.EXPLORING, 1200, GridPoint(3, 5), Direction.WEST,
            Materials(alloy = 2), claimedSites = setOf("A"))
        val store = MemoryExpeditionStore().apply { value = ExpeditionDeviceState(original.copy(focus = focus, active = run, scene = ExpeditionScene.MAP)) }
        val device = legacyExpeditionDevice(content, store, ManualExpeditionClock(), "expedition-simulator", "controller")
        val actual = device.state.snapshot.active!!
        assertEquals(run.position, actual.position); assertEquals(run.facing, actual.facing)
        assertEquals(run.cargo, actual.cargo); assertEquals(run.claimedSites, actual.claimedSites)
        assertEquals(1, actual.contentVersion)
        assertEquals(29L, device.state.snapshot.focus.reserveSeconds)
        assertTrue(1 in device.state.snapshot.regionAccess)
    }

    @Test fun baseProposalLostResponseReturnsSameReceiptWithoutRepeatedMaterialCost() {
        val r = rig()
        val seeded = r.device.state.copy(snapshot = r.device.state.snapshot.copy(scene = ExpeditionScene.BASE,
            inventory = Materials(10, 10, 10), base = r.device.state.snapshot.base.copy(facilities = setOf("workshop"))))
        r.store.value = seeded
        val device = legacyExpeditionDevice(content, r.store, r.clock, "expedition-simulator", "controller")
        val proposal = BaseProposal("craft-rack", device.state.snapshot.worldId, 1, ExpeditionActionKind.CRAFT, Equipment.RACK)
        val link = ExpeditionLink(device)
        link.disconnect(); rejects { link.applyBaseProposal(proposal) }
        assertEquals(seeded, device.durableState())
        link.connect(); link.dropNextProposalResponse = true
        rejects { link.applyBaseProposal(proposal) }
        assertTrue(Equipment.RACK in device.state.snapshot.ownedEquipment)
        val committed = device.durableState()
        val receipt = link.applyBaseProposal(proposal)
        assertEquals(BaseProposalStatus.APPLIED, receipt.status)
        assertEquals(committed, device.durableState())
        assertEquals(1, device.state.proposalReceipts.size)
        assertEquals(seeded.snapshot.inventory - content.recipes.single { it.equipment == Equipment.RACK }.cost, device.state.snapshot.inventory)
        assertEquals(seeded.snapshot.focus, device.state.snapshot.focus)
    }

    @Test fun failedBaseProposalSavesNeitherReceiptNorResourceChange() {
        val r = rig()
        r.store.value = r.device.state.copy(snapshot = r.device.state.snapshot.copy(scene = ExpeditionScene.BASE))
        val device = legacyExpeditionDevice(content, r.store, r.clock, "expedition-simulator", "controller")
        val proposal = BaseProposal("plant", device.state.snapshot.worldId, 1, ExpeditionActionKind.PLANT, slot = 0, itemId = "glow_moss")
        val before = device.durableState(); r.store.failNextWrite = true
        rejects { device.applyBaseProposal(proposal) }
        assertEquals(before, device.state); assertTrue(device.state.proposalReceipts.isEmpty())
        device.reboot()
        assertEquals(BaseProposalStatus.APPLIED, device.applyBaseProposal(proposal).status)
        val after = device.durableState()
        device.applyBaseProposal(proposal)
        assertEquals(after, device.durableState())
        assertEquals(1, device.state.snapshot.base.plantSlots.size)
    }

    @Test fun pendingLegacyRestoreFinishesBeforeV4Migration() {
        val old = ExpeditionDeviceState(ExpeditionSnapshot("old-world", "device", "controller", "expedition-simulator",
            focus = FocusAccounting.credit(FocusLedger(), FocusCheckpoint("old", 59))))
        val store = MemoryExpeditionStore().apply { value = old }
        val device = legacyExpeditionDevice(content, store, ManualExpeditionClock(), "expedition-simulator", "controller", deferBootRecovery = true)
        assertEquals(old, device.durableState())
        val payload = device.exportBackup()
        device.restoreBackup(payload, expeditionSha(payload.toByteArray(Charsets.UTF_8)), "pending-v3-restore")
        assertEquals(2, device.state.snapshot.rulesVersion)
        device.completeBootRecovery()
        assertEquals(5, device.state.snapshot.rulesVersion)
        assertEquals("pending-v3-restore", device.state.restoreTransactionId)
        assertEquals(59L, device.state.snapshot.focus.reserveSeconds)
        val migrated = device.durableState(); device.completeBootRecovery()
        assertEquals(migrated, device.durableState())
    }

    @Test fun activeLegacySessionKeepsFrozenNullOccurrenceSourceWhileNewSessionIncludesOccurrence() {
        val oldSession = FocusSession("old-session", "device", "world", occurrenceId = task.occurrenceId, taskId = task.taskId,
            taskTitle = task.title, taskPath = task.path, listName = task.listName, taskRevision = task.revision,
            plannedSeconds = 600, effectiveSeconds = 59, committedEffectiveSeconds = 59, rulesVersion = 2)
        val ledger = FocusAccounting.credit(FocusLedger(), FocusCheckpoint(oldSession.sessionId, 59, task.taskId,
            task.title, task.path.joinToString(" / "), task.listName))
        val old = ExpeditionDeviceState(ExpeditionSnapshot("world", "device", "controller", "expedition-simulator", focus = ledger,
            focusState = ExpeditionFocusState.FOCUSING), phase = DeviceSessionPhase.FOCUSING, session = oldSession, taskQueue = listOf(task), queueRevision = 1)
        val store = MemoryExpeditionStore().apply { value = old }; val clock = ManualExpeditionClock()
        val device = legacyExpeditionDevice(content, store, clock, "expedition-simulator", "controller")
        assertEquals(DeviceSessionPhase.RECOVERY, device.state.phase)
        device.settleRecovery()
        assertNull(device.state.snapshot.focus.sources.getValue("old-session").occurrenceId)
        device.idle(); device.start(60, taskId = task.occurrenceId); clock.advance(60_000); device.poll()
        assertEquals(task.occurrenceId, device.state.snapshot.v5!!.study.sources.getValue(device.state.session!!.sessionId).occurrenceId)
        assertEquals(119L, device.state.snapshot.v5!!.study.totalEffectiveSeconds)
    }
}
