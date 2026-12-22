package com.example.studyrpg.expedition.ui

import android.content.Intent
import android.graphics.Bitmap
import android.view.inspector.WindowInspector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.MainActivity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.core.model.LockMode
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.AtomicExpeditionStore
import com.example.studyrpg.expedition.runtime.SlotOccupancy
import com.example.studyrpg.expedition.runtime.DrawerPosition
import com.example.studyrpg.expedition.runtime.BoltPosition
import com.example.studyrpg.expedition.runtime.LockFlowStage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** The host varies real wm size/density/font settings. This test never changes those settings. */
@SdkSuppress(minSdkVersion = 29)
@OptIn(ExperimentalTestApi::class)
class V4WindowInteractionTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val profile = "expedition-simulator"
    private val caseName get() = InstrumentationRegistry.getArguments().getString("v4WindowCase")
        ?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) } ?: "phone"
    private val runId="v5-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}"
    private val caseDirectory get()=File(context.getExternalFilesDir(null),"qa/windows/$caseName").also{it.mkdirs()}
    private val directory get() = File(caseDirectory,runId).also { it.mkdirs() }
    private fun device() = requireNotNull(AtomicExpeditionStore(File(context.filesDir, "device-$profile")).read())
    private val studyEvidence=mutableListOf<JsonObject>()

    @Test fun longEditorSurvivesImeAndRecreationThenScaledPreviewAcceptsActualObjectTouch() {
        val guard = ExactDemoNamespaceGuard(context, profile)
        var activity: ActivityScenario<MainActivity>? = null
        var database: StudyDatabase? = null
        val marker = UUID.randomUUID().toString().take(8)
        val title = ("V4窗口${marker} " + "完成学习任务并记录思考".repeat(20)).take(120)
        val note = ("窗口验收 $marker\n" + "阅读、复习并记录问题与收获。\n".repeat(450)).take(5000)
        try {
            saveResult("running")
            guard.prepare()
            activity = ActivityScenario.launch(Intent(context, MainActivity::class.java)
                .putExtra("expeditionProfile", profile).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            waitTag("V5StarChartPage"); screenshot("01-star-chart")
            compose.onNodeWithText("任务", useUnmergedTree = true).performClick()
            waitTag("task-workspace")
            compose.onNodeWithTag("task-workspace").performScrollToNode(hasText("添加任务"))
            compose.onNodeWithText("添加任务").performClick()
            compose.onNode(hasText("任务标题") and hasSetTextAction()).performTextInput(title)
            compose.onNodeWithText("更多：备注、日期、清单与重复").performScrollTo().performClick()
            val noteField = compose.onNode(hasText("备注") and hasSetTextAction())
            noteField.performScrollTo().performClick().performTextInput(note)
            assertSaveWithIme(); screenshot("02-long-editor-ime")
            activity.recreate()
            compose.waitUntil(15_000) { compose.onAllNodes(hasText("备注") and hasSetTextAction()).fetchSemanticsNodes().size == 1 }
            noteField.performScrollTo().performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            assertSaveWithIme(); screenshot("03-restored-editor-ime")
            compose.onNodeWithText("保存任务").assertIsDisplayed().performClick()
            val openedDatabase = StudyDatabase.open(context, profile)
            database = openedDatabase
            compose.waitUntil(15_000) { runBlocking { openedDatabase.dao().nodes().any { it.title == title && it.note == note } } }
            compose.waitUntil(15_000) { runCatching { device().taskQueue.any { it.title == title } }.getOrDefault(false) }
            screenshot("04-task-and-auto-queue")
            compose.onNodeWithText("设备", useUnmergedTree = true).performClick()
            waitTag("V4OpenDevice")
            compose.onNodeWithTag("V4OpenDevice").performScrollTo().performClick()
            waitTag("V4DeviceSurface")
            verifyOrdinaryFallbackAndEarlySettlement(title,"adaptive")
            compose.onNodeWithTag("V4HardwarePreviewToggle").assertIsDisplayed().performClick()
            verifyOrdinaryFallbackAndEarlySettlement(title,"native-800x480")
            compose.onNodeWithTag("V4HardwarePreviewToggle").assertIsDisplayed().performClick()
            insideClick(hasTestTag("V4DeviceTab-BASE"))
            insideClick(hasTestTag("V4Option-tutorial"))
            compose.waitUntil(15_000) { device().snapshot.active?.kind == RunKind.PROLOGUE }
            screenshot("05-adaptive-map")
            insideClick(hasTestTag("V4Move-RIGHT"))
            compose.waitUntil(15_000) { device().snapshot.active?.position == GridPoint(2, 1) }
            // Keyboard control is an actual key event, through the same device surface.
            compose.onNodeWithTag("V4DeviceSurface").performKeyInput { pressKey(Key.DirectionLeft) }
            compose.waitUntil(15_000) { device().snapshot.active?.position == GridPoint(1, 1) }
            compose.onNodeWithTag("V4DeviceSurface").performKeyInput { pressKey(Key.DirectionRight) }
            compose.waitUntil(15_000) { device().snapshot.active?.position == GridPoint(2, 1) }
            screenshot("06-accessible-directions")
            compose.onNodeWithTag("V4HardwarePreviewToggle").performClick()
            waitTag("V4GameBoard")
            screenshot("07-native-preview")
            val board = compose.onNodeWithTag("V4GameBoard")
            val bounds = board.fetchSemanticsNode().boundsInRoot
            assertTrue("Scaled preview must retain a visible map", bounds.width > 80f && bounds.height > 60f)
            val viewport = BoardViewport(bounds.width, bounds.height)
            val point = Offset(viewport.left + (3 * 48f + 24f) * viewport.scale,
                viewport.top + (1 * 48f + 24f) * viewport.scale)
            board.performTouchInput { click(point) }
            compose.waitUntil(15_000) { device().snapshot.scene == ExpeditionScene.INSPECT && device().snapshot.inspectionSite == "e" }
            screenshot("08-touch-acknowledged")
            val config = context.resources.configuration
            val evidence = buildJsonObject {
                put("status", "passed"); put("case", caseName); put("fontScale", config.fontScale)
                put("widthDp", config.screenWidthDp); put("heightDp", config.screenHeightDp)
                put("titleCharacters", title.length); put("noteCharacters", note.length)
                put("imeVisibleOnSave", true); put("activityRecreationPreservedText", true)
                put("automaticQueue", true); put("keyboardAndDpadMovedSameRover", true)
                put("scaledPreviewObjectTouch", "e"); put("normalEnergyUnits", device().snapshot.v5!!.energy.balanceUnits)
                put("studyLayouts",JsonArray(studyEvidence))
                put("namespaceRestoredInFinally", true)
            }
            saveResult("passed",evidence=evidence)
        } catch(failure:Throwable){
            captureFailure(failure)
            saveResult("failed",error=failure.stackTraceToString())
            throw failure
        } finally {
            try{activity?.close(); instrumentation.waitForIdleSync(); database?.close(); guard.restore()}
            catch(restorationFailure:Throwable){
                saveResult("failed",error="Namespace restoration failed:\n${restorationFailure.stackTraceToString()}")
                throw restorationFailure
            }
        }
    }

    private fun waitTag(tag: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }
    private fun insideClick(matcher: SemanticsMatcher) {
        val node=insideVisible(matcher)
        compose.waitUntil(15_000){runCatching{node.assertIsEnabled()}.isSuccess}
        node.performClick()
    }
    private fun insideVisible(matcher: SemanticsMatcher):SemanticsNodeInteraction {
        val scoped = matcher and hasAnyAncestor(hasTestTag("V4DeviceSurface"))
        compose.waitUntil(15_000) {
            if (runCatching { compose.onNode(scoped).isDisplayed() }.getOrDefault(false)) true
            else {
                val lists = compose.onAllNodes(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("V4DeviceSurface")))
                (0 until lists.fetchSemanticsNodes().size).any { index ->
                    runCatching {
                        lists[index].performScrollToNode(matcher)
                        if(!compose.onNode(scoped).isDisplayed())compose.onNode(scoped).performScrollTo()
                        compose.onNode(scoped).isDisplayed()
                    }.getOrDefault(false)
                }
            }
        }
        return compose.onNode(scoped).assertIsDisplayed()
    }
    /** Both real window layouts must allow the entire sensor/fallback/end path through their screen. */
    private fun verifyOrdinaryFallbackAndEarlySettlement(title:String,layout:String){
        insideClick(hasTestTag("V4DeviceTab-STUDY"))
        insideClick(hasText(title))
        compose.waitUntil(15_000){device().taskQueue.single{it.title==title}.occurrenceId==device().selectedOccurrenceId}
        val queued=device().taskQueue.single{it.title==title}
        assertTrue(queued.lockRequired)
        insideVisible(hasTestTag("V5UseLockbox")).assertIsOn()
        screenshot("study-$layout-01-task-and-lock-preference")
        val before=device().snapshot.v5!!
        insideClick(hasTestTag("expedition-start-focus"))
        compose.waitUntil(15_000){device().lockFlow.stage==LockFlowStage.UNSUPPORTED}
        assertEquals(SlotOccupancy.UNKNOWN,device().sensors.occupancy)
        assertEquals(DrawerPosition.UNKNOWN,device().sensors.drawer)
        assertEquals(BoltPosition.UNKNOWN,device().sensors.bolt)
        assertEquals(0L,device().session!!.effectiveSeconds)
        assertEquals(before.study,device().snapshot.v5!!.study)
        listOf("放入状态未知","抽屉状态未知","锁定反馈未知").forEach{insideVisible(hasText(it)).assertIsDisplayed()}
        insideVisible(hasTestTag("V5LockFlow-UNSUPPORTED")).assertTextContains("未接入独立放机槽",substring=true)
        screenshot("study-$layout-02-unknown-detection")
        insideVisible(hasTestTag("V5RetryDetection")).assertIsEnabled()
        insideVisible(hasTestTag("V5SwitchOrdinary")).assertIsEnabled()
        screenshot("study-$layout-03-accessible-ordinary-fallback")
        insideClick(hasTestTag("V5SwitchOrdinary"))
        compose.onNodeWithTag("V5ConfirmOrdinary").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("保留此前确认的盒锁投入。之后普通学习每分钟1航能、不产生晶核；真实星图与植物进度相同。任务默认盒锁设置不变，已锁定时会先请求开锁。").assertIsDisplayed()
        screenshot("study-$layout-04-explicit-confirmation")
        compose.onNodeWithTag("V5ConfirmOrdinary").performClick()
        compose.waitUntil(15_000){device().phase==DeviceSessionPhase.FOCUSING}
        assertEquals(LockMode.UNLOCKED,device().session!!.currentSegmentMode)
        assertEquals(queued.occurrenceId,device().session!!.occurrenceId)
        insideVisible(hasTestTag("expedition-focus-state")).assertTextEquals(phaseTitle(DeviceSessionPhase.FOCUSING))
        // End promptly; this adaptation check does not advance a clock or wait for a full focus target.
        insideVisible(hasTestTag("V5EmergencyUnlock")).assertIsEnabled()
        insideVisible(hasTestTag("V5EndStudy")).assertIsEnabled()
        screenshot("study-$layout-05-end-action-accessible")
        insideClick(hasTestTag("V5EndStudy"))
        compose.onNodeWithText("结束并结算").assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(15_000){device().phase==DeviceSessionPhase.RESULT}
        val settled=device();val session=settled.session!!;val world=settled.snapshot.v5!!
        assertTrue(session.effectiveSeconds<session.plannedSeconds)
        assertEquals(0L,session.verifiedLockSeconds)
        assertEquals(session.effectiveSeconds,session.committedEffectiveSeconds)
        assertEquals(before.study.totalEffectiveSeconds+session.effectiveSeconds,world.study.totalEffectiveSeconds)
        assertEquals(before.energy.balanceUnits+session.effectiveSeconds*2,world.energy.balanceUnits)
        assertEquals(before.chart.totalSurveySeconds+session.effectiveSeconds,world.chart.totalSurveySeconds)
        assertEquals(before.lockResources,world.lockResources)
        insideVisible(hasText("这一段，留下了这些改变"))
        insideVisible(hasText("航能 · 当前",substring=true))
        insideVisible(hasText("确认结算，进入休息")).assertIsEnabled()
        screenshot("study-$layout-06-settlement-and-rest")
        insideClick(hasText("确认结算，进入休息"))
        compose.waitUntil(15_000){device().phase==DeviceSessionPhase.REST}
        insideVisible(hasText("结束休息，返回准备")).assertIsEnabled()
        assertTrue(device().taskQueue.any{it.occurrenceId==queued.occurrenceId&&it.lockRequired})
        assertTrue(device().taskCompletions.isEmpty())
        studyEvidence+=buildJsonObject{
            put("layout",layout);put("taskFoundAndSelected",true);put("sensorsUnknown",true);put("unsupportedTimerSeconds",0)
            put("ordinaryConfirmationExplicit",true);put("actualEffectiveSeconds",session.effectiveSeconds)
            put("energyAddedUnits",session.effectiveSeconds*2);put("verifiedLockSeconds",0);put("crystalAdded",0)
            put("endAndEmergencyReachable",true);put("restReached",true);put("taskPreferenceRetained",true)
        }
    }
    private fun assertSaveWithIme() {
        compose.waitUntil(15_000) {
            compose.runOnUiThread { WindowInspector.getGlobalWindowViews().any {
                it.hasWindowFocus() && ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            } }
        }
        compose.onNodeWithText("保存任务").assertIsDisplayed().assertIsEnabled()
    }
    private fun screenshot(name: String) {
        if (compose.onAllNodesWithTag("V4DeviceSurface").fetchSemanticsNodes().isNotEmpty()) {
            waitTag("V4DeviceProjection-${device().snapshot.revision}")
        }
        compose.waitForIdle()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun saveResult(status:String,error:String?=null,evidence:JsonObject?=null){
        val config=context.resources.configuration
        val result=buildJsonObject{
            evidence?.forEach{(key,value)->put(key,value)}
            put("status",status);put("runId",runId);put("case",caseName);put("fontScale",config.fontScale)
            put("widthDp",config.screenWidthDp);put("heightDp",config.screenHeightDp)
            put("evidenceDirectory","qa/windows/$caseName/$runId")
            if(error!=null)put("failure",error)
        }.toString()
        File(directory,"result.json").writeText(result)
        File(caseDirectory,"result.json").writeText(result)
    }
    private fun captureFailure(failure:Throwable){
        File(directory,"failure.txt").writeText(failure.stackTraceToString())
        runCatching{
            instrumentation.uiAutomation.takeScreenshot()?.let{bitmap->
                File(directory,"failure-screen.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
                bitmap.recycle()
            }
        }.onFailure{File(directory,"failure-screen-error.txt").writeText(it.stackTraceToString())}
        runCatching{compose.onRoot(useUnmergedTree=true).printToString()}
            .onSuccess{File(directory,"failure-semantics.txt").writeText(it)}
            .onFailure{File(directory,"failure-semantics-error.txt").writeText(it.stackTraceToString())}
        runCatching{compose.onNodeWithTag("V4DeviceSurface",useUnmergedTree=true).printToString()}
            .onSuccess{File(directory,"failure-device-semantics.txt").writeText(it)}
        runCatching{device()}.onSuccess{state->File(directory,"failure-device-state.txt").writeText("phase=${state.phase}\npage=${state.page}\nrevision=${state.snapshot.revision}\nlock=${state.lockFlow.stage}\nmessage=${state.lockFlow.message}")}
    }
}
