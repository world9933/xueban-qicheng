package com.example.studyrpg.expedition.ui

import android.os.SystemClock
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.captureToImage
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.AtomicExpeditionStore
import com.example.studyrpg.expedition.runtime.ExpeditionDeviceState
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/** In-memory core + real Compose key surface; these tests never touch a user's Room or device save. */
class ExpeditionUiTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var content: ExpeditionContent
    private lateinit var reducer: ExpeditionReducer
    private lateinit var world: MutableState<ExpeditionSnapshot>
    private val inputs = mutableListOf<Pair<GameButton, ButtonPhase>>()
    private val inputTimes = mutableListOf<Long>()
    private val showJourney = mutableStateOf(false)
    private val recordVideo get() = InstrumentationRegistry.getArguments().getString("expeditionVideo") == "true"

    @Before fun prepare() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        content = assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { ExpeditionContent.parse(it.readText()) }
        reducer = ExpeditionReducer(content)
        // These regression cases deliberately preserve the V3 control contract and map content.
        // New installations use V4; V4PresentationTest covers the new touch-based presentation.
        world = mutableStateOf(ExpeditionSnapshot("ui-${UUID.randomUUID()}", "ui-device", "ui-controller", "expedition-demo",
            rulesVersion = 2, contentVersion = 1, snapshotSchemaVersion = 1, assetVersion = 2))
    }

    private fun seed(kind: ExpeditionActionKind, id: Int? = null, checkpoint: FocusCheckpoint? = null) {
        val previous = world.value
        val reduction = reducer.reduce(previous, ExpeditionAction(UUID.randomUUID().toString(), previous.lastActionSeq + 1,
            previous.worldId, kind = kind, expeditionId = id, checkpoint = checkpoint))
        assertTrue("Seed failed: ${reduction.result.code}", reduction.result.accepted)
        world.value = reduction.snapshot
    }

    private fun mount() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    if (showJourney.value) JourneyOverview(world.value, content)
                    else ExpeditionHardwareScreen(world.value, content, onInput = { button, phase ->
                        inputs += button to phase
                        val timestamp = SystemClock.elapsedRealtime()
                        inputTimes += timestamp
                        val state = world.value
                        world.value = reducer.reduce(state, ExpeditionAction(UUID.randomUUID().toString(), state.lastActionSeq + 1,
                            state.worldId, kind = ExpeditionActionKind.INPUT, button = button, buttonPhase = phase,
                            monotonicMillis = timestamp)).snapshot
                    }, reduceMotion = !recordVideo)
                }
            }
        }
    }

    private fun short(button: GameButton) {
        compose.onNodeWithTag("ExpeditionKey${button.name}").performScrollTo().performClick()
        compose.waitForIdle()
        if (recordVideo) SystemClock.sleep(150)
    }

    private fun long(button: GameButton, expectedScene: ExpeditionScene) {
        compose.onNodeWithTag("ExpeditionKey${button.name}").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnLongClick) { action -> action() }
        compose.waitUntil(5_000) { world.value.scene == expectedScene && world.value.input.hold == null }
        compose.waitForIdle()
    }

    private fun select(id: String) {
        if (world.value.scene == ExpeditionScene.BASE) {
            val targetMenu = when {
                id.startsWith("select:") || id in setOf("enter", "cancel", "progress", "resume") -> BaseMenu.EXPEDITION
                id.startsWith("craft:") || id.startsWith("equip:") || id == "unequip" -> BaseMenu.WORKSHOP
                id.startsWith("visit:") || id.startsWith("read:") || id == "souvenir" -> BaseMenu.ARCHIVE
                id in setOf("expedition", "workshop", "archive", "tutorial") -> BaseMenu.MAIN
                else -> null
            }
            if (targetMenu != null && world.value.baseMenu != targetMenu) {
                if (world.value.baseMenu != BaseMenu.MAIN) select("base")
                if (targetMenu != BaseMenu.MAIN) select(when (targetMenu) {
                    BaseMenu.EXPEDITION -> "expedition"; BaseMenu.WORKSHOP -> "workshop"; else -> "archive"
                })
            }
        }
        val options = reducer.menuOptions(world.value)
        val target = options.indexOfFirst { it.id == id }
        assertTrue("No option $id in ${options.map { it.id }}", target >= 0)
        assertTrue("Option $id is disabled", options[target].enabled)
        repeat(Math.floorMod(target - world.value.menuIndex, options.size)) { short(GameButton.K3) }
        short(GameButton.K2)
    }

    private fun canvasDescription(): String = compose.onNodeWithTag("ExpeditionHardwareCanvas")
        .fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()

    @Test fun realKeysTurnAndMove_andLongPressPausesWithoutReleaseConfirm(): Unit {
        seed(ExpeditionActionKind.SKIP_TUTORIAL)
        seed(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("ui-focus", 1_200))
        seed(ExpeditionActionKind.SELECT_EXPEDITION, 1)
        seed(ExpeditionActionKind.ENTER_MAP)
        mount()
        short(GameButton.K1)
        assertEquals(Direction.NORTH, world.value.active!!.facing)
        assertTrue(canvasDescription().contains("朝北"))
        short(GameButton.K2)
        assertEquals(GridPoint(1, 1), world.value.active!!.position)
        assertTrue(world.value.message.contains("障碍"))
        short(GameButton.K3)
        short(GameButton.K2)
        assertEquals(GridPoint(2, 1), world.value.active!!.position)
        assertTrue(canvasDescription().contains("第 3 列，第 2 行"))
        inputs.clear()
        inputTimes.clear()
        long(GameButton.K2, ExpeditionScene.PAUSE)
        assertEquals(listOf(GameButton.K2 to ButtonPhase.DOWN, GameButton.K2 to ButtonPhase.TICK, GameButton.K2 to ButtonPhase.UP), inputs)
        assertTrue("A long-click must use at least 600ms real monotonic time: $inputTimes", inputTimes[1] - inputTimes[0] >= content.longPressMillis)
        assertEquals("UP after a long press must not activate the selected Resume item", ExpeditionScene.PAUSE, world.value.scene)
        assertEquals(GridPoint(2, 1), world.value.active!!.position)
        assertEquals(1_200L, world.value.focus.totalCreditedSeconds)
        assertEquals(Materials(), world.value.inventory)
        // Also exercise the physical pointer path; advancing Compose frames alone must not fake
        // 600ms of hardware time. Keep the pointer physically held before releasing it.
        short(GameButton.K2)
        assertEquals(ExpeditionScene.MAP, world.value.scene)
        compose.onNodeWithTag("ExpeditionKeyK2").performScrollTo().performTouchInput { down(center) }
        compose.waitUntil(5_000) { world.value.input.hold?.button == GameButton.K2 }
        SystemClock.sleep(content.longPressMillis + 100)
        compose.onNodeWithTag("ExpeditionKeyK2").performTouchInput { up() }
        compose.waitUntil(5_000) { world.value.scene == ExpeditionScene.PAUSE && world.value.input.hold == null }
        assertEquals(GridPoint(2, 1), world.value.active!!.position)
    }

    @Test fun fourExpeditionsArePlayableThroughOnlyThreeKeys_andMirrorKeepsTaskContributions(): Unit {
        seed(ExpeditionActionKind.SKIP_TUTORIAL)
        seed(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("math-focus", 720,
            taskTitle = "复习", taskPath = "数学 / 章二 / 复习"))
        seed(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("reading-focus", 4_080,
            taskTitle = "阅读", taskPath = "英语 / 阅读"))
        mount()
        for (id in 1..4) {
            select("select:$id")
            assertEquals(ExpeditionStatus.READY, world.value.active!!.status)
            select("enter")
            walkTo(content.map(id).find('G'))
            assertEquals(ExpeditionScene.INSPECT, world.value.scene)
            select("wiring")
            solveCurrentWiring()
            assertTrue(canvasDescription().contains("6格通电"))
            assertEquals(ExpeditionStatus.REPAIRED, world.value.active!!.status)
            when (id) {
                1 -> assertTrue(canvasDescription().contains("动力已恢复"))
                2 -> assertTrue(canvasDescription().contains("履带已安装"))
                3 -> assertTrue(canvasDescription().contains("天线已安装"))
                4 -> assertTrue(canvasDescription().contains("信号塔已点亮"))
            }
            long(GameButton.K1, ExpeditionScene.MAP)
            walkTo(content.map(id).find('S'))
            select("return")
            if (recordVideo) SystemClock.sleep(700)
            assertTrue(id in world.value.completedExpeditions)
            assertEquals("Ordinary salvage is never necessary for the main story", Materials(), world.value.inventory)
        }
        assertEquals(ExpeditionScene.ENDING, world.value.scene)
        assertTrue(world.value.chapterSouvenir)
        assertEquals(setOf(1, 2, 3, 4), world.value.completedExpeditions)
        assertEquals(4_800L, world.value.focus.netAllocatedSeconds)
        assertEquals(0L, world.value.focus.reserveSeconds)
        select("return")
        assertEquals(ExpeditionScene.BASE, world.value.scene)
        val beforeView = world.value
        compose.runOnIdle { showJourney.value = true }
        compose.onNodeWithText("数学 / 章二 / 复习 · 12 分钟").performScrollTo().assertExists()
        compose.onNodeWithText("英语 / 阅读 · 8 分钟").performScrollTo().assertExists()
        assertEquals("The App journey mirror must not mutate the hardware world", beforeView, world.value)
    }

    @Test fun rackRouteCarriesFourButDarkTerrainStaysBlocked_andSavedCratesCannotRefill(): Unit {
        earnAndEquip(Equipment.RACK, listOf('A'))
        repairHere()
        walkTo(content.map(2).find('A')); select("collect")
        walkTo(content.map(2).find('B')); select("collect")
        val loaded = world.value.active!!
        assertEquals(Equipment.RACK, loaded.lockedEquipment)
        assertEquals(4, reducer.capacity(loaded))
        assertEquals(Materials(alloy = 2, wire = 2), loaded.cargo)
        assertEquals(0, loaded.collectionsRemaining)
        // The approach tile is ordinary ground; the next southward step is the actual D gate.
        walkTo(GridPoint(7, 4))
        face(Direction.SOUTH)
        short(GameButton.K2)
        assertEquals(GridPoint(7, 4), world.value.active!!.position)
        assertTrue(world.value.message.contains("探照灯"))
        reloadFromDurableStore()
        assertEquals(loaded.cargo, world.value.active!!.cargo)
        assertEquals(0, world.value.active!!.collectionsRemaining)
        walkTo(content.map(2).find('A'))
        val beforeAttempt = world.value.active!!
        assertFalse(reducer.menuOptions(world.value).single { it.id == "collect" }.enabled)
        short(GameButton.K2)
        assertEquals(beforeAttempt.cargo, world.value.active!!.cargo)
        assertEquals(beforeAttempt.claimedSites, world.value.active!!.claimedSites)
        assertEquals(0, world.value.active!!.collectionsRemaining)
        compose.onNodeWithText("当前选择：已回收的空箱（条件未满足）").assertExists()
        assertEquals(2_400L, world.value.focus.totalCreditedSeconds)
    }

    @Test fun searchlightRouteEntersDarkSiteAndFindsAnArchive_andReloadDoesNotDuplicateLoot(): Unit {
        earnAndEquip(Equipment.SEARCHLIGHT, listOf('B', 'C'))
        repairHere()
        walkTo(content.map(2).find('D'))
        select("collect")
        val collected = world.value
        val archive = requireNotNull(content.map(2).loot.getValue("D").archive)
        assertEquals(Equipment.SEARCHLIGHT, collected.active!!.lockedEquipment)
        assertEquals(3, reducer.capacity(collected.active!!))
        assertEquals(Materials(alloy = 1, lens = 1), collected.active!!.cargo)
        assertEquals(1, collected.active!!.collectionsRemaining)
        assertEquals(setOf(archive), collected.archives)
        reloadFromDurableStore()
        short(GameButton.K2)
        assertEquals(collected.active!!.cargo, world.value.active!!.cargo)
        assertEquals(collected.active!!.collectionsRemaining, world.value.active!!.collectionsRemaining)
        assertEquals(collected.archives, world.value.archives)
        walkTo(content.map(2).find('S'))
        select("return")
        assertEquals(Materials(alloy = 1, lens = 1), world.value.inventory)
        assertEquals(setOf(1, 2), world.value.completedExpeditions)
        val beforeMirror = world.value
        compose.runOnIdle { showJourney.value = true }
        compose.onNodeWithText(archive).performScrollTo().assertExists()
        compose.onNodeWithText(content.archiveTexts.getValue(archive)).performScrollTo().assertExists()
        assertEquals(beforeMirror, world.value)
    }

    @Test fun fourthMapRepairActuallyClearsMistPixels_withoutObscuringCratesOrChangingOtherMaps(): Unit {
        val route = mutableStateOf(3)
        val restored = mutableStateOf(false)
        compose.setContent {
            Canvas(Modifier.fillMaxWidth().aspectRatio(800f / 480f).testTag("ExpeditionMistCanvas")) {
                drawRect(Color(0xFF102329))
                scale(size.width / 800f, size.height / 480f, pivot = Offset.Zero) {
                    drawMap(content.map(route.value + 1).rows, route.value, 1, 1, 1, emptySet(),
                        motor = true, tracks = true, antenna = true, lamp = false, rack = false,
                        restored = restored.value, pulse = 0f)
                }
            }
        }
        fun image(): ImageBitmap {
            compose.waitForIdle()
            return compose.onNodeWithTag("ExpeditionMistCanvas").captureToImage()
        }
        val mist = image()
        compose.runOnIdle { restored.value = true }
        val clear = image()
        // Both regions are ordinary roads well away from G, so a tower-only color change cannot
        // satisfy this test. The box body is deliberately painted above the mist and stays legible.
        assertTrue("Repair must reveal ordinary road pixels, not only recolor the tower",
            pixelDifference(mist, clear, 224, 120, 250, 139) > .03)
        assertTrue("A second road section must also clear",
            pixelDifference(mist, clear, 128, 216, 151, 239) > .03)
        assertEquals("The A crate and its lettering must stay above the non-obstructing mist",
            0.0, pixelDifference(mist, clear, 373, 128, 393, 142), .001)
        saveVisualEvidence(mist, "tower-map-mist-before.png")
        saveVisualEvidence(clear, "tower-map-mist-cleared.png")
        for (other in 0..2) {
            compose.runOnIdle { route.value = other; restored.value = false }
            val before = image()
            compose.runOnIdle { restored.value = true }
            val after = image()
            assertEquals("Map ${other + 1} must retain its existing terrain artwork", 0.0,
                pixelDifference(before, after, 224, 120, 250, 139), .001)
            assertEquals("Map ${other + 1} must not acquire tower mist", 0.0,
                pixelDifference(before, after, 128, 216, 151, 239), .001)
        }
    }

    private fun pixelDifference(before: ImageBitmap, after: ImageBitmap,
                                left: Int, top: Int, right: Int, bottom: Int): Double {
        assertEquals(before.width, after.width); assertEquals(before.height, after.height)
        val a = before.toPixelMap(); val b = after.toPixelMap()
        val x0 = (left * before.width / 800f).toInt()
        val x1 = (right * before.width / 800f).toInt()
        val y0 = (top * before.height / 480f).toInt()
        val y1 = (bottom * before.height / 480f).toInt()
        var total = 0.0
        var samples = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val first = a[x, y]; val second = b[x, y]
            total += abs(first.red - second.red) + abs(first.green - second.green) + abs(first.blue - second.blue)
            samples += 3
        }
        check(samples > 0)
        return total / samples
    }

    private fun saveVisualEvidence(image: ImageBitmap, name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(context.filesDir, "qa-expedition-fog").canonicalFile
        check(output.parentFile == context.filesDir.canonicalFile)
        check(output.isDirectory || output.mkdirs())
        FileOutputStream(File(output, name)).use { stream ->
            check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
    }

    /** Earns all equipment materials through first-map key interactions, then crafts at the base. */
    private fun earnAndEquip(equipment: Equipment, sites: List<Char>) {
        seed(ExpeditionActionKind.SKIP_TUTORIAL)
        seed(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("equipment-focus", 2_400,
            taskTitle = "探索准备", taskPath = "数学 / 复习"))
        mount()
        select("select:1"); select("enter")
        sites.forEach { site -> walkTo(content.map(1).find(site)); select("collect") }
        repairHere()
        walkTo(content.map(1).find('S')); select("return")
        assertEquals(content.recipes.single { it.equipment == equipment }.cost, world.value.inventory)
        select("craft:${equipment.name}")
        select("equip:${equipment.name}")
        assertEquals(setOf(equipment), world.value.ownedEquipment)
        assertEquals(Materials(), world.value.inventory)
        if (recordVideo) SystemClock.sleep(700)
        select("select:2"); select("enter")
        assertEquals(equipment, world.value.active!!.lockedEquipment)
    }

    private fun repairHere() {
        walkTo(content.map(world.value.active!!.expeditionId).find('G'))
        select("wiring"); solveCurrentWiring()
        assertEquals(ExpeditionStatus.REPAIRED, world.value.active!!.status)
        long(GameButton.K1, ExpeditionScene.MAP)
    }

    private fun reloadFromDurableStore() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "expedition-ui-save-${UUID.randomUUID()}").canonicalFile
        check(directory.parentFile == context.cacheDir.canonicalFile && directory.name.startsWith("expedition-ui-save-"))
        try {
            val before = world.value
            AtomicExpeditionStore(directory).write(ExpeditionDeviceState(before))
            val loaded = requireNotNull(AtomicExpeditionStore(directory).read()).snapshot
            assertEquals(before, loaded)
            compose.runOnIdle { world.value = loaded }
            compose.waitForIdle()
            if (recordVideo) SystemClock.sleep(700)
            assertEquals(before, world.value)
        } finally {
            check(directory.parentFile == context.cacheDir.canonicalFile)
            if (directory.exists()) check(directory.deleteRecursively())
        }
    }

    private fun face(direction: Direction) {
        val delta = Math.floorMod(direction.ordinal - world.value.active!!.facing.ordinal, 4)
        if (delta == 3) short(GameButton.K1) else repeat(delta) { short(GameButton.K3) }
    }

    private fun solveCurrentWiring() {
        val initial = world.value.active!!.wiring!!
        val target = content.template(initial.template).solution
        initial.rotatableCells.forEachIndexed { selection, cell ->
            while (world.value.active!!.wiring!!.selectedIndex != selection) short(GameButton.K3)
            repeat(Math.floorMod(target[cell] - world.value.active!!.wiring!!.orientations[cell], 4)) { short(GameButton.K2) }
        }
        assertTrue(reducer.connected(world.value.active!!.wiring!!))
        if (recordVideo) SystemClock.sleep(700)
    }

    private fun walkTo(destination: GridPoint) {
        var safety = 0
        while (world.value.active!!.position != destination) {
            check(++safety <= 100) { "Route could not reach $destination" }
            if (world.value.scene == ExpeditionScene.INSPECT) select("close")
            val state = world.value
            val map = content.map(state.active!!.expeditionId)
            val current = state.active!!.position
            val queue = ArrayDeque<GridPoint>()
            val previous = mutableMapOf<GridPoint, GridPoint?>()
            queue.add(current); previous[current] = null
            while (queue.isNotEmpty() && destination !in previous) {
                val point = queue.removeFirst()
                listOf(GridPoint(point.x, point.y - 1), GridPoint(point.x + 1, point.y), GridPoint(point.x, point.y + 1), GridPoint(point.x - 1, point.y)).forEach { next ->
                    if (next !in previous && reducer.passable(state, map, next)) { previous[next] = point; queue.add(next) }
                }
            }
            check(destination in previous) { "Main objective must be reachable without optional equipment" }
            var next = destination
            while (previous[next] != current) next = requireNotNull(previous[next])
            val facing = when { next.x > current.x -> Direction.EAST; next.x < current.x -> Direction.WEST; next.y > current.y -> Direction.SOUTH; else -> Direction.NORTH }
            face(facing)
            short(GameButton.K2)
        }
    }
}
