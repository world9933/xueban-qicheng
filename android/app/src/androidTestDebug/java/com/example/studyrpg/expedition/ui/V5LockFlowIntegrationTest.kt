package com.example.studyrpg.expedition.ui

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.MainActivity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.expedition.runtime.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Actual controls drive independent channels. Only explicit demo time skips real waiting. */
@RunWith(AndroidJUnit4::class)
class V5LockFlowIntegrationTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val profile="expedition-demo"
    private var scenario:ActivityScenario<MainActivity>?=null

    @Test fun taskPassesEachLockGateAndFullLearningReachesChartWithoutCheckboxRewards()=withArchive {
        val task=createTaskAndStart()
        assertEquals(LockFlowStage.UNKNOWN,read().lockFlow.stage)
        assertEquals(0L,read().session!!.effectiveSeconds)
        openControls()
        clickText("恢复空槽与开锁状态")
        waitState { it.lockFlow.stage==LockFlowStage.WAITING_SLOT }
        clickTag("V5Slot-OCCUPIED")
        waitState { it.lockFlow.stage==LockFlowStage.WAITING_DRAWER }
        assertEquals(0L,read().snapshot.v5!!.energy.balanceUnits)
        clickTag("V5Drawer-CLOSED")
        waitState { it.lockFlow.stage==LockFlowStage.LOCKING }
        assertEquals(0L,read().session!!.effectiveSeconds)
        clickTag("V5Bolt-LOCKED")
        waitState { it.phase==DeviceSessionPhase.FOCUSING }
        clickText("演示 +25 分钟")
        waitState { it.phase==DeviceSessionPhase.RESULT }
        val earned=read().snapshot.v5!!
        assertEquals(1500L,earned.study.totalEffectiveSeconds)
        assertEquals(1500L,earned.study.totalVerifiedLockSeconds)
        assertEquals(4500L,earned.energy.balanceUnits)
        assertEquals(1L,earned.lockResources.balance)
        assertEquals(1L,earned.chart.completedCells)
        assertEquals(task,earned.study.sources.values.single().taskTitle)
        assertTrue(earned.chart.discoveries.isNotEmpty())
        assertTrue(earned.sideQuestClaims.isEmpty())
        waitState { it.lockFlow.stage==LockFlowStage.UNLOCKING }
        assertEquals(LockFlowStage.UNLOCKING,read().lockFlow.stage)
        clickTag("V5Bolt-UNLOCKED")
        waitState { it.lockFlow.stage==LockFlowStage.UNLOCKED }
        openTerminal()
        insideClick(hasTestTag("V4CompleteStudyTask"))
        waitState { it.taskCompletions.singleOrNull()?.status==TaskCompletionStatus.APPLIED }
        assertEquals(earned,read().snapshot.v5)
        val occurrence=read().session!!.occurrenceId!!
        assertEquals("COMPLETED",runBlocking { StudyDatabase.open(context,profile).dao().occurrence(occurrence)!!.status })
        screenshot("verified-learning-result")
        compose.onNodeWithTag("V4CloseDevice").performClick()
        compose.onNodeWithText("星图",useUnmergedTree=true).performClick()
        waitTag("V5StarChartPage")
        screenshot("verified-learning-chart")
        scenario!!.recreate()
        waitTag("V5StarChartPage")
        assertEquals(earned,read().snapshot.v5)
    }

    @Test fun removingOccupancyPausesAndOrdinaryRemainderDoesNotBackfillLockProof()=withArchive {
        createTaskAndStart()
        openControls()
        clickText("恢复空槽与开锁状态")
        clickTag("V5Slot-OCCUPIED")
        clickTag("V5Drawer-CLOSED")
        waitState { it.lockFlow.stage==LockFlowStage.LOCKING }
        clickTag("V5Bolt-LOCKED")
        waitState { it.phase==DeviceSessionPhase.FOCUSING }
        clickText("演示 +5 分钟")
        clickTag("V5Slot-EMPTY")
        waitState { it.phase==DeviceSessionPhase.PAUSED }
        val locked=read().session!!.verifiedLockSeconds
        assertTrue(locked in 300..330)
        val paused=read().snapshot.v5!!
        openTerminal()
        insideClick(hasTestTag("V5SwitchOrdinary"))
        compose.onNodeWithTag("V5ConfirmOrdinary").performClick()
        waitState { it.lockFlow.stage==LockFlowStage.UNLOCKING }
        assertEquals(paused,read().snapshot.v5)
        screenshot("mixed-waiting-unlock")
        openControls()
        clickTag("V5Bolt-UNLOCKED")
        waitState { it.phase==DeviceSessionPhase.FOCUSING }
        clickText("演示 +25 分钟")
        waitState { it.phase==DeviceSessionPhase.RESULT }
        val result=read().snapshot.v5!!
        assertEquals(1500L,result.study.totalEffectiveSeconds)
        assertEquals(locked,result.study.totalVerifiedLockSeconds)
        assertEquals(3000L+locked,result.energy.balanceUnits)
        assertEquals(0L,result.lockResources.balance)
        assertEquals(locked,result.lockResources.remainderSeconds)
        assertEquals(1L,result.chart.completedCells)
        val task=read().session!!.taskId!!
        assertTrue(runBlocking { StudyDatabase.open(context,profile).dao().node(task)!!.lockRequired })
        openTerminal()
        screenshot("mixed-learning-result")
    }

    private fun withArchive(block:()->Unit) {
        val guard=ExactDemoNamespaceGuard(context,profile)
        try {
            guard.prepare()
            scenario=ActivityScenario.launch(Intent(context,MainActivity::class.java)
                .putExtra("expeditionProfile",profile).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            waitTag("V5StarChartPage")
            block()
        } finally {
            scenario?.close()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            guard.restore()
        }
    }
    private fun createTaskAndStart():String {
        val title="盒锁验证 ${UUID.randomUUID().toString().take(6)}"
        compose.onNodeWithText("任务",useUnmergedTree=true).performClick()
        waitTag("task-workspace")
        compose.onNodeWithTag("task-workspace").performScrollToNode(hasText("添加任务"))
        compose.onNodeWithText("添加任务").performClick()
        compose.onNodeWithText("任务标题").performTextInput(title)
        Espresso.closeSoftKeyboard()
        clickTag("V5SaveAndViewDevice")
        waitTag("V4DeviceSurface")
        waitState { it.taskQueue.any { task->task.title==title&&task.lockRequired } }
        insideClick(hasText(title))
        insideClick(hasTestTag("expedition-start-focus"))
        // Session creation is durably saved before the independent preflight result is published.
        waitState { it.session?.taskTitle==title && it.lockFlow.stage==LockFlowStage.UNKNOWN }
        return title
    }
    private fun openControls() {
        if(compose.onAllNodesWithTag("V4CloseDevice").fetchSemanticsNodes().isNotEmpty())compose.onNodeWithTag("V4CloseDevice").performClick()
        compose.onNodeWithText("设备",useUnmergedTree=true).performClick()
        waitTag("V4OpenDevice")
        if(compose.onAllNodesWithText("收起开发与存档面板",substring=true).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithText("开发与存档面板",substring=true).performScrollTo().performClick()
        }
        waitTag("V5Slot-EMPTY")
    }
    private fun openTerminal() {
        compose.onNodeWithTag("V4OpenDevice").performScrollTo().performClick()
        waitTag("V4DeviceSurface")
    }
    private fun clickTag(tag:String)=clickNode(compose.onNodeWithTag(tag))
    private fun clickText(text:String)=clickNode(compose.onNodeWithText(text))
    private fun clickNode(node:SemanticsNodeInteraction) {
        compose.waitUntil(15_000) {
            runCatching {
                if(!node.isDisplayed())node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled()
            }.isSuccess
        }
        node.performClick()
    }
    private fun insideClick(matcher:SemanticsMatcher) {
        compose.waitUntil(15_000) {
            runCatching {
                compose.onNodeWithTag("V4StudyPage").performScrollToNode(matcher)
                compose.onNode(matcher and hasAnyAncestor(hasTestTag("V4DeviceSurface"))).assertIsDisplayed().assertIsEnabled()
            }.isSuccess
        }
        compose.onNode(matcher and hasAnyAncestor(hasTestTag("V4DeviceSurface"))).performClick()
    }
    private fun waitTag(tag:String) { compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() } }
    private fun read()=requireNotNull(AtomicExpeditionStore(File(context.filesDir,"device-$profile")).read())
    private fun waitState(predicate:(ExpeditionDeviceState)->Boolean) { compose.waitUntil(15_000) { runCatching { predicate(read()) }.getOrDefault(false) } }
    private fun screenshot(name:String) {
        val file=File(context.getExternalFilesDir(null),"qa/v5-lock/$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
    }
}
