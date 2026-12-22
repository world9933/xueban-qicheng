package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.model.*
import com.example.studyrpg.expedition.core.*
import org.junit.Assert.*
import org.junit.Test

class ExpeditionV6RuntimeTest {
    private val content=ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())
    private data class Rig(val clock:ManualExpeditionClock,val store:MemoryExpeditionStore,val device:ExpeditionDevice)
    private fun rig():Rig {
        val clock=ManualExpeditionClock();val store=MemoryExpeditionStore()
        return Rig(clock,store,ExpeditionDevice(content,store,clock,"expedition-simulator","controller"))
    }
    @Test fun targetTimeCreditsAndEntersRestWithOneDurableReceipt() {
        val r=rig();r.device.start(300,LockMode.UNLOCKED)
        r.clock.advance(300_000);r.device.poll()
        val done=r.device.durableState()
        assertEquals(DeviceSessionPhase.REST,done.phase)
        assertEquals(6,done.session!!.rulesVersion)
        assertEquals(600L,done.snapshot.v5!!.energy.balanceUnits)
        assertEquals(1,done.receipts.size)
        assertEquals(300L,done.receipts.single().effectiveSeconds)
        assertEquals(1,done.receipts.single().celestialIds.size)
        assertEquals(done.session!!.committedEffectiveSeconds,done.receipts.single().ordinarySeconds)
        r.device.end();r.device.rest();r.device.reboot()
        assertEquals(done.receipts,r.device.state.receipts)
        assertEquals(done.snapshot.v5!!.energy.balanceUnits,r.device.state.snapshot.v5!!.energy.balanceUnits)
    }
    @Test fun goalAndTaskAreFrozenEvenWhenQueueIsEdited() {
        val r=rig()
        val task=ExpeditionTask("o","t","真实任务",voyageGoalId="signal_analysis",plannedMinutes=5)
        r.device.setQueue(listOf(task),1);r.device.startSelected()
        r.device.setQueue(listOf(task.copy(title="更新标题",voyageGoalId="deep_echo",plannedMinutes=25)),2)
        r.clock.advance(75_000);r.device.end()
        val receipt=r.device.state.receipts.single()
        assertEquals("真实任务",receipt.taskTitle)
        assertEquals("signal_analysis",receipt.voyageGoalId)
        assertEquals(75L,r.device.state.snapshot.v6!!.goals["signal_analysis"])
        assertNull(r.device.state.snapshot.v6!!.goals["deep_echo"])
        assertEquals(300L,r.device.state.session!!.plannedSeconds)
    }
    @Test fun failedFinalWriteCannotPublishOnlyPartOfRewardsAndReceipt() {
        val r=rig();r.device.start(300,LockMode.UNLOCKED)
        val before=r.device.durableState()
        r.clock.advance(23_000);r.device.failNextWrite=true
        assertTrue(runCatching{r.device.end()}.isFailure)
        assertEquals(before,r.store.value)
        assertTrue(r.device.state.receipts.isEmpty())
        r.device.reboot();assertEquals(DeviceSessionPhase.RECOVERY,r.device.state.phase)
        r.device.settleRecovery()
        assertEquals(DeviceSessionPhase.REST,r.device.state.phase)
        assertEquals(0L,r.device.state.receipts.single().energyUnits)
    }
    @Test fun oldSessionStaysOnOldRulesUntilSafeEndAndBackupComesFirst() {
        val clock=ManualExpeditionClock();val store=MemoryExpeditionStore()
        val old=ExpeditionReducer(content).newWorldV5("old-world","old-device","controller","expedition-simulator")
        val session=FocusSession("old-session",old.deviceId,old.worldId,plannedSeconds=300,lockMode=LockMode.UNLOCKED,
            rulesVersion=5,currentSegmentMode=LockMode.UNLOCKED)
        val original=ExpeditionDeviceState(old.copy(focusState=ExpeditionFocusState.FOCUSING),phase=DeviceSessionPhase.FOCUSING,session=session)
        store.value=original
        val device=ExpeditionDevice(content,store,clock,"expedition-simulator","controller")
        assertEquals(5,device.state.snapshot.rulesVersion)
        assertEquals(DeviceSessionPhase.RECOVERY,device.state.phase)
        device.settleRecovery()
        assertEquals(6,device.state.snapshot.rulesVersion)
        assertEquals(5,device.state.session!!.rulesVersion)
        assertEquals(5,device.state.receipts.single().rewardRulesVersion)
        assertTrue(store.migrationArchives.any { it.session?.sessionId=="old-session" && it.snapshot.v6==null })
        assertEquals(0L,device.state.snapshot.v5!!.energy.balanceUnits)
    }
    @Test fun automaticViewDoesNotUnlockGameplayAndReceiptSurvivesRest() {
        val r=rig();r.device.start(300,LockMode.UNLOCKED)
        r.device.selectPage(DevicePage.EXPLORE)
        assertEquals(DevicePage.EXPLORE,r.device.state.page)
        assertTrue(runCatching{r.device.selectPage(DevicePage.BASE)}.isFailure)
        r.clock.advance(35_000);r.device.end()
        val receipt=r.device.state.receipts.single()
        r.device.idle();r.device.reboot()
        assertNull(r.device.state.session)
        assertEquals(receipt,r.device.state.receipts.single())
    }
    @Test fun pendingFullRestoreCompletesBeforeV6ChangesTheSchema() {
        val old=ExpeditionDeviceState(ExpeditionSnapshot("old-world","old-device","controller","expedition-simulator",
            focus=FocusAccounting.credit(FocusLedger(),FocusCheckpoint("old",59))))
        val store=MemoryExpeditionStore().apply{value=old}
        val device=ExpeditionDevice(content,store,ManualExpeditionClock(),"expedition-simulator","controller",deferBootRecovery=true)
        val payload=device.exportBackup()
        device.restoreBackup(payload,expeditionSha(payload.toByteArray(Charsets.UTF_8)),"pending-full-restore")
        assertEquals(2,device.state.snapshot.rulesVersion)
        assertNull(device.state.snapshot.v6)
        device.completeBootRecovery()
        assertEquals(6,device.state.snapshot.rulesVersion)
        assertEquals("pending-full-restore",device.state.restoreTransactionId)
        assertEquals(59L,device.state.snapshot.focus.totalCreditedSeconds)
        assertTrue(store.migrationArchives.any{it.snapshot.rulesVersion==2 && it.restoreTransactionId=="pending-full-restore"})
    }
    @Test fun unearnedTaskReferencedCompanionIsNotClaimedByNewFocus() {
        val r=rig()
        val task=ExpeditionTask("o","t","尚未救援伙伴的任务",companionId="yaya",plannedMinutes=1)
        r.device.setQueue(listOf(task),1);r.device.startSelected()
        assertNull(r.device.state.session!!.companionId)
        r.clock.advance(60_000);r.device.poll()
        assertNull(r.device.state.snapshot.v5!!.study.sources.getValue(r.device.state.session!!.sessionId).companionId)
        assertFalse("yaya" in r.device.state.snapshot.v6!!.companions)
    }
    @Test fun restDoesNotPretendRebootConfirmedUnlockAndRetryKeepsReceipt() {
        val clock=ManualExpeditionClock();val store=MemoryExpeditionStore()
        val device=ExpeditionDevice(content,store,clock,"expedition-demo","controller")
        device.simulateSensors(SlotOccupancy.OCCUPIED,DrawerPosition.CLOSED,BoltPosition.UNLOCKED)
        device.start(60,LockMode.LOCKBOX);device.simulateSensors(bolt=BoltPosition.LOCKED)
        clock.advance(60_000);device.poll()
        assertEquals(DeviceSessionPhase.REST,device.state.phase)
        assertEquals(LockFlowStage.UNLOCKING,device.state.lockFlow.stage)
        assertTrue(runCatching{device.start(60,LockMode.UNLOCKED)}.isFailure)
        val receipt=device.state.receipts.single()
        assertEquals(60L,receipt.verifiedLockSeconds)
        device.reboot()
        assertEquals(DeviceSessionPhase.REST,device.state.phase)
        assertEquals(LockFlowStage.UNKNOWN,device.state.lockFlow.stage)
        device.emergencyUnlock();device.simulateSensors(bolt=BoltPosition.UNLOCKED)
        assertEquals(LockFlowStage.UNLOCKED,device.state.lockFlow.stage)
        assertEquals(receipt,device.state.receipts.single())
        assertEquals(180L,device.state.snapshot.v5!!.energy.balanceUnits)
    }
    @Test fun missingHardwareDoesNotCreateVerifiedTimeInV6() {
        val r=rig();r.device.start(300,LockMode.LOCKBOX)
        r.clock.advance(100_000);r.device.poll()
        assertEquals(LockFlowStage.UNSUPPORTED,r.device.state.lockFlow.stage)
        assertEquals(0L,r.device.state.session!!.verifiedLockSeconds)
        r.device.end()
        assertEquals(DeviceSessionPhase.REST,r.device.state.phase)
        assertEquals(0L,r.device.state.receipts.single().lockCrystals)
        assertNotEquals(LockFlowStage.UNLOCKED,r.device.state.lockFlow.stage)
    }
}
