package com.example.studyrpg.expedition.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.expedition.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * SYNTHETIC VISUAL FIXTURES ONLY. These states are never written to a profile or credited as growth.
 * Screenshots are rendered by the real Compose product components; no ADB or external vision calls.
 */
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class V6VisualTest {
    @get:Rule val compose=createComposeRule()
    private val artifactDir get()=File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
        "qa/v6-visual").also{it.mkdirs()}
    private val drivingControls=listOf("V6VoyageBack","V6VoyagePause","V6MoveUp","V6MoveLeft","V6MoveDown",
        "V6MoveRight","V6Scan","V6Interact","V6Tow","V6Dock")
    private val allModules=V6Content.modules.map{it.id}.toSet()
    private data class AdventureFixture(val state:V6VoyageState,val width:Float=800f,val height:Float=480f,val fontScale:Float=1f)

    @Test fun physicalArrowAndGamepadKeysReachAdventureSemanticReducer() {
        val initial=V6AdventureEngine.start("synthetic-keyboard","ch1",0).copy(phase=V6VoyagePhase.DRIVING)
        val fixture=mutableStateOf(AdventureFixture(initial))
        val received=mutableListOf<V6AdventureInput>()
        mountAdventure(fixture) { input->
            received.add(input)
            fixture.value=fixture.value.copy(state=V6AdventureEngine.apply(fixture.value.state,input))
        }
        compose.onNodeWithTag("V6AdventureScreen").assertIsFocused()
        compose.onNodeWithTag("V6AdventureScreen").performKeyInput { keyDown(Key.DirectionRight);keyUp(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(initial.x+7,fixture.value.state.x);assertEquals(V6AdventureInput.Move(1,0),received.last()) }
        compose.onNodeWithTag("V6AdventureScreen").performKeyInput { keyDown(Key.ButtonB);keyUp(Key.ButtonB) }
        compose.runOnIdle { assertEquals(V6VoyagePhase.PAUSED,fixture.value.state.phase);assertEquals(V6AdventureInput.Pause,received.last()) }
        compose.onNodeWithTag("V6AdventureScreen").performKeyInput { keyDown(Key.ButtonA);keyUp(Key.ButtonA) }
        compose.runOnIdle { assertEquals(V6VoyagePhase.DRIVING,fixture.value.state.phase);assertEquals(V6AdventureInput.Resume,received.last()) }
        compose.onNodeWithTag("V6AdventureScreen").performKeyInput { keyDown(Key.ButtonStart);keyUp(Key.ButtonStart) }
        compose.runOnIdle { assertEquals(V6VoyagePhase.PAUSED,fixture.value.state.phase) }
        compose.onNodeWithTag("V6AdventureScreen").performKeyInput { keyDown(Key.DirectionCenter);keyUp(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(V6VoyagePhase.DRIVING,fixture.value.state.phase) }
        saveAndCheck("hardware-keyboard-and-gamepad","V6AdventureScreen",800f,480f,drivingControls,
            "Synthetic inner-screen keyboard test using injected Android key events. Parent device-shell pass-through is covered separately by V6FlowTest.")
        File(artifactDir,"hardware-key-inputs.json").writeText(JSONObject().put("syntheticVisualFixture",true)
            .put("coverage","inner adventure screen only").put("inputs",JSONArray(received.map{it.javaClass.simpleName}))
            .put("finalX",fixture.value.state.x).put("finalPhase",fixture.value.state.phase.name).toString(2))
    }

    @Test fun hardwareDrivingStoryMaintenancePauseAndRouteChoiceStayInsideLogicalScreen() {
        val driving=V6AdventureEngine.start("synthetic-v6-visual","ch1",6,allModules,setOf("yaya","maoding","qiqi"),3)
            .copy(phase=V6VoyagePhase.DRIVING,x=110,y=90,scanned=setOf("signal","entry_chart","entry_service"))
        val fixture=mutableStateOf(AdventureFixture(driving))
        mountAdventure(fixture)
        saveAndCheck("hardware-driving-800x480","V6AdventureScreen",800f,480f,drivingControls,
            "Synthetic equipped driving fixture; no real voyage was created or charged.")

        val story=driving.copy(segment=1,phase=V6VoyagePhase.EVENT,activeEventId="relic_1",activeObjectiveId="archive")
        compose.runOnIdle{fixture.value=AdventureFixture(story)}
        saveAndCheck("hardware-story-event-800x480","V6AdventureScreen",800f,480f,
            listOf("V6VoyageBack","V6VoyagePause","V6EventOption0","V6EventOption1","V6EventOption2"),
            "Synthetic original story panel with decoder option available.")

        val maintenance=driving.copy(phase=V6VoyagePhase.EVENT,activeEventId=null,activeObjectiveId="entry_service",
            activeOperationId="entry_service",work=mapOf("entry_service" to 1))
        compose.runOnIdle{fixture.value=AdventureFixture(maintenance)}
        compose.onNodeWithText("设施操作 / 现场记录").assertIsDisplayed()
        saveAndCheck("hardware-maintenance-800x480","V6AdventureScreen",800f,480f,
            listOf("V6VoyageBack","V6VoyagePause","V6EventOption0","V6EventOption1","V6EventOption2"),
            "Synthetic partially completed maintenance operation; protects retry and recovery presentation.")

        compose.runOnIdle{fixture.value=AdventureFixture(driving.copy(phase=V6VoyagePhase.PAUSED))}
        saveAndCheck("hardware-pause-800x480","V6AdventureScreen",800f,480f,
            listOf("V6Resume","V6Abandon"),"Synthetic pause overlay. No abandon command is issued.")
        compose.runOnIdle{fixture.value=AdventureFixture(driving.copy(phase=V6VoyagePhase.ROUTE_SELECT))}
        saveAndCheck("hardware-route-choice-800x480","V6AdventureScreen",800f,480f,
            listOf("V6VoyageBack","V6VoyagePause","V6ChooseRoute0","V6ChooseRoute1","V6ChooseRoute2"),
            "Synthetic route selection before a driving segment.")
    }

    @Test fun largeFontKeepsWholeAdventureTextReadable() {
        val driving=V6AdventureEngine.start("synthetic-small-window","ch1",0).copy(phase=V6VoyagePhase.DRIVING)
        val fixture=mutableStateOf(AdventureFixture(driving,fontScale=2f))
        mountAdventure(fixture)
        saveAndCheck("font-2x-driving","V6AdventureScreen",800f,480f,drivingControls,
            "Synthetic fontScale=2 presentation; all critical controls must remain inside the hardware screen.")
        assertButtonTextFits(listOf("扫描","交互 / A","停靠接续","返回 / B"),"font-2x-critical-labels")

        assertAllAdventureTextFits("font-2x-all-driving-text")
        compose.runOnIdle { fixture.value=AdventureFixture(driving.copy(segment=1,phase=V6VoyagePhase.EVENT,
            activeEventId="relic_1",activeObjectiveId="archive"),fontScale=2f) }
        saveAndCheck("font-2x-story-event","V6AdventureScreen",800f,480f,
            listOf("V6EventOption0","V6EventOption1"),"Synthetic fontScale 2 story, including complete body text.")
        assertAllAdventureTextFits("font-2x-all-story-text")
    }

    @Test fun shortHardwareShellContainsWholeLogicalScreen() {
        val driving=V6AdventureEngine.start("synthetic-short-window","ch1",0).copy(phase=V6VoyagePhase.DRIVING)
        val fixture=mutableStateOf(AdventureFixture(driving,width=800f,height=350f))
        mountAdventure(fixture)
        val screen=compose.onNodeWithTag("V6AdventureScreen").fetchSemanticsNode().boundsInRoot
        val host=compose.onNodeWithTag("V6VisualHost").fetchSemanticsNode().boundsInRoot
        assertEquals("Letterbox horizontal center",host.center.x,screen.center.x,1.5f)
        assertEquals("Letterbox vertical center",host.center.y,screen.center.y,1.5f)
        assertTrue("Short shell must contain the entire logical screen",contains(host,screen))
        saveAndCheck("short-shell-800x350-driving","V6AdventureScreen",800f,480f,drivingControls,
            "Synthetic 800x350 content region inside hardware shell; 800x480 world must letterbox, not crop.")
    }

    @Test fun narrowWindowKeepsEssentialControlsReachable() {
        val driving=V6AdventureEngine.start("synthetic-narrow-window","ch1",0).copy(phase=V6VoyagePhase.DRIVING)
        val fixture=mutableStateOf(AdventureFixture(driving,width=320f,height=480f))
        mountAdventure(fixture)
        saveAndCheck("narrow-320-driving","V6AdventureScreen",800f,480f,drivingControls,
            "Synthetic 320 dp host, full 800x480 logical screen scaled uniformly; physical and logical sizes reported separately.")
    }

    @Test fun hullsDirectionsModulesCompanionsAndTowedCargoChangeActualScenePixels() {
        val start=V6AdventureEngine.start("synthetic-ship-models","ch2",2).copy(phase=V6VoyagePhase.DRIVING,
            x=120,y=80,towingId="cargo",scanned=setOf("cargo","entry_chart","entry_service"))
        val fixture=mutableStateOf(AdventureFixture(start))
        mountAdventure(fixture)
        val hullImages=mutableListOf<ImageBitmap>()
        (1..3).forEach { hull ->
            (0..3).forEach { direction ->
                compose.runOnIdle { fixture.value=AdventureFixture(start.copy(hullLevel=hull,heading=direction)) }
                val shot=saveAndCheck("ship-hull-$hull-direction-$direction","V6AdventureScreen",800f,480f,drivingControls,
                    "Synthetic hull and direction fixture with a towed cargo. Does not represent owned progression.")
                if(direction==0)hullImages.add(shot)
            }
        }
        assertTrue("Hull 2 must change visible ship geometry",pixelChanges(hullImages[0],hullImages[1])>10)
        assertTrue("Hull 3 must change visible ship geometry",pixelChanges(hullImages[1],hullImages[2])>10)
        compose.runOnIdle { fixture.value=AdventureFixture(start.copy(hullLevel=3,heading=0,modules=allModules,companions=setOf("yaya","maoding","qiqi"))) }
        val equipped=saveAndCheck("ship-all-modules-and-companions","V6AdventureScreen",800f,480f,drivingControls,
            "Synthetic all-module and three-companion fixture; compared with the same unmodified hull.")
        assertTrue("Actual module attachments and companions must change rendered pixels",pixelChanges(hullImages[2],equipped)>30)
    }

    @Test fun baseInitialAndTwelveBlockMatureFixturesHaveVisibleFacilitiesAndThreeHulls() {
        val initial=ExpeditionSnapshot("synthetic-base","visual-device","visual-controller","synthetic-visual-fixture",v6=V6State())
        val fixture=mutableStateOf(initial)
        compose.setContent {
            MaterialTheme(colorScheme=darkColorScheme()) {
                BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF071422))) {
                    val renderDensity=minOf(1f,constraints.maxWidth/800f,constraints.maxHeight/650f)
                    CompositionLocalProvider(LocalDensity provides Density(renderDensity,1f)) {
                        Box(Modifier.width(800.dp).testTag("V6VisualBaseHost")) { V6BaseScene(fixture.value){} }
                    }
                }
            }
        }
        compose.onNode(hasContentDescription("4个区块",substring=true)).assertExists()
        val before=saveAndCheck("base-initial-four-blocks","V6BaseScene",1000f,760f,emptyList(),
            "Synthetic initial base fixture. No focus or voyage rewards were applied.",checkAspect=false)
        val constructionImages=mutableListOf<ImageBitmap>()
        val now=System.currentTimeMillis()
        val duration=100_000_000L
        listOf("foundation" to 0L,"frame" to 30_000_000L,"shell" to 60_000_000L,"operating" to 100_000_000L)
            .forEach { (stage,elapsed)->
                val completed=stage=="operating"
                val job=V6BaseJob("synthetic-workshop-$stage","workshop",1,now-elapsed,duration,completed=completed)
                compose.runOnIdle {
                    fixture.value=initial.copy(v6=initial.v6!!.copy(buildings=mapOf("habitat" to 1,"workshop" to if(completed)1 else 0),jobs=listOf(job)))
                }
                constructionImages.add(saveAndCheck("base-workshop-construction-$stage","V6BaseScene",1000f,760f,emptyList(),
                    "Synthetic same-workshop construction stage $stage. Fixture timestamps select visible stage only; no build payment or earned progression occurs.",checkAspect=false))
            }
        constructionImages.zipWithNext().forEachIndexed { index,(a,b)->
            assertTrue("Workshop construction stage ${index+1} must change actual geometry",pixelChanges(a,b)>10)
        }
        val mature=initial.copy(v6=V6State(completedRoutes=(1..6).map{"ch$it"}.toSet()+setOf("prologue","side5","side6"),
            buildings=V6Rules.buildingNames.keys.associateWith{3},hullLevel=1,
            universe=V6UniverseState(arrayLevel=5),ownedModules=allModules,installedModules=allModules,
            companions=setOf("yaya","maoding","qiqi")))
        val hulls=mutableListOf<ImageBitmap>()
        (1..3).forEach { hull->
            compose.runOnIdle{fixture.value=mature.copy(v6=mature.v6!!.copy(hullLevel=hull))}
            compose.onNode(hasContentDescription("12个区块",substring=true)).assertExists()
            compose.onNode(hasContentDescription("3位伙伴",substring=true)).assertExists()
            hulls.add(saveAndCheck("base-twelve-blocks-hull-$hull","V6BaseScene",1000f,760f,emptyList(),
                "Synthetic fully built base, array level 6, all six modules, three companions. NOT evidence of earned growth.",checkAspect=false))
        }
        assertTrue("Twelve-block expansion must draw facilities, not only change counters",pixelChanges(before,hulls[0])>500)
        assertTrue("Parked hull 2 must change actual geometry",pixelChanges(hulls[0],hulls[1])>10)
        assertTrue("Parked hull 3 must change actual geometry",pixelChanges(hulls[1],hulls[2])>10)
    }

    @Test fun tenYearUniverseFixtureRendersAndBrowsesEarnedSystems() {
        val universe=tenYearFixture()
        val began=System.nanoTime()
        compose.setContent {
            MaterialTheme(colorScheme=darkColorScheme()) {
                BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF071422))) {
                    val renderDensity=minOf(1f,constraints.maxWidth/540f,constraints.maxHeight/1000f)
                    CompositionLocalProvider(LocalDensity provides Density(renderDensity,1f)) {
                        Box(Modifier.size(540.dp,1000.dp)) {
                            // Match the product Surface's light content color; MaterialTheme alone leaves Box content black.
                            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                                V6StarChartPage(universe,true,{},{})
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("V6UniverseCanvas").assertIsDisplayed()
        val firstRenderMillis=(System.nanoTime()-began)/1_000_000L
        saveAndCheck("universe-ten-years-system","V6StarChartPage",540f,1000f,emptyList(),
            "Synthetic 3650 days x 90 minutes at array level 6, ${universe.contributions.size} sources. First idle render ${firstRenderMillis}ms. Not a real ten-year profile.",checkAspect=false)
        compose.onNodeWithTag("V6ChartSwitch").performClick()
        compose.onNodeWithTag("V6ChooseOverview").performClick()
        compose.onNodeWithTag("V6ChartRegion").assertTextEquals("群星总览")
        saveAndCheck("universe-ten-years-overview","V6StarChartPage",540f,1000f,emptyList(),
            "Synthetic earned-system overview; stable positions across galaxies, no intermediate pages.",checkAspect=false)
        compose.onNodeWithTag("V6ChartLocate").performClick()
        compose.onNodeWithTag("V6ChartRegion").assertTextEquals(V6ChartNavigation.current(universe).name)
        saveAndCheck("universe-ten-years-latest-system","V6StarChartPage",540f,1000f,emptyList(),
            "Synthetic locate-most-recent interaction across the generated ten-year universe.",checkAspect=false)
        compose.onNodeWithTag("V6UniverseCanvas").performTouchInput {
            pinch(center-Offset(40f,0f),center+Offset(40f,0f),center-Offset(85f,0f),center+Offset(85f,0f),300)
        }
        saveAndCheck("universe-ten-years-zoomed","V6StarChartPage",540f,1000f,emptyList(),
            "Actual two-pointer zoom on the synthetic ten-year system.",checkAspect=false)
        val latestPlanet=V6Universe.planet(universe,universe.completedPlanets-1)
        val source=V6Universe.sources(universe,latestPlanet).last().contribution
        val sourceStarted=System.nanoTime()
        compose.onNodeWithTag("V6ChartMore").performClick()
        compose.onNodeWithTag("V6ChartDirectory").performClick()
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("V6ChartSheet"))).performScrollToNode(hasTestTag("V6Body-${latestPlanet.id}"))
        compose.onNodeWithTag("V6Body-${latestPlanet.id}").performClick()
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("V6ChartSheet"))).performScrollToNode(hasText(source.source.taskTitle))
        compose.onNodeWithText(source.source.taskTitle).performScrollTo()
        compose.waitForIdle()
        compose.onNodeWithText(source.source.taskTitle).assertIsDisplayed()
        compose.onNodeWithTag("V6ChartSheet").captureToImage().asAndroidBitmap().let { bitmap ->
            File(artifactDir,"universe-ten-year-source-ui.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        }
        val sourceMillis=(System.nanoTime()-sourceStarted)/1_000_000L
        File(artifactDir,"universe-ten-year-source-ui.json").writeText(JSONObject().put("syntheticVisualFixture",true)
            .put("bodyId",latestPlanet.id).put("sourceId",source.id).put("taskTitle",source.source.taskTitle)
            .put("date",source.localDate).put("actualUiQueryMillis",sourceMillis).toString(2))
        File(artifactDir,"universe-ten-year-metadata.json").writeText(JSONObject()
            .put("syntheticVisualFixture",true).put("claimedAsRealGrowth",false).put("days",3650)
            .put("dailyRealMinutes",90).put("sources",universe.contributions.size).put("realSeconds",universe.totalRealSeconds)
            .put("planets",universe.completedPlanets).put("asteroids",universe.completedAsteroids)
            .put("firstRenderToIdleMillis",firstRenderMillis).put("timingScope","Compose test host on current emulator; not physical-device FPS")
            .toString(2))
    }

    private fun mountAdventure(fixture:MutableState<AdventureFixture>,onInput:(V6AdventureInput)->Unit={}) {
        compose.setContent {
            MaterialTheme(colorScheme=darkColorScheme()) {
                BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF071422))) {
                    // An emulator narrower than 800 physical pixels still gets the full logical canvas.
                    val renderDensity=minOf(1f,constraints.maxWidth/800f,constraints.maxHeight/520f)
                    CompositionLocalProvider(LocalDensity provides Density(renderDensity,fixture.value.fontScale)) {
                        Box(Modifier.size(fixture.value.width.dp,fixture.value.height.dp).testTag("V6VisualHost"),
                            contentAlignment=Alignment.Center) {
                            V6AdventureScreen(fixture.value.state,onInput,lowMotion=true)
                        }
                    }
                }
            }
        }
    }

    private fun saveAndCheck(name:String,tag:String,logicalWidth:Float,logicalHeight:Float,controls:List<String>,notes:String,
        checkAspect:Boolean=true):ImageBitmap {
        compose.waitForIdle()
        val node=compose.onNodeWithTag(tag).assertIsDisplayed()
        val screen=node.fetchSemanticsNode().boundsInRoot
        val controlsJson=JSONArray()
        val failures=mutableListOf<String>()
        controls.forEach { id->
            val button=compose.onNodeWithTag(id).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val logicalW=button.width/screen.width*logicalWidth
            val logicalH=button.height/screen.height*logicalHeight
            val inside=contains(screen,button)
            val largeEnough=logicalW>=47.5f&&logicalH>=47.5f
            controlsJson.put(JSONObject().put("tag",id).put("physicalBounds",bounds(button)).put("insideScreen",inside)
                .put("logicalWidth",logicalW.toDouble()).put("logicalHeight",logicalH.toDouble()).put("atLeast48LogicalPixels",largeEnough))
            if(!inside)failures.add("$id extends beyond screen")
            if(!largeEnough)failures.add("$id is $logicalW x $logicalH logical pixels")
        }
        if(checkAspect&&kotlin.math.abs(screen.width/screen.height-logicalWidth/logicalHeight)>.012f)failures.add("Screen aspect ratio changed")
        val image=node.captureToImage()
        val file=File(artifactDir,"$name.png")
        file.outputStream().use{image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
        val sha=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString(""){"%02x".format(it)}
        File(artifactDir,"$name.json").writeText(JSONObject().put("syntheticVisualFixture",true).put("claimedAsRealGrowth",false)
            .put("fixture",name).put("notes",notes).put("logicalWidth",logicalWidth.toDouble()).put("logicalHeight",logicalHeight.toDouble())
            .put("imageWidthPixels",image.width).put("imageHeightPixels",image.height).put("screenBounds",bounds(screen))
            .put("controls",controlsJson).put("geometryFailures",JSONArray(failures)).put("pngSha256",sha).toString(2))
        assertTrue("$name geometry: ${failures.joinToString()}",failures.isEmpty())
        return image
    }
    private fun assertAllAdventureTextFits(name:String) {
        val results=JSONArray()
        val nodes=compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),useUnmergedTree=true)
        val count=nodes.fetchSemanticsNodes().size
        assertTrue("Actual rendered text must be inspected",count>5)
        var failures=0
        repeat(count) { index ->
            val layouts=mutableListOf<TextLayoutResult>()
            nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(layouts)}
            layouts.forEach { layout ->
                results.put(JSONObject().put("text",layout.layoutInput.text.text).put("overflow",layout.hasVisualOverflow))
                if(layout.hasVisualOverflow)failures++
            }
        }
        File(artifactDir,"$name.json").writeText(results.toString(2))
        assertEquals("No heading, goal, story or action text may be clipped at fontScale 2",0,failures)
    }
    private fun assertButtonTextFits(labels:List<String>,name:String) {
        val results=JSONArray()
        val failures=mutableListOf<String>()
        labels.forEach { label->
            val layouts=mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label,useUnmergedTree=true).performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(layouts)}
            val overflow=layouts.any{it.hasVisualOverflow}
            results.put(JSONObject().put("label",label).put("hasVisualOverflow",overflow).put("layouts",layouts.size).put("details",JSONArray(layouts.map{JSONObject().put("size",it.size.toString()).put("constraints",it.layoutInput.constraints.toString()).put("style",it.layoutInput.style.toString()).put("paragraphWidth",it.multiParagraph.width.toDouble()).put("paragraphHeight",it.multiParagraph.height.toDouble()).put("exceededLines",it.multiParagraph.didExceedMaxLines)})))
            if(overflow)failures.add(label)
        }
        File(artifactDir,"$name.json").writeText(JSONObject().put("syntheticVisualFixture",true).put("fontScale",2)
            .put("labels",results).put("clippedCriticalLabels",JSONArray(failures)).toString(2))
        assertTrue("Critical labels must fit at fontScale 2: $failures",failures.isEmpty())
    }
    private fun contains(outer:Rect,inner:Rect)=inner.left>=outer.left-1.5f&&inner.top>=outer.top-1.5f&&
        inner.right<=outer.right+1.5f&&inner.bottom<=outer.bottom+1.5f
    private fun bounds(r:Rect)=JSONObject().put("left",r.left.toDouble()).put("top",r.top.toDouble())
        .put("right",r.right.toDouble()).put("bottom",r.bottom.toDouble())
    private fun pixelChanges(a:ImageBitmap,b:ImageBitmap):Int {
        assertEquals(a.width,b.width);assertEquals(a.height,b.height)
        val x=a.toPixelMap();val y=b.toPixelMap();var count=0
        for(row in 0 until a.height step 2)for(column in 0 until a.width step 2)if(x[column,row]!=y[column,row])count++
        return count
    }
    private fun tenYearFixture():V6UniverseState {
        val begin=LocalDate.of(2016,9,13)
        val seconds=90L*60
        val units=seconds*12
        val contributions=(0 until 3650).map { day->
            val date=begin.plusDays(day.toLong())
            val started=date.atTime(9,0).toInstant(ZoneOffset.ofHours(8)).toEpochMilli()
            V6SurveyContribution("synthetic-contribution-$day",FocusSource("synthetic-session-$day","synthetic-task-${day%7}",
                "视觉样例任务 ${day%7+1}"),day*units,(day+1)*units,seconds,5,date.toString(),started,started+seconds*1000)
        }
        return V6UniverseState(seed=6002026,totalRealSeconds=3650L*seconds,surveyUnits=3650L*units,arrayLevel=5,contributions=contributions)
    }
}
