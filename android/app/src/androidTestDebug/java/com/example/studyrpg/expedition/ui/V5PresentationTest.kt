package com.example.studyrpg.expedition.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.expeditionJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Art contact sheets use explicit fixtures. Production scene projection remains canonical-state only. */
class V5PresentationTest {
    @get:Rule val compose=createComposeRule()
    private val directory get()=File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"v5-ui-evidence").also{it.mkdirs()}

    @Test fun fourCompleteSceneMothersShareTheirAnchorsAndChangeRealScenePixels(){
        val model=mutableStateOf(v5SceneMother(0));var selected:String?=null
        compose.setContent{MaterialTheme{V5MicroBaseScene(model.value,Modifier.width(600.dp),lowMotion=true,onBuilding={selected=it})}}
        var previous:ImageBitmap?=null
        repeat(4){index->
            compose.runOnIdle{model.value=v5SceneMother(index)}
            val image=compose.onNodeWithTag("V5MicroBaseScene").captureToImage()
            previous?.let{assertTrue("Mother $index must change the actual coordinated scene",pixelDifference(it,image)>.002)}
            save(image,"mother-$index.png");previous=image
            compose.onNodeWithTag("V5Building-companions").assertExists().performClick()
            compose.runOnIdle{assertEquals("companions",selected)}
            compose.onNodeWithTag("V5Building-workshop").assertExists().performClick()
            compose.runOnIdle{assertEquals("workshop",selected)}
        }
    }

    @Test fun constructionHasFourVisibleStagesThenRunsAndUpgradesPreserveOriginalBuilding(){
        val base=ExpeditionSnapshot("ui","device","controller","expedition-demo",scene=ExpeditionScene.BASE,v5=V5State(unlockedBuilds=setOf("workshop")))
        val model=mutableStateOf(v5SceneModel(base,"workshop",null))
        compose.setContent{MaterialTheme{V5MicroBaseScene(model.value,Modifier.width(600.dp),lowMotion=true)}}
        val before=compose.onNodeWithTag("V5MicroBaseScene").captureToImage();save(before,"workshop-projection.png")
        var previous=before
        listOf(0L,75_000L,150_000L,225_000L).forEachIndexed{index,elapsed->
            val job=BuildJob("actual-job","workshop",1,300_000,0,300_000,elapsed,elapsedMillis=elapsed)
            val state=base.copy(v5=base.v5!!.copy(buildJobs=listOf(job)))
            compose.runOnIdle{model.value=v5SceneModel(state,"workshop",null)}
            val image=compose.onNodeWithTag("V5MicroBaseScene").captureToImage()
            assertTrue("Stage $index needs a visible facility change",pixelDifference(previous,image)>.0003)
            save(image,"workshop-construction-$index.png");previous=image
        }
        val operated=base.copy(v5=base.v5!!.copy(buildings=mapOf("workshop" to 1)))
        compose.runOnIdle{model.value=v5SceneModel(operated,"workshop",null)}
        val finished=compose.onNodeWithTag("V5MicroBaseScene").captureToImage()
        assertTrue(pixelDifference(previous,finished)>.0003);save(finished,"workshop-running.png")
        val upgraded=operated.copy(v5=operated.v5!!.copy(buildJobs=listOf(BuildJob("upgrade","workshop",2,1_800_000,0,1_800_000,0))))
        val projection=v5SceneModel(upgraded,"workshop",null)
        assertEquals(1,projection.buildings.single{it.id=="workshop"}.operatingLevel)
        compose.runOnIdle{model.value=projection}
        save(compose.onNodeWithTag("V5MicroBaseScene").captureToImage(),"workshop-upgrade-retains-level1.png")
    }

    @Test fun canonicalStateControlsFacilitiesAndPlantsPartnersAndCosmeticsStayVisible(){
        val base=ExpeditionSnapshot("ui","device","controller","expedition-demo",scene=ExpeditionScene.BASE,
            milestones=setOf("POWER","TRACKS","ANTENNA"),v5=V5State())
        val plain=v5SceneModel(base,null,null)
        assertTrue("Vehicle ability must not fabricate a constructed facility",plain.buildings.all{it.stage==V5BuildingStage.RUIN})
        assertTrue(plain.companions.isEmpty())
        val model=mutableStateOf(plain)
        compose.setContent{MaterialTheme{V5MicroBaseScene(model.value,Modifier.width(600.dp),lowMotion=true)}}
        val before=compose.onNodeWithTag("V5MicroBaseScene").captureToImage()
        val grown=base.copy(ownedEquipment=setOf(Equipment.NAMEPLATE),base=BaseState(
            plantSlots=listOf(PlantSlot(0,"glow_moss",0,1800)),
            equippedCosmetics=mapOf("vehicle" to "vehicle_night","companion" to "companion_goggles","base" to "base_hologram")),
            v5=V5State(buildings=mapOf("base_lights" to 1,"companions" to 1),companions=mapOf("yaya" to CompanionProgress("yaya",21600,3))))
        val projection=v5SceneModel(grown,"companions",null)
        assertTrue(projection.nameplate);assertEquals(1f,projection.plants.single().growth,0f)
        compose.runOnIdle{model.value=projection}
        val after=compose.onNodeWithTag("V5MicroBaseScene").captureToImage()
        assertTrue("Starter plot, partner stage, plaques and cosmetics are real rendered objects",pixelDifference(before,after)>.001)
        save(after,"starter-plot-partner-and-cosmetics.png")
    }

    @Test fun logicalBackdropCoversBothEdgesAtDifferentPhysicalCanvasSizes(){
        val width=mutableStateOf(240.dp)
        compose.setContent{MaterialTheme{Box(Modifier.fillMaxWidth()){V5MicroBaseScene(v5SceneMother(0),Modifier.width(width.value),lowMotion=true)}}}
        listOf(240.dp,320.dp).forEach{value->
            compose.runOnIdle{width.value=value}
            val image=compose.onNodeWithTag("V5MicroBaseScene").captureToImage();val pixels=image.toPixelMap()
            val y=(image.height*.65f).toInt()
            val left=pixels[(image.width*.015f).toInt(),y];val right=pixels[(image.width*.985f).toInt(),y]
            assertEquals("Backdrop reaches the right edge after logical-coordinate scaling",left.red,right.red,.008f)
            assertEquals(left.green,right.green,.008f);assertEquals(left.blue,right.blue,.008f)
            save(image,"background-${value.value.toInt()}dp.png")
        }
    }

    @Test fun secondCompanionStageHasAnActualGreetingMotionThatStopsInLowMotion(){
        val phase=mutableStateOf(.12f);val stage=mutableStateOf(1)
        compose.setContent{Canvas(Modifier.size(280.dp).testTag("V5CompanionActionProof")){
            drawRect(Color(0xFF0B1829))
            scale(size.width/200f,size.height/200f,Offset.Zero){translate(-300f,30f){microCompanion(0f,0f,V5SceneCompanion("yaya",stage.value),phase.value)}}
        }}
        fun capture()=compose.onNodeWithTag("V5CompanionActionProof").captureToImage()
        val ordinaryA=capture();compose.runOnIdle{phase.value=.23f};val ordinaryB=capture()
        assertEquals("Stage one has no stage-two greeting",0.0,pixelDifference(ordinaryA,ordinaryB),0.0)
        compose.runOnIdle{stage.value=2;phase.value=.12f};val greetingA=capture()
        compose.runOnIdle{phase.value=.23f};val greetingB=capture()
        assertTrue("The arm changes position, rather than only adding a static stage badge",pixelDifference(greetingA,greetingB)>.0002)
        save(ordinaryA,"companion-stage1-neutral.png");save(greetingA,"companion-stage2-greeting-a.png");save(greetingB,"companion-stage2-greeting-b.png")
        compose.runOnIdle{phase.value=0f};val lowMotionA=capture();compose.waitForIdle();val lowMotionB=capture()
        assertEquals(0.0,pixelDifference(lowMotionA,lowMotionB),0.0)
        save(lowMotionA,"companion-stage2-low-motion.png")
    }

    @Test fun actualLanlanAssistanceMarksEchoTerrainWithoutRevealingOrSolvingTheHiddenTarget(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val content=context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use{ExpeditionContent.parse(it.readText())}
        val reducer=ExpeditionReducer(content)
        val initial=reducer.newWorldV5("echo-ui","device","controller","expedition-demo").copy(
            scene=ExpeditionScene.MAP,tutorial=TutorialState(completed=true),regionAccess=setOf(1,2,3),completedExpeditions=setOf(1,2),
            active=ExpeditionRun("echo-fixture",3,ExpeditionStatus.EXPLORING,contentVersion=3,kind=RunKind.FREE),
            base=BaseState(companions=setOf("lanlan")),
            v5=V5State(companions=mapOf("lanlan" to CompanionProgress("lanlan",21600,3)),selectedCompanionId="lanlan"))
        val map=requireNotNull(reducer.currentMap(initial));val goal=map.find('G')
        val state=mutableStateOf(initial);var touched:String?=null
        compose.setContent{MaterialTheme{V4GameBoard(state.value,content,reducer,Modifier.size(432.dp,336.dp),onObject={touched=it})}}
        val before=compose.onNodeWithTag("V4GameBoard").captureToImage()
        val result=reducer.reduce(initial,ExpeditionAction("actual-companion-assist",1,initial.worldId,initial.worldEpoch,ExpeditionActionKind.COMPANION_ASSIST))
        assertTrue(result.result.message,result.result.accepted)
        val assisted=result.snapshot
        assertTrue("echo" in assisted.active!!.mechanism.usedItems)
        assertFalse(V4Content.targetVisible(assisted.active))
        assertFalse("target_located" in assisted.active!!.mechanism.flags)
        assertEquals(initial.active!!.mechanism.measurements,assisted.active!!.mechanism.measurements)
        assertEquals(initial.active!!.status,assisted.active!!.status)
        assertEquals(initial.v5!!.study,assisted.v5!!.study);assertEquals(initial.v5!!.energy,assisted.v5!!.energy)
        assertEquals(initial.base.consumables,assisted.base.consumables)
        val cells=echoHintCells(map,assisted.active)
        assertTrue(cells.size>1);assertTrue(goal in cells)
        assertTrue(cells.all{map.tile(it)!='#'&&kotlin.math.abs(it.x-goal.x)+kotlin.math.abs(it.y-goal.y)<=2})
        compose.runOnIdle{state.value=assisted}
        compose.onNodeWithTag("V4GameBoard").assertContentDescriptionContains("回声范围覆盖",substring=true)
        val range=compose.onNodeWithTag("V4GameBoard").captureToImage()
        assertTrue("The authorized assistance must visibly mark actual nearby tiles",pixelDifference(before,range)>.001)
        assertEquals("Range painting must not obscure the unchanged rover outside that area",0.0,boardPatchDifference(before,range,52f,52f,40f,40f),0.0)
        fun touchGoal(){
            val node=compose.onNodeWithTag("V4GameBoard")
            val bounds=node.fetchSemanticsNode().boundsInRoot
            val viewport=BoardViewport(bounds.width,bounds.height)
            node.performTouchInput{click(Offset(viewport.left+(goal.x*48f+24f)*viewport.scale,viewport.top+(goal.y*48f+24f)*viewport.scale))}
        }
        touchGoal();compose.runOnIdle{assertNull("Echo must not enable the still-hidden target",touched)}
        val reloaded=expeditionJson.decodeFromString<ExpeditionSnapshot>(expeditionJson.encodeToString(assisted))
        compose.runOnIdle{state.value=reloaded}
        assertEquals(cells,echoHintCells(map,reloaded.active))
        assertEquals(0.0,pixelDifference(range,compose.onNodeWithTag("V4GameBoard").captureToImage()),0.0)
        val repeated=reducer.reduce(reloaded,ExpeditionAction("repeat-assist",reloaded.lastActionSeq+1,reloaded.worldId,reloaded.worldEpoch,ExpeditionActionKind.COMPANION_ASSIST))
        assertFalse(repeated.result.accepted);assertEquals(assisted.v5,repeated.snapshot.v5);assertEquals(assisted.base.consumables,repeated.snapshot.base.consumables)
        // An explicitly located render control proves that the hidden version did not draw the G icon.
        compose.runOnIdle{state.value=assisted.copy(active=assisted.active!!.copy(mechanism=assisted.active!!.mechanism.copy(flags=assisted.active!!.mechanism.flags+"target_located")))}
        val located=compose.onNodeWithTag("V4GameBoard").captureToImage()
        assertTrue("The actual goal icon appears only after targetVisible is true",boardPatchDifference(range,located,goal.x*48f+5,goal.y*48f+5,38f,38f)>.01)
        touchGoal();compose.runOnIdle{assertEquals("G",touched)}
        val plantWorld=initial.copy(base=initial.base.copy(consumables=mapOf("echo" to 1)))
        val plantResult=reducer.reduce(plantWorld,ExpeditionAction("use-plant-echo",1,plantWorld.worldId,plantWorld.worldEpoch,ExpeditionActionKind.USE_ITEM,itemId="echo"))
        assertTrue(plantResult.result.accepted);assertEquals(cells,echoHintCells(map,plantResult.snapshot.active));assertEquals(0,plantResult.snapshot.base.consumables["echo"])
        save(before,"echo-before-assistance.png");save(range,"echo-assisted-hidden-target.png");save(located,"echo-explicitly-located-render-control.png")
    }

    @Test fun chartConfigurationChangesFutureGroupingWhileOldPlanetSourcesAndTouchIdsStayStable(){
        val old=StarChartAccounting.credit(StarChartProgress(),144_000)
        val changed=StarChartAccounting.reconfigure(old,StarChartRules(version=2,cellSeconds=60,cellsPerPlanet=3,planetsPerSystem=2,systemsPerSector=2))
        val current=StarChartAccounting.credit(changed,210)
        val historical=v5ChartLayout(current,0);val next=v5ChartLayout(current,1)
        assertEquals(4,historical.systems.size);assertEquals(16,historical.systems.sumOf{it.planets.size})
        assertTrue(historical.systems.flatMap{it.planets}.all{it.summary.requiredCells==6&&it.summary.completedCells==6L})
        assertEquals(2,next.systems.size);assertEquals(4,next.systems.sumOf{it.planets.size})
        assertEquals(listOf(16L,17L,18L,19L),next.systems.flatMap{it.planets}.map{it.summary.index})
        assertTrue(next.systems.flatMap{it.planets}.all{it.summary.requiredCells==3})
        val first=historical.systems.first().planets.first().summary
        val modern=next.systems.first().planets.first().summary
        val oldContribution=ChartContribution("old",FocusSource("old-study"),0,9_000)
        val newContribution=ChartContribution("new",FocusSource("new-study"),144_000,144_210)
        assertEquals(9_000L,chartSourceOverlap(oldContribution,first));assertEquals(0L,chartSourceOverlap(newContribution,first))
        assertEquals(180L,chartSourceOverlap(newContribution,modern));assertEquals(0L,chartSourceOverlap(oldContribution,modern))
        assertEquals(6L,StarChartAccounting.cellsCompletedBetween(current,0,9_000))
        assertEquals(3L,StarChartAccounting.cellsCompletedBetween(current,144_000,144_210))
        val page=mutableStateOf(1L);var selected:Long?=null
        compose.setContent{MaterialTheme{Box(Modifier.width(400.dp)){V5ChartCanvas(current,page.value,null){selected=it}}}}
        compose.onNode(hasContentDescription("2个星系，4颗星球",substring=true)).assertExists()
        fun touch(point:Offset){
            val node=compose.onNodeWithTag("V5StarChartCanvas")
            val bounds=node.fetchSemanticsNode().boundsInRoot
            node.performTouchInput{click(point*(bounds.width/800f))}
        }
        touch(next.systems.first().planets.first().center);compose.runOnIdle{assertEquals(16L,selected)}
        save(compose.onNodeWithTag("V5StarChartCanvas").captureToImage(),"chart-current-3-2-2.png")
        compose.runOnIdle{page.value=0}
        compose.onNode(hasContentDescription("4个星系，16颗星球",substring=true)).assertExists()
        touch(historical.systems.first().planets.first().center);compose.runOnIdle{assertEquals(0L,selected)}
        save(compose.onNodeWithTag("V5StarChartCanvas").captureToImage(),"chart-historical-6-4-4.png")
    }

    private fun save(image:ImageBitmap,name:String){File(directory,name).outputStream().use{assertTrue(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it))}}
    private fun pixelDifference(a:ImageBitmap,b:ImageBitmap):Double{
        assertEquals(a.width,b.width);assertEquals(a.height,b.height)
        val first=a.toPixelMap();val second=b.toPixelMap();var diff=0.0;var samples=0
        for(y in 0 until a.height step 2)for(x in 0 until a.width step 2){val p=first[x,y];val q=second[x,y];diff+=kotlin.math.abs(p.red-q.red)+kotlin.math.abs(p.green-q.green)+kotlin.math.abs(p.blue-q.blue);samples+=3}
        return diff/samples
    }
    private fun boardPatchDifference(a:ImageBitmap,b:ImageBitmap,x:Float,y:Float,width:Float,height:Float):Double{
        assertEquals(a.width,b.width);assertEquals(a.height,b.height)
        val viewport=BoardViewport(a.width.toFloat(),a.height.toFloat());val first=a.toPixelMap();val second=b.toPixelMap()
        var difference=0.0;var samples=0
        for(py in (viewport.top+y*viewport.scale).toInt() until (viewport.top+(y+height)*viewport.scale).toInt())
            for(px in (viewport.left+x*viewport.scale).toInt() until (viewport.left+(x+width)*viewport.scale).toInt()){
                val left=first[px,py];val right=second[px,py]
                difference+=kotlin.math.abs(left.red-right.red)+kotlin.math.abs(left.green-right.green)+kotlin.math.abs(left.blue-right.blue);samples+=3
            }
        return difference/samples
    }
}
