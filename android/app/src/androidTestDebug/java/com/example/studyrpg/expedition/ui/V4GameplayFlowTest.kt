package com.example.studyrpg.expedition.ui

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.MainActivity
import com.example.studyrpg.core.model.DeviceSessionPhase
import com.example.studyrpg.expedition.core.*
import com.example.studyrpg.expedition.runtime.AtomicExpeditionStore
import com.example.studyrpg.expedition.runtime.ExpeditionDeviceState
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import kotlin.math.abs

/**
 * An actual Activity playthrough. Stored state is read only to wait and compute paths; all moves,
 * object touches, menu choices, focus controls and the explicit demo advance use rendered UI.
 * The original demo namespace is backed up and restored exactly, independently of evidence files.
 */
@RunWith(AndroidJUnit4::class)
class V4GameplayFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val profile = "expedition-demo"
    private val deviceDirectory get() = File(context.filesDir, "device-$profile")
    private val evidenceDirectory get() = File(context.getExternalFilesDir(null), "qa/v4-gameplay-flow").also { it.mkdirs() }
    private val video get() = InstrumentationRegistry.getArguments().let {
        it.getString("v4Video") == "true" || it.getString("expeditionVideo") == "true"
    }
    private val touchEvidence = mutableListOf<JsonObject>()
    private var movementInputs = 0
    private val content by lazy {
        context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { ExpeditionContent.parse(it.readText()) }
    }
    private val reducer by lazy { ExpeditionReducer(content) }

    @Test fun touchscreenRescueThenStudyOpenRepairTowAndReturnChangesTheSameBase() {
        val guard = ExactDemoNamespaceGuard(context, profile)
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            guard.prepare()
            scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java)
                .putExtra("expeditionProfile", profile)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            waitTag("V5StarChartPage")
            compose.onNodeWithText("基地",useUnmergedTree=true).performClick();waitTag("V5BasePage")
            compose.onNodeWithText("演示档案 · 可快进 · 与正常学习记录隔离").assertExists()
            capture("01-base-before-rescue", "V5BasePage")
            compose.onNodeWithText("星图",useUnmergedTree=true).performClick();waitTag("V5StarChartPage")
            compose.onNodeWithTag("V5FreePrologue").assertIsDisplayed().performClick();waitTag("V4DeviceSurface")
            clickOption("tutorial")
            waitDevice { it.snapshot.active?.kind == RunKind.PROLOGUE }
            assertEquals(0L, readDevice().snapshot.v5!!.study.totalEffectiveSeconds)
            assertEquals(DeviceSessionPhase.IDLE, readDevice().phase)
            capture("02-prologue-start")

            // Restore the light route: physically collect its battery, then touch the power console.
            approachAndTouch('f')
            clickOption("mechanism:take_cell")
            waitDevice { "battery_found" in it.snapshot.active!!.mechanism.flags }
            closeInspection()
            approachAndTouch('p')
            clickOption("mechanism:power:lights")
            waitDevice { "gate_open" in it.snapshot.active!!.mechanism.flags }
            capture("03-gate-open")
            closeInspection()

            // The newly open passage must actually be traversed to reach the stranded companion.
            approachAndTouch('G')
            clickOption("mechanism:goal")
            waitDevice { "yaya_following" in it.snapshot.active!!.mechanism.flags }
            assertEquals(ExpeditionScene.MAP, readDevice().snapshot.scene)
            capture("04-yaya-following")
            approachAndTouch('S')
            clickOption("return")
            waitDevice { it.snapshot.active == null && it.snapshot.tutorial.completed }
            val rescued = readDevice().snapshot
            assertTrue("yaya" in rescued.base.companions)
            assertTrue("base_lights" in rescued.v5!!.unlockedBuilds)
            assertEquals(0L, rescued.v5!!.study.totalEffectiveSeconds)
            assertEquals(0L, rescued.v5!!.energy.balanceUnits)
            clickOption("v5:build:base_lights")
            waitDevice { it.snapshot.v5!!.buildJobs.any{job->job.buildingId=="base_lights"} }
            compose.waitUntil(15_000){readDevice().snapshot.v5!!.buildings["base_lights"]==1}
            capture("05-base-first-light")

            // Earn the first balance through an explicit device study session and visible demo tool.
            compose.onNodeWithTag("V4DeviceTab-STUDY").performClick()
            clickInside(hasTestTag("V5UseLockbox"))
            clickInside(hasTestTag("expedition-start-focus"))
            waitDevice { it.phase == DeviceSessionPhase.FOCUSING }
            waitStudyPhase(DeviceSessionPhase.FOCUSING)
            capture("06-device-learning")
            closeTerminal()
            compose.onNodeWithText("开发与存档面板", substring = true).performScrollTo().performClick()
            compose.onNodeWithText("演示 +25 分钟").performScrollTo().performClick()
            waitDevice { it.phase == DeviceSessionPhase.RESULT }
            assertEquals(3_000L, readDevice().snapshot.v5!!.energy.balanceUnits)
            assertEquals(1_500L, readDevice().session!!.effectiveSeconds)
            assertNull(readDevice().snapshot.active)
            compose.onNodeWithTag("V4OpenDevice").performScrollTo().performClick()
            waitTag("V4DeviceSurface")
            waitStudyPhase(DeviceSessionPhase.RESULT)
            capture("07-study-result-demo-clock")
            clickInside(hasText("确认结算，进入休息"))
            waitDevice { it.phase == DeviceSessionPhase.REST }
            waitStudyPhase(DeviceSessionPhase.REST)
            compose.onNodeWithTag("V4DeviceTab-EXPLORE").performClick()
            clickOption("select:1")
            assertEquals(3_000L, readDevice().snapshot.v5!!.energy.balanceUnits)
            clickOption("open:1")
            waitDevice { it.snapshot.active?.expeditionId == 1 && it.snapshot.scene == ExpeditionScene.MAP }
            assertEquals(600L, readDevice().snapshot.v5!!.energy.balanceUnits)
            assertTrue(1 in readDevice().snapshot.regionAccess)
            capture("08-repair-station-open")

            // Supply the tools, then use the south route to reach the repair target.
            approachAndTouch('p')
            clickOption("mechanism:power:tools")
            waitDevice { "tools" in it.snapshot.active!!.mechanism.poweredSystems }
            closeInspection()
            approachAndTouch('G')
            clickOption("mechanism:goal")
            waitDevice { "POWER" in it.snapshot.milestones && "TOW" in it.snapshot.milestones }
            capture("09-power-and-tow-installed")
            closeInspection()
            // Carry the actual construction materials home; a blueprint alone must not invent a building.
            approachAndTouch('A');clickOption("collect");closeInspection()
            approachAndTouch('B');clickOption("collect");closeInspection()
            assertEquals(Materials(alloy=2,wire=1),readDevice().snapshot.active!!.cargo)

            // First use the new capability: approach the saved crate, hook it, and tow one tile.
            approachAndTouch('X')
            clickOption("mechanism:attach")
            waitDevice { it.snapshot.active!!.mechanism.attachedCrate == "X" }
            closeInspection()
            val beforeTow = readDevice().snapshot.active!!
            val map = requireNotNull(reducer.currentMap(readDevice().snapshot))
            val towDestination = neighbors(beforeTow.position).firstOrNull { destination ->
                reducer.passable(readDevice().snapshot, map, destination) &&
                    beforeTow.mechanism.crates.values.none { it == destination }
            } ?: error("No visible legal towing move beside the crate")
            moveToAdjacent(towDestination)
            waitDevice { "towed" in it.snapshot.active!!.mechanism.flags }
            assertNotEquals(beforeTow.mechanism.crates["X"], readDevice().snapshot.active!!.mechanism.crates["X"])
            assertEquals(ExpeditionStatus.REPAIRED, readDevice().snapshot.active!!.status)
            assertTrue("goal_complete" in readDevice().snapshot.active!!.mechanism.flags)
            assertTrue("workshop" in readDevice().snapshot.v5!!.unlockedBuilds)
            assertNull(readDevice().snapshot.v5!!.buildings["workshop"])
            capture("10-crate-towed-new-route")
            touchObject('X')
            clickOption("mechanism:attach")
            waitDevice { it.snapshot.active!!.mechanism.attachedCrate == null }
            closeInspection()

            approachAndTouch('S')
            clickOption("return")
            waitDevice { it.snapshot.active == null && it.snapshot.scene == ExpeditionScene.BASE }
            var finalState = readDevice().snapshot
            assertTrue(1 in finalState.completedExpeditions)
            assertTrue("workshop" in finalState.v5!!.unlockedBuilds)
            assertTrue("yaya" in finalState.base.companions)
            assertTrue("POWER" in finalState.milestones && "TOW" in finalState.milestones)
            assertEquals(600L, finalState.v5!!.energy.balanceUnits)
            assertEquals(1_500L, finalState.v5!!.study.totalEffectiveSeconds)
            capture("11-workshop-blueprint-device")
            closeTerminal()
            compose.onNodeWithText("基地", useUnmergedTree = true).performClick()
            waitTag("V5BasePage")
            waitTag("V5BaseProjection-${readDevice().snapshot.revision}")
            compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5Build-workshop"))
            try {
                compose.waitUntil(15_000) {
                    runCatching { compose.onNodeWithTag("V5Build-workshop").assertIsEnabled(); true }.getOrDefault(false)
                }
            } catch (failure: Throwable) {
                val current=readDevice();val availability=V5Rules.buildAvailability(current.snapshot,"workshop")
                File(evidenceDirectory,"workshop-build-failure.txt").writeText(buildString {
                    appendLine("revision=${current.snapshot.revision}; phase=${current.phase}; page=${current.page}")
                    appendLine("inventory=${current.snapshot.inventory}; unlocked=${current.snapshot.v5?.unlockedBuilds}")
                    appendLine("buildAvailability=$availability; buildJobs=${current.snapshot.v5?.buildJobs}")
                    appendLine("The UI requires availability.enabled && !controller.busy. Availability is read above; controller.busy is not directly exposed to this black-box test.")
                    appendLine(runCatching{compose.onRoot(useUnmergedTree=true).printToString()}.getOrElse{it.toString()})
                    appendLine(failure.stackTraceToString())
                })
                InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let{bitmap->
                    FileOutputStream(File(evidenceDirectory,"workshop-build-failure.png")).use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it);it.fd.sync()}
                }
                throw failure
            }
            compose.onNodeWithTag("V5Build-workshop").assertIsEnabled().performClick()
            compose.onNodeWithTag("V5ConfirmBaseAction").performClick()
            waitDevice { it.snapshot.v5!!.buildJobs.any{job->job.buildingId=="workshop"&&!job.completed} }
            assertEquals(Materials(),readDevice().snapshot.inventory)
            scenario.recreate();waitTag("V5BasePage")
            assertEquals(1,readDevice().snapshot.v5!!.buildJobs.count{it.buildingId=="workshop"})
            compose.onNodeWithText("设备",useUnmergedTree=true).performClick();waitTag("V4OpenDevice")
            val advance=compose.onNodeWithTag("V5ConstructionAdvance-5")
            if(compose.onAllNodesWithTag("V5ConstructionAdvance-5").fetchSemanticsNodes().isEmpty())compose.onNodeWithText("开发与存档面板",substring=true).performScrollTo().performClick()
            advance.performScrollTo().performClick()
            waitDevice { it.snapshot.v5!!.buildings["workshop"]==1 }
            finalState=readDevice().snapshot
            assertTrue("workshop" in finalState.base.facilities)
            assertEquals(1L,finalState.v5!!.chart.completedCells)
            compose.onNodeWithText("基地",useUnmergedTree=true).performClick();waitTag("V5BasePage")
            compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5MicroBaseScene"))
            waitTag("V5BaseProjection-${finalState.revision}")
            val workshopJob=finalState.v5!!.buildJobs.single{it.buildingId=="workshop"&&it.completed}
            compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5BuildingCard-workshop"))
            val operatingWorkshop=hasText("1级已运行") and hasAnyAncestor(hasTestTag("V5BuildingCard-workshop"))
            compose.waitUntil(15_000){compose.onAllNodes(operatingWorkshop).fetchSemanticsNodes().isNotEmpty()}
            compose.onNode(operatingWorkshop).assertIsDisplayed()
            capture("12a-workshop-operating-card","V5BuildingCard-workshop")

            // A previously unseen tutorial reveal is legitimate. Acknowledge it through the real UI
            // before asserting that the completed workshop is the building now being presented.
            finalState.v5!!.buildJobs.filter{it.completed&&it.id!=workshopJob.id&&it.id !in finalState.v5!!.unveilingSeen}.forEach{olderJob->
                val previousTitle=hasText("${v5BuildingName(olderJob.buildingId)} · 新面貌") and hasAnyAncestor(hasTestTag("V5Unveiling"))
                compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5Unveiling"))
                compose.waitUntil(15_000){compose.onAllNodes(previousTitle).fetchSemanticsNodes().isNotEmpty()}
                compose.onNode(previousTitle).assertIsDisplayed()
                acknowledgeBaseReveal(olderJob.id)
            }
            val workshopReveal=hasText("${v5BuildingName("workshop")} · 新面貌") and hasAnyAncestor(hasTestTag("V5Unveiling"))
            compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5Unveiling"))
            compose.waitUntil(15_000){compose.onAllNodes(workshopReveal).fetchSemanticsNodes().isNotEmpty()}
            compose.onNode(workshopReveal).assertIsDisplayed()
            capture("12b-workshop-unveiling-confirmed","V5Unveiling")
            compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5MicroBaseScene"))
            capture("12-workshop-restored-app", "V5BasePage")
            acknowledgeBaseReveal(workshopJob.id)
            finalState=readDevice().snapshot
            assertTrue(workshopJob.id in finalState.v5!!.unveilingSeen)
            assertEquals(1,finalState.v5!!.buildings["workshop"])
            assertEquals(600L,finalState.v5!!.energy.balanceUnits)
            assertEquals(1_500L,finalState.v5!!.study.totalEffectiveSeconds)
            assertEquals(1L,finalState.v5!!.chart.completedCells)
            assertEquals(Materials(),finalState.inventory)
            capture("13-workshop-running-after-unveiling","V5BasePage")
            val evidence = buildJsonObject {
                put("status", "passed")
                put("profile", profile)
                put("clock", "explicit-demo-advance-through-ui")
                put("realLearningClaim", false)
                put("normalGameplayMutations", "touchscreen-and-rendered-menu-or-dpad-only")
                put("directSnapshotWrites", false)
                put("directCreditFocusActions", false)
                put("prologueEarnedEnergySeconds", 0)
                put("demoSessionEffectiveSeconds", 1_500)
                put("endingEnergyUnits", finalState.v5!!.energy.balanceUnits)
                put("constructionRealTimeDemo",true)
                put("workshopLevel",finalState.v5!!.buildings["workshop"]?:0)
                put("workshopOperatingCardVerified",true)
                put("workshopUnveilingVerified",workshopJob.id in finalState.v5!!.unveilingSeen)
                put("finalBaseProjectionRevision",finalState.revision)
                put("permanentRegionAccess", JsonArray(finalState.regionAccess.sorted().map(::JsonPrimitive)))
                put("facilities", JsonArray(finalState.base.facilities.sorted().map(::JsonPrimitive)))
                put("companions", JsonArray(finalState.base.companions.sorted().map(::JsonPrimitive)))
                put("movementInputs", movementInputs)
                put("actualObjectTouches", JsonArray(touchEvidence))
                put("namespaceRestoration", "finally restores exact original namespace")
            }
            FileOutputStream(File(evidenceDirectory, "gameplay-evidence.json")).use {
                it.write(evidence.toString().toByteArray(Charsets.UTF_8)); it.fd.sync()
            }
        } finally {
            scenario?.close()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            guard.restore()
        }
    }

    private fun readDevice(): ExpeditionDeviceState = requireNotNull(AtomicExpeditionStore(deviceDirectory).read())
    private fun waitDevice(predicate: (ExpeditionDeviceState) -> Boolean) {
        compose.waitUntil(20_000) { runCatching { predicate(readDevice()) }.getOrDefault(false) }
        compose.waitForIdle()
    }
    private fun waitTag(tag: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }
    private fun acknowledgeBaseReveal(jobId:String){
        compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5AckUnveiling"))
        compose.waitUntil(15_000){runCatching{compose.onNodeWithTag("V5AckUnveiling").assertIsEnabled();true}.getOrDefault(false)}
        compose.onNodeWithTag("V5AckUnveiling").assertIsEnabled().performClick()
        waitDevice{jobId in it.snapshot.v5!!.unveilingSeen}
        compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5MicroBaseScene"))
        waitTag("V5BaseProjection-${readDevice().snapshot.revision}")
    }
    private fun waitStudyPhase(phase: DeviceSessionPhase) {
        val matcher = if (phase == DeviceSessionPhase.REST) hasText("结束休息，返回准备")
            else hasTestTag("expedition-focus-state") and hasText(phaseTitle(phase))
        revealInside(matcher)
    }
    private fun openTerminal() {
        compose.onNodeWithText("设备", useUnmergedTree = true).performClick()
        waitTag("V4OpenDevice")
        compose.onNodeWithTag("V4OpenDevice").performScrollTo().performClick()
        waitTag("V4DeviceSurface")
    }
    private fun closeTerminal() {
        compose.onNodeWithTag("V4CloseDevice").performClick()
        // The terminal correctly returns to its source tab (the free prologue starts on Star Chart).
        // This flow next needs explicit simulator controls, so navigate there rather than assuming it.
        compose.waitUntil(15_000){compose.onAllNodesWithTag("V4CloseDevice").fetchSemanticsNodes().isEmpty()}
        compose.onNodeWithText("设备",useUnmergedTree=true).performClick()
        waitTag("V4OpenDevice")
    }
    private fun inside(matcher: SemanticsMatcher) = compose.onNode(matcher and hasAnyAncestor(hasTestTag("V4DeviceSurface")))
    private fun clickInside(matcher: SemanticsMatcher) {
        revealInside(matcher)
        inside(matcher).assertIsEnabled().performClick()
        if (video) SystemClock.sleep(180)
    }
    private fun revealInside(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) {
            if (runCatching { inside(matcher).assertIsEnabled().isDisplayed() }.getOrDefault(false)) true
            else {
                val scrolls = compose.onAllNodes(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("V4DeviceSurface")))
                val count = scrolls.fetchSemanticsNodes().size
                (0 until count).any { index ->
                    runCatching { scrolls[index].performScrollToNode(matcher); inside(matcher).assertIsEnabled().isDisplayed() }.getOrDefault(false)
                }
            }
        }
    }
    private fun clickOption(id: String) = clickInside(hasTestTag("V4Option-$id"))
    private fun closeInspection() {
        if (readDevice().snapshot.scene == ExpeditionScene.INSPECT) {
            clickOption("close")
            waitDevice { it.snapshot.scene == ExpeditionScene.MAP }
        }
    }
    private fun neighbors(point: GridPoint) = listOf(GridPoint(point.x, point.y - 1), GridPoint(point.x + 1, point.y),
        GridPoint(point.x, point.y + 1), GridPoint(point.x - 1, point.y))

    private fun approachAndTouch(tile: Char) {
        closeInspection()
        val snapshot = readDevice().snapshot
        val run = requireNotNull(snapshot.active)
        val map = requireNotNull(reducer.currentMap(snapshot))
        val target = run.mechanism.crates[tile.toString()] ?: map.find(tile)
        val queue = ArrayDeque<GridPoint>().apply { add(run.position) }
        val previous = linkedMapOf<GridPoint, GridPoint?>(run.position to null)
        var reached: GridPoint? = null
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            // The return platform must be occupied to unload; other objects accept adjacent touch.
            val reachedTarget = if (tile == 'S') current == target else abs(current.x - target.x) + abs(current.y - target.y) <= 1
            if (reachedTarget) { reached = current; break }
            neighbors(current).forEach { next ->
                if (next !in previous && reducer.passable(snapshot, map, next) && next !in run.mechanism.crates.values) {
                    previous[next] = current; queue.add(next)
                }
            }
        }
        val path = mutableListOf<GridPoint>()
        var cursor = reached ?: error("No reachable approach to $tile at $target; flags=${run.mechanism}")
        while (cursor != run.position) { path += cursor; cursor = requireNotNull(previous[cursor]) }
        path.asReversed().forEach(::moveToAdjacent)
        touchObject(tile)
    }
    private fun moveToAdjacent(destination: GridPoint) {
        val position = readDevice().snapshot.active!!.position
        val input = when (destination) {
            GridPoint(position.x, position.y - 1) -> DeviceInput.UP
            GridPoint(position.x + 1, position.y) -> DeviceInput.RIGHT
            GridPoint(position.x, position.y + 1) -> DeviceInput.DOWN
            GridPoint(position.x - 1, position.y) -> DeviceInput.LEFT
            else -> error("Nonadjacent requested UI movement: $position -> $destination")
        }
        clickInside(hasTestTag("V4Move-${input.name}"))
        waitDevice { it.snapshot.active?.position == destination }
        movementInputs++
    }
    private fun touchObject(tile: Char) {
        val snapshot = readDevice().snapshot
        val map = requireNotNull(reducer.currentMap(snapshot))
        val target = snapshot.active!!.mechanism.crates[tile.toString()] ?: map.find(tile)
        waitTag("V4GameBoard")
        val node = compose.onNodeWithTag("V4GameBoard")
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val viewport = BoardViewport(bounds.width, bounds.height)
        val point = Offset(viewport.left + (target.x * 48f + 24f) * viewport.scale,
            viewport.top + (target.y * 48f + 24f) * viewport.scale)
        node.performTouchInput { click(point) }
        waitDevice { it.snapshot.scene == ExpeditionScene.INSPECT && it.snapshot.inspectionSite == tile.toString() }
        touchEvidence += buildJsonObject {
            put("object", tile.toString()); put("region", snapshot.active!!.expeditionId)
            put("runKind", snapshot.active!!.kind.name)
            put("screenLocalX", point.x); put("screenLocalY", point.y)
            put("boardWidth", bounds.width); put("boardHeight", bounds.height)
            put("inspectionAcknowledged", true)
        }
        if (video) SystemClock.sleep(300)
    }
    private fun capture(name: String, tag: String = "V4DeviceSurface") {
        waitTag(tag)
        if (tag == "V4DeviceSurface") waitTag("V4DeviceProjection-${readDevice().snapshot.revision}")
        if (tag == "V5BasePage") waitTag("V5BaseProjection-${readDevice().snapshot.revision}")
        if (video) SystemClock.sleep(900)
        val image = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        FileOutputStream(File(evidenceDirectory, "$name.png")).use { image.compress(Bitmap.CompressFormat.PNG, 100, it); it.fd.sync() }
    }
}
