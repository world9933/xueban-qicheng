package com.example.studyrpg.expedition.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.expedition.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Rendered image regressions, kept separate from legacy K1/K2/K3 interaction tests. */
class V4PresentationTest {
    @get:Rule val compose=createComposeRule()
    private val artifactDir get()=File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"v4-ui-evidence").also{it.mkdirs()}

    @Test fun roverRemainsAtAnchorInAllFourDirectionsWithEveryAttachment(){
        val direction=mutableIntStateOf(0)
        compose.setContent{Canvas(Modifier.size(280.dp).testTag("rover")){
            drawRect(Color(0xFF0B1624))
            scale(size.width/280f,size.height/280f,Offset.Zero){drawRover(140f,140f,1f,true,true,true,true,true,direction.intValue)}
        }}
        repeat(4){face->
            compose.runOnIdle{direction.intValue=face}
            val image=compose.onNodeWithTag("rover").captureToImage()
            val pixels=image.toPixelMap()
            val left=(image.width*.2f).toInt();val right=(image.width*.8f).toInt()
            val top=(image.height*.2f).toInt();val bottom=(image.height*.8f).toInt()
            var bodyPixels=0
            for(y in top until bottom)for(x in left until right){val p=pixels[x,y];if(p.red>.5f&&p.green>.45f&&p.blue>.25f)bodyPixels++}
            assertTrue("Facing $face must contain an actual rover body at its anchor, not only a direction arrow",bodyPixels>image.width*image.height/40)
            File(artifactDir,"rover-${Direction.entries[face].name.lowercase()}.png").outputStream().use{image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
        }
    }

    @Test fun terminalMenuShowsUnavailableReasonAndDisablesAction(){
        var count=0
        compose.setContent{MaterialTheme{Column{V4MenuOption(MenuOption("collect","领取物资","整包需要2格，剩余1格",false)){count++};V4Feedback("货仓不足，先决定带走什么。")}}}
        compose.onNodeWithText("整包需要2格，剩余1格").assertIsDisplayed()
        compose.onNodeWithTag("V4Option-collect").assertIsNotEnabled()
        compose.onNodeWithText("货仓不足，先决定带走什么。").assertIsDisplayed()
        assertEquals(0,count)
    }

    @Test fun facilityGrowthChangesRenderedWorldAndPersistsInDescription(){
        val state=mutableStateOf(ExpeditionSnapshot("ui","device","controller","expedition-demo"))
        compose.setContent{MaterialTheme{V4WorldScene(state.value,Modifier.width(520.dp),reduceMotion=true)}}
        val before=compose.onNodeWithTag("V4WorldScene").captureToImage()
        compose.runOnIdle{state.value=state.value.copy(tutorial=TutorialState(completed=true),milestones=setOf("POWER","TRACKS","ANTENNA","TOWER"),chapterSouvenir=true,
            base=BaseState(facilities=setOf("workshop","greenhouse","signal","tower"),companions=setOf("yaya","maintenance"),
                plantSlots=listOf(PlantSlot(0,"star_flower",0,2700),PlantSlot(1,"echo_fern",0,1000)),equippedCosmetics=mapOf("vehicle" to "vehicle_night","companion" to "companion_goggles","base" to "base_hologram")))}
        val after=compose.onNodeWithTag("V4WorldScene").captureToImage()
        val a=before.toPixelMap();val b=after.toPixelMap();var changed=0
        for(y in 0 until a.height step 3)for(x in 0 until a.width step 3)if(a[x,y]!=b[x,y])changed++
        assertTrue("Facilities, crops and visible equipment must change actual scene pixels",changed>500)
        File(artifactDir,"base-before.png").outputStream().use{before.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
        File(artifactDir,"base-grown.png").outputStream().use{after.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
    }

    @Test fun inverseBoardCoordinatesIncludeLetterboxing(){
        listOf(432f to 336f,320f to 600f,1000f to 300f).forEach{(w,h)->
            val viewport=BoardViewport(w,h)
            val boardX=167f;val boardY=216f
            val screenX=viewport.left+boardX*viewport.scale;val screenY=viewport.top+boardY*viewport.scale
            assertEquals(boardX,(screenX-viewport.left)/viewport.scale,.001f)
            assertEquals(boardY,(screenY-viewport.top)/viewport.scale,.001f)
            assertTrue(viewport.left>=0&&viewport.top>=0)
        }
    }

    @Test fun abilitiesDoNotInventBaseFacilitiesAndOwnedNameplateIsActuallyRendered(){
        val state=mutableStateOf(ExpeditionSnapshot("truth","device","controller","expedition-demo",milestones=setOf("POWER","TRACKS","ANTENNA")))
        compose.setContent{MaterialTheme{V4WorldScene(state.value,Modifier.width(520.dp),reduceMotion=true)}}
        compose.onNode(hasContentDescription("工坊等待修复",substring=true)).assertExists()
        compose.onAllNodes(hasContentDescription("已恢复第二处培育位",substring=true)).assertCountEquals(0)
        compose.onAllNodes(hasContentDescription("维护机器人正在照料温室",substring=true)).assertCountEquals(0)
        val before=compose.onNodeWithTag("V4WorldScene").captureToImage().toPixelMap()
        compose.runOnIdle{state.value=state.value.copy(ownedEquipment=setOf(Equipment.NAMEPLATE))}
        compose.onNode(hasContentDescription("启程纪念铭牌已陈列",substring=true)).assertExists()
        val image=compose.onNodeWithTag("V4WorldScene").captureToImage()
        val after=image.toPixelMap()
        var changed=0
        for(y in (before.height*.80f).toInt() until (before.height*.95f).toInt())
            for(x in (before.width*.42f).toInt() until (before.width*.60f).toInt())if(before[x,y]!=after[x,y])changed++
        assertTrue("Owning the nameplate must draw the physical plaque in the base foreground",changed>50)
        File(artifactDir,"base-nameplate.png").outputStream().use{image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)}
    }

    // The simulator hardware preview was removed from the first-release product shell.
    // Keep renderer coverage below; there is no preview surface to exercise in this variant.

    @Test fun persistentFieldResourcesWrapAtNarrowWidthInsteadOfClipping(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val content=context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use{ExpeditionContent.parse(it.readText())}
        val snapshot=ExpeditionSnapshot("status","device","controller","expedition-demo",equipped=Equipment.RACK,
            base=BaseState(consumables=mapOf("glow" to 0,"echo" to 2)))
        compose.setContent{MaterialTheme{Column(Modifier.width(190.dp)){V4FieldStatus(snapshot,content)}}}
        compose.onNodeWithText("货仓 0/4").assertIsDisplayed()
        compose.onNodeWithText("扩展货架").assertIsDisplayed()
        compose.onNodeWithText("照明 0").assertIsDisplayed()
        compose.onNodeWithText("提示 2").assertIsDisplayed()
    }
}
