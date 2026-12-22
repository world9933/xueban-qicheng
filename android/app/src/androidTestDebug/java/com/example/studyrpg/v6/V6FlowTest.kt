package com.example.studyrpg.v6

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.MainActivity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.core.model.*
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.*
import com.example.studyrpg.expedition.ui.ExactDemoNamespaceGuard
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.math.abs

/** Actual Activity smoke: no injected focus/rewards, no demo acceleration, and exact namespace restoration. */
@RunWith(AndroidJUnit4::class)
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class V6FlowTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val profile="expedition-simulator"
    private val directory get()=File(context.filesDir,"device-$profile")
    private val evidence get()=File(context.getExternalFilesDir(null),"qa/v6-flow").also{it.mkdirs()}

    @Test fun defaultBaseTaskSyncRealMinuteRestReceiptAndBackgroundResume() {
        val guard=ExactDemoNamespaceGuard(context,profile)
        var scenario:ActivityScenario<MainActivity>?=null
        val title="V6真实专注验证-${UUID.randomUUID().toString().take(8)}"
        try {
            guard.prepare();scenario=launch();waitTag("V6BasePage")
            capture("01-default-base","V6BasePage")
            assertEquals(0L,read().snapshot.v5!!.study.totalEffectiveSeconds)
            compose.onNodeWithText("任务",useUnmergedTree=true).performClick();waitTag("task-workspace")
            compose.onNodeWithTag("task-workspace").performScrollToNode(hasText("添加任务"))
            compose.onNodeWithText("添加任务").performClick()
            compose.onNodeWithText("任务标题").performTextInput(title);Espresso.closeSoftKeyboard()
            compose.onNodeWithTag("task-lock-required").performScrollTo().assertIsOn().performClick()
            compose.onNodeWithTag("task-planned-minutes").performScrollTo().performTextReplacement("1")
            Espresso.closeSoftKeyboard()
            compose.onNodeWithText("航行目标：",substring=true).performScrollTo().performClick()
            compose.onNodeWithText("航标校准 · 25分钟").performClick()
            compose.onNodeWithText("保存任务").performClick()
            waitDevice{it.taskQueue.any{t->t.title==title}}
            val task=read().taskQueue.single{it.title==title}
            assertEquals(1,task.plannedMinutes);assertEquals("beacon_calibration",task.voyageGoalId);assertFalse(task.lockRequired)
            compose.onNodeWithText("设备",useUnmergedTree=true).performClick();waitTag("V4OpenDevice")
            compose.onNode(isToggleable()).performScrollTo().performClick()
            waitDevice{it.lowMotion}
            compose.onNodeWithTag("V4OpenDevice").performScrollTo().performClick();waitTag("V4DeviceSurface")
            compose.onNodeWithTag("V4HardwarePreviewToggle").performClick()
            compose.onNodeWithTag("V4DeviceTab-STUDY").performClick()
            clickInside(hasText(title));waitDevice{it.selectedOccurrenceId==task.occurrenceId && it.plannedSeconds==60L}
            val startedAt=SystemClock.elapsedRealtime()
            clickInside(hasTestTag("expedition-start-focus"));waitDevice{it.phase==DeviceSessionPhase.FOCUSING}
            compose.onNodeWithTag("V4DeviceTab-EXPLORE").performClick();waitTag("V6AutoVoyage")
            compose.onNodeWithText("暂停",useUnmergedTree=true).assertIsDisplayed()
            compose.onNodeWithText("结束本段",useUnmergedTree=true).assertIsDisplayed()
            compose.onNodeWithText("应急取机",useUnmergedTree=true).assertIsDisplayed()
            capture("02-low-motion-auto-voyage")
            scenario.moveToState(Lifecycle.State.CREATED)
            SystemClock.sleep(500)
            scenario.moveToState(Lifecycle.State.RESUMED);waitTag("V6AutoVoyage")
            compose.onNodeWithTag("V4DeviceTab-STUDY").performClick()
            clickInside(hasTestTag("V5EndStudy"));waitTag("V6InlineConfirmation")
            val hardwareBounds=compose.onNodeWithTag("V4DeviceSurface").fetchSemanticsNode().boundsInRoot
            val confirmationBounds=compose.onNodeWithTag("V6InlineConfirmation").fetchSemanticsNode().boundsInRoot
            assertTrue(hardwareBounds.left<=confirmationBounds.left && hardwareBounds.top<=confirmationBounds.top &&
                hardwareBounds.right>=confirmationBounds.right && hardwareBounds.bottom>=confirmationBounds.bottom)
            capture("02b-hardware-inline-confirmation")
            // Let the real deadline win while a confirmation is visible. It must yield to REST automatically.
            compose.waitUntil(85_000){read().phase==DeviceSessionPhase.REST}
            compose.onNodeWithTag("V6InlineConfirmation").assertDoesNotExist()
            val wallMillis=SystemClock.elapsedRealtime()-startedAt
            val ended=read()
            assertEquals(profile,ended.snapshot.profile)
            assertFalse(ended.sensorCapabilities.simulated)
            assertEquals(0L,ended.constructionDemoOffsetMillis)
            assertNotEquals("SIMULATED",ended.session!!.verificationSource)
            assertTrue("This test must wait a real minute",wallMillis>=59_500)
            assertEquals(60L,ended.session!!.effectiveSeconds);assertEquals(60L,ended.session!!.segments.sumOf{it.effectiveSeconds})
            assertEquals(SessionEndReason.TARGET_REACHED,ended.session!!.endReason)
            assertEquals(120L,ended.snapshot.v5!!.energy.balanceUnits)
            assertEquals(60L,ended.snapshot.v6!!.universe.totalRealSeconds)
            assertEquals(60L,ended.snapshot.v6!!.goals["beacon_calibration"])
            assertEquals(0L,ended.session!!.verifiedLockSeconds)
            assertEquals(1,ended.receipts.size)
            clickInside(hasTestTag("V4CompleteStudyTask"))
            waitDevice{it.taskCompletions.singleOrNull()?.status==TaskCompletionStatus.APPLIED}
            val checked=read()
            assertEquals(ended.snapshot.v5,checked.snapshot.v5)
            assertEquals(ended.snapshot.v6!!.universe,checked.snapshot.v6!!.universe)
            assertEquals("COMPLETED",runBlocking{StudyDatabase.open(context,profile).dao().occurrence(task.occurrenceId)!!.status})
            capture("03-rest-receipt")
            scenario.recreate();waitTag("V4DeviceSurface")
            assertEquals(ended.receipts,read().receipts)
            assertEquals(120L,read().snapshot.v5!!.energy.balanceUnits)
            File(evidence,"real-minute-wall-millis.txt").writeText("elapsedRealtimeMillis=$wallMillis\nNo demo advance or direct credit was used.\n")
            saveState("real-minute-final")
        } finally { scenario?.close();InstrumentationRegistry.getInstrumentation().waitForIdleSync();guard.restore() }
    }

    @Test fun freePrologueCanBeDrivenAndReturnedInside800By480() {
        val guard=ExactDemoNamespaceGuard(context,profile)
        var scenario:ActivityScenario<MainActivity>?=null
        try {
            guard.prepare();scenario=launch();waitTag("V6BasePage")
            openTerminal()
            compose.onNodeWithTag("V4HardwarePreviewToggle").performClick()
            compose.onNodeWithTag("V4DeviceTab-EXPLORE").performClick();waitTag("V6Terminal")
            compose.onNodeWithTag("V6Route-prologue").performClick()
            compose.onNodeWithTag("V6PrepareDeparture").performScrollTo().performClick()
            compose.onNodeWithTag("V6ConfirmDeparture").performScrollTo().performClick();waitTag("V6AdventureScreen")
            val voyageId=read().snapshot.v6!!.voyage!!.id
            val before=read().snapshot.v5!!.energy.balanceUnits
            assertEquals(0L,before)
            compose.onNodeWithTag("V6ChooseRoute0").assertIsDisplayed().performClick()
            waitDevice{it.snapshot.v6?.voyage?.phase==V6VoyagePhase.DRIVING}
            val beforeKey=read().snapshot
            compose.onNodeWithTag("V6AdventureScreen").performKeyInput{pressKey(Key.DirectionRight)}
            waitDevice{it.snapshot.v6!!.voyage!!.x>beforeKey.v6!!.voyage!!.x}
            assertEquals(beforeKey.scene,read().snapshot.scene)
            compose.onNodeWithTag("V6AdventureScreen").performKeyInput{pressKey(Key.ButtonB)}
            waitDevice{it.snapshot.v6!!.voyage!!.phase==V6VoyagePhase.PAUSED}
            compose.onNodeWithTag("V6AdventureScreen").performKeyInput{pressKey(Key.ButtonA)}
            waitDevice{it.snapshot.v6!!.voyage!!.phase==V6VoyagePhase.DRIVING}
            listOf("V6MoveUp","V6MoveDown","V6MoveLeft","V6MoveRight","V6Scan","V6Interact","V6Dock","V6VoyagePause").forEach{
                compose.onNodeWithTag(it).assertIsDisplayed()
            }
            val screen=compose.onNodeWithTag("V6AdventureScreen").fetchSemanticsNode().boundsInRoot
            assertEquals(800f/480f,screen.width/screen.height,.025f)
            capture("04-prologue-800x480")
            compose.onNodeWithTag("V6VoyagePause").performClick();waitTag("V6Resume")
            scenario.onActivity{it.requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE}
            waitOrientation(scenario,Configuration.ORIENTATION_LANDSCAPE);waitTag("V6Resume")
            assertEquals(voyageId,read().snapshot.v6!!.voyage!!.id)
            compose.onNodeWithTag("V6Resume").assertIsDisplayed()
            capture("04b-paused-landscape-restored")
            scenario.onActivity{it.requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}
            waitOrientation(scenario,Configuration.ORIENTATION_PORTRAIT);waitTag("V6Resume")
            scenario.recreate();waitTag("V6Resume")
            assertEquals(voyageId,read().snapshot.v6!!.voyage!!.id)
            assertEquals(before,read().snapshot.v5!!.energy.balanceUnits)
            compose.onNodeWithTag("V6Resume").performClick()
            waitDevice{it.snapshot.v6?.voyage?.phase==V6VoyagePhase.DRIVING}
            var segmentsCompleted=0
            while(read().snapshot.v6!!.voyage!=null) {
                val currentVoyage=read().snapshot.v6!!.voyage!!
                if(currentVoyage.phase==V6VoyagePhase.ROUTE_SELECT) {
                    assertEquals(voyageId,currentVoyage.id)
                    assertEquals(before,read().snapshot.v5!!.energy.balanceUnits)
                    compose.onNodeWithTag("V6ChooseRoute0").performClick()
                    waitDevice{it.snapshot.v6?.voyage?.phase==V6VoyagePhase.DRIVING}
                }
                val segment=read().snapshot.v6!!.voyage!!.segment
                val objectives=V6AdventureEngine.objectives(read().snapshot.v6!!.voyage!!)
                for(objective in objectives) {
                    if(objective.id in read().snapshot.v6!!.voyage!!.completed)continue
                    driveNear(objective.x,objective.y,if(objective.kind==V6ObjectiveKind.SCAN)30 else 17)
                    compose.onNodeWithTag("V6Scan").performClick()
                    waitDevice{objective.id in it.snapshot.v6!!.voyage!!.scanned}
                    if(objective.kind==V6ObjectiveKind.SCAN)continue
                    compose.onNodeWithTag("V6Interact").performClick()
                    waitDevice{it.snapshot.v6!!.voyage!!.phase==V6VoyagePhase.EVENT || objective.id in it.snapshot.v6!!.voyage!!.completed}
                    var operationSteps=0
                    while(read().snapshot.v6!!.voyage!!.phase==V6VoyagePhase.EVENT) {
                        val panel=read().snapshot.v6!!.voyage!!
                        val index=if(panel.activeOperationId!=null)
                            V6AdventureEngine.operationSequence(panel,objective)[panel.work[objective.id]?:0] else 0
                        waitTag("V6EventOption$index")
                        capture("05-segment-$segment-${objective.id}-step-$operationSteps")
                        val prior=read().snapshot.revision
                        compose.onNodeWithTag("V6EventOption$index").performClick()
                        waitDevice{it.snapshot.revision>prior}
                        assertTrue("A maintenance panel must make bounded progress",++operationSteps<=4)
                    }
                    waitDevice{objective.id in it.snapshot.v6!!.voyage!!.completed}
                }
                driveNear(V6AdventureEngine.DOCK_X,V6AdventureEngine.DOCK_Y,17)
                capture("06-segment-$segment-ready-to-dock")
                compose.onNodeWithTag("V6Dock").performClick()
                waitDevice{it.snapshot.v6!!.voyage==null || it.snapshot.v6!!.voyage!!.segment>segment}
                assertTrue(++segmentsCompleted<=3)
            }
            assertEquals(2,segmentsCompleted)
            waitDevice{"prologue" in it.snapshot.v6!!.completedRoutes && it.snapshot.v6!!.voyage==null}
            val final=read().snapshot
            assertEquals(before,final.v5!!.energy.balanceUnits)
            assertEquals(0L,final.v5!!.study.totalEffectiveSeconds)
            assertTrue(voyageId in final.v6!!.settledVoyages)
            assertTrue(final.v6!!.displays.any{it.routeId=="prologue"})
            saveState("prologue-final")
            compose.onNodeWithTag("V4CloseDevice").performClick()
            compose.onNodeWithText("基地",useUnmergedTree=true).performClick();waitTag("V6BasePage")
            capture("07-base-after-prologue","V6BasePage")
        } finally { scenario?.close();InstrumentationRegistry.getInstrumentation().waitForIdleSync();guard.restore() }
    }

    @Test fun freshAuthorityRecoversFsyncedCheckpointWithoutOfflineCredit() {
        val isolated=File(context.cacheDir,"v6-recovery-${UUID.randomUUID()}")
        require(isolated.canonicalFile.parentFile==context.cacheDir.canonicalFile)
        try {
            val clock=ManualExpeditionClock()
            val content=context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use{ExpeditionContent.parse(it.readText())}
            val first=ExpeditionDevice(content,AtomicExpeditionStore(isolated),clock,profile,"test-controller")
            first.start(300,LockMode.UNLOCKED);clock.advance(65_000);first.poll()
            val original=first.durableState()
            val restartedClock=ManualExpeditionClock(0,clock.utc+3_600_000)
            val recovered=ExpeditionDevice(content,AtomicExpeditionStore(isolated),restartedClock,profile,"test-controller")
            assertEquals(DeviceSessionPhase.RECOVERY,recovered.state.phase)
            assertEquals(original.snapshot.v5!!.study,recovered.state.snapshot.v5!!.study)
            recovered.settleRecovery();recovered.end();recovered.rest()
            assertEquals(DeviceSessionPhase.REST,recovered.state.phase)
            assertEquals(65L,recovered.state.receipts.single().effectiveSeconds)
            assertEquals(130L,recovered.state.snapshot.v5!!.energy.balanceUnits)
            assertEquals(1,recovered.state.receipts.size)
            File(evidence,"fresh-authority-recovery.json").writeText(expeditionJson.encodeToString(recovered.durableState()))
        } finally { require(isolated.canonicalFile.parentFile==context.cacheDir.canonicalFile);isolated.deleteRecursively() }
    }

    /** Uses canonical obstacle geometry only to plan inputs. Every actual move is a rendered button click. */
    private fun driveNear(tx:Int,ty:Int,radius:Int) {
        var current=read().snapshot.v6!!.voyage!!
        data class Step(val x:Int,val y:Int,val path:List<Pair<Int,Int>>)
        val pending=ArrayDeque<Step>();pending.add(Step(current.x,current.y,emptyList()))
        val seen=mutableSetOf(current.x to current.y)
        var path:List<Pair<Int,Int>>?=null
        while(pending.isNotEmpty()) {
            val node=pending.removeFirst()
            if((node.x-tx)*(node.x-tx)+(node.y-ty)*(node.y-ty)<=radius*radius){path=node.path;break}
            for((dx,dy) in listOf(1 to 0,0 to 1,-1 to 0,0 to -1)) {
                val x=(node.x+dx*7).coerceIn(8,232);val y=(node.y+dy*7).coerceIn(8,132)
                if(V6AdventureEngine.canOccupy(current,x,y)&&seen.add(x to y))pending.add(Step(x,y,node.path+(dx to dy)))
            }
        }
        for((dx,dy) in requireNotNull(path){"No traversable route to $tx,$ty"}) {
            current=read().snapshot.v6!!.voyage!!
            val tag=when{dx>0->"V6MoveRight";dx<0->"V6MoveLeft";dy>0->"V6MoveDown";else->"V6MoveUp"}
            compose.onNodeWithTag(tag).performClick()
            waitDevice{it.snapshot.v6!!.voyage!!.steps>current.steps}
        }
    }
    private fun launch():ActivityScenario<MainActivity> = ActivityScenario.launch(Intent(context,MainActivity::class.java).putExtra("expeditionProfile",profile).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    private fun waitOrientation(scenario:ActivityScenario<MainActivity>,orientation:Int) {
        compose.waitUntil(20_000){var current=0;scenario.onActivity{current=it.resources.configuration.orientation};current==orientation}
    }
    /** Real held pointer input and wall time, with untouched frame data for later percentile analysis. */
    private fun shell(command:String):String=ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).bufferedReader().use{it.readText()}
    private fun openTerminal(){compose.onNodeWithText("设备",useUnmergedTree=true).performClick();waitTag("V4OpenDevice");compose.onNodeWithTag("V4OpenDevice").performScrollTo().performClick();waitTag("V4DeviceSurface")}
    private fun read()=requireNotNull(AtomicExpeditionStore(directory).read())
    private fun waitDevice(condition:(ExpeditionDeviceState)->Boolean){compose.waitUntil(20_000){runCatching{condition(read())}.getOrDefault(false)}}
    private fun waitTag(tag:String){compose.waitUntil(20_000){compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun clickInside(matcher:SemanticsMatcher){
        val item=compose.onNode(matcher and hasAnyAncestor(hasTestTag("V4DeviceSurface")))
        compose.waitUntil(15_000){
            if(runCatching{item.isDisplayed()}.getOrDefault(false))true else runCatching{compose.onAllNodes(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("V4DeviceSurface"))).onFirst().performScrollToNode(matcher);item.isDisplayed()}.getOrDefault(false)
        }
        item.performClick()
    }
    private fun capture(name:String,tag:String="V4DeviceSurface"){
        compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap().let{bitmap->File(evidence,"$name.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}}
    }
    private fun saveState(name:String){File(evidence,"$name.json").writeText(expeditionJson.encodeToString(read()))}
}
