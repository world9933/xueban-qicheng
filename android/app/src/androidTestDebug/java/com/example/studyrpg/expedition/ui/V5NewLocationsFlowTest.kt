package com.example.studyrpg.expedition.ui

import android.content.Intent
import android.graphics.Bitmap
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
import com.example.studyrpg.expedition.runtime.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Actual Activity/controller/store/Canvas integration, not a rendered snapshot gallery.
 * One fixture is installed while the Activity is CLOSED: prerequisite old navigation, modules,
 * operational warp platform, and explicitly synthetic study/resource/discovery provenance.
 * Regions 5/6 have NO permit, visit, mechanism flags, cargo, completion, companion or tool reward.
 * Every subsequent mutation is a visible menu click, map touch, or displayed directional control.
 * ExactDemoNamespaceGuard restores the pre-test namespace; screenshots are kept separately.
 */
@RunWith(AndroidJUnit4::class)
class V5NewLocationsFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val profile = "expedition-demo"
    private val deviceDirectory get() = File(context.filesDir, "device-$profile")
    private val evidence get() = File(context.getExternalFilesDir(null), "qa/v5-new-locations").also { check(it.isDirectory || it.mkdirs()) }
    private val content by lazy { context.assets.open(ExpeditionContent.ASSET_PATH).bufferedReader().use { ExpeditionContent.parse(it.readText()) } }
    private val reducer by lazy { ExpeditionReducer(content) }
    private val touches = mutableListOf<JsonObject>()
    private var movements = 0
    private var succeeded = false

    @Test fun touchPlayRepairsBothNewLandingsAndReturnsTheirActualCompanionAndTrailerRewards() {
        val guard = ExactDemoNamespaceGuard(context, profile)
        var activity: ActivityScenario<MainActivity>? = null
        try {
            guard.prepare()
            // Initialize the real app identity and Room mirror before installing prerequisite-only data.
            activity = launch(); waitTag("V5StarChartPage"); waitDevice { it.snapshot.v5 != null }
            activity.close(); activity = null
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val fixture = installPrerequisiteFixture()
            activity = launch(); waitTag("V5StarChartPage")
            openTerminal()
            val initialEnergy = fixture.v5!!.energy.balanceUnits
            val initialStudy = fixture.v5!!.study.totalEffectiveSeconds
            val initialCrystals = fixture.v5!!.lockResources.balance

            selectAndEnter(5, requirePermit = true)
            assertEquals(initialCrystals - 1, read().snapshot.v5!!.lockResources.balance)
            assertEquals(initialEnergy, read().snapshot.v5!!.energy.balanceUnits)
            assertFalse(5 in read().snapshot.completedExpeditions)
            capture("01-glass-garden-entered")

            // Same position and MAP layout on either side of the water operation: assert painted water changes.
            approachAndTouch('v'); closeInspection()
            val sampledWater = map().findAll('w').first() // Water is terrain; unlike a landmark it may occupy several tiles.
            val waterBefore = tilePixels(sampledWater)
            touchObject('v'); clickOption("mechanism:drain")
            waitDevice { "drained" in it.snapshot.active!!.mechanism.flags }; closeInspection()
            val waterAfter = tilePixels(sampledWater)
            assertTrue("Drained water must change actual board pixels", pixelDifference(waterBefore, waterAfter) > .015)
            capture("02-water-drained-visible")

            // Loot is collected through its drawn box, then the rendered inspection closes back to play.
            approachAndTouch('A'); clickOption("collect")
            waitDevice { "A" in it.snapshot.active!!.claimedSites }
            assertEquals(Materials(alloy = 1), read().snapshot.active!!.cargo)
            capture("03-fixed-box-collected"); closeInspection()
            assertEquals(ExpeditionScene.MAP, read().snapshot.scene)
            walkTo(map().find('M'))
            waitDevice { "tracks_used" in it.snapshot.active!!.mechanism.flags }
            approachAndTouch('p'); clickOption("mechanism:power:lights")
            waitDevice { "lights" in it.snapshot.active!!.mechanism.poweredSystems }; closeInspection()
            approachAndTouch('G'); clickOption("mechanism:goal")
            waitDevice { it.snapshot.active?.status == ExpeditionStatus.REPAIRED }
            capture("04-ecology-chamber-restored"); closeInspection()
            approachAndTouch('h'); clickOption("v5:quest:glass_garden")
            waitDevice { "glass_garden" in it.snapshot.v5!!.sideQuestClaims }
            assertTrue("lanlan" in read().snapshot.base.companions)
            assertEquals(1, read().snapshot.v5!!.engineeringSupplies)
            assertFalse("A repaired field is not a completed return", 5 in read().snapshot.completedExpeditions)
            closeInspection(); capture("05-lanlan-rescue-acknowledged")
            returnFromField(); assertTrue(5 in read().snapshot.completedExpeditions)
            assertEquals(fixture.inventory + Materials(alloy = 1), read().snapshot.inventory)

            // A free revisit keeps the empty box and reward receipt; traversing it does not reopen a modal.
            selectAndEnter(5, requirePermit = false)
            walkTo(map().find('A'))
            assertEquals(ExpeditionScene.MAP, read().snapshot.scene)
            touchObject('A')
            revealInside(hasTestTag("V4Option-collect"), requireEnabled = false)
            inside(hasTestTag("V4Option-collect")).assertIsNotEnabled()
            assertEquals(Materials(), read().snapshot.active!!.cargo)
            capture("06-empty-box-revisit"); closeInspection()
            assertEquals(1, read().snapshot.v5!!.engineeringSupplies)
            returnFromField()

            selectAndEnter(6, requirePermit = true)
            assertEquals(initialCrystals - 2, read().snapshot.v5!!.lockResources.balance)
            assertFalse("cargo_train" in read().snapshot.v5!!.ownedTools)
            capture("07-cargo-port-entered")
            approachAndTouch('p'); clickOption("mechanism:power:tools")
            waitDevice { "tools" in it.snapshot.active!!.mechanism.poweredSystems }; closeInspection()
            walkTo(GridPoint(2, 2)); touchObject('X'); clickOption("mechanism:attach")
            waitDevice { it.snapshot.active!!.mechanism.attachedCrate == "X" }
            // This option is on X's real inspection: Y may be two cells away from the vehicle.
            clickOption("v5:trailer:Y")
            waitDevice { it.snapshot.active!!.mechanism.secondCrate == "Y" }; closeInspection()
            val linked = read().snapshot.active!!
            capture("08-both-trailer-couplings")
            moveToAdjacent(GridPoint(2, 3))
            val firstMove = read().snapshot.active!!
            assertEquals(linked.position, firstMove.mechanism.crates["X"])
            assertEquals(linked.mechanism.crates["X"], firstMove.mechanism.crates["Y"])
            assertTrue("train_used" in firstMove.mechanism.flags)
            assertCratesPainted(firstMove)
            capture("09-two-real-crates-follow")

            // Read-only search chooses a legal path for the physical three-object train. It never writes it.
            actualDeliveryPath().forEach(::moveToAdjacent)
            val dock = map().find('H')
            assertTrue(listOf("X", "Y").all { distance(read().snapshot.active!!.mechanism.crates.getValue(it), dock) <= 1 })
            assertCratesPainted(read().snapshot.active!!)
            touchObject('G'); clickOption("mechanism:goal")
            waitDevice { it.snapshot.active?.status == ExpeditionStatus.REPAIRED }
            capture("10-port-restored-after-delivery"); closeInspection()
            touchObject('X'); clickOption("v5:trailer:Y")
            waitDevice { it.snapshot.active!!.mechanism.secondCrate == null }
            clickOption("mechanism:attach")
            waitDevice { it.snapshot.active!!.mechanism.attachedCrate == null }; closeInspection()
            approachAndTouch('h'); clickOption("v5:quest:cargo_beacon")
            waitDevice { "cargo_train" in it.snapshot.v5!!.ownedTools }
            assertEquals(2, read().snapshot.v5!!.engineeringSupplies)
            closeInspection(); capture("11-permanent-trailer-earned")
            returnFromField()
            val completed = read().snapshot
            assertTrue(completed.completedExpeditions.containsAll(setOf(5, 6)))
            assertTrue(completed.v5!!.sideQuestClaims.containsAll(setOf("glass_garden", "cargo_beacon")))
            assertEquals(initialStudy, completed.v5!!.study.totalEffectiveSeconds)
            assertEquals(initialEnergy, completed.v5!!.energy.balanceUnits)
            assertEquals(0L, completed.v5!!.companions.getValue("lanlan").collaborationSeconds)

            // The actual rewards must also be usable on the phone's real base pages.
            compose.onNodeWithTag("V4CloseDevice").performClick(); waitTag("V4OpenDevice")
            compose.onNodeWithText("基地", useUnmergedTree = true).performClick(); waitTag("V5BasePage")
            compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5BaseTab-伙伴"))
            compose.onNodeWithTag("V5BaseTab-伙伴").performClick()
            compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5SelectCompanion-lanlan"))
            compose.onNodeWithTag("V5SelectCompanion-lanlan").assertIsEnabled()
            capture("12-lanlan-in-real-base", "V5BasePage")
            compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5BaseTab-装备"))
            compose.onNodeWithTag("V5BaseTab-装备").performClick()
            compose.onNodeWithTag("V5BasePage").performScrollToNode(hasTestTag("V5EquipTool-cargo_train"))
            compose.onNodeWithTag("V5EquipTool-cargo_train").assertIsEnabled().performClick()
            waitDevice { it.snapshot.v5!!.equippedTool == "cargo_train" }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("V5EquipTool-cargo_train") and hasText("已安装") and !isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            capture("13-earned-trailer-installed", "V5BasePage")
            succeeded = true
        } catch (failure: Throwable) {
            runCatching { capture("failure-last-device-frame") }
            throw failure
        } finally {
            val final = runCatching { read().snapshot }.getOrNull()
            activity?.close()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            guard.restore()
            writeEvidence(final)
        }
    }

    private fun launch(): ActivityScenario<MainActivity> = ActivityScenario.launch(Intent(context, MainActivity::class.java)
        .putExtra("expeditionProfile", profile).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))

    private fun installPrerequisiteFixture(): ExpeditionSnapshot {
        // Fail with the affected landmark name if a future map changes a unique UI test target.
        mapOf(5 to "SvAMpGh", 6 to "SpXYHGh").forEach { (id, landmarks) ->
            val map = V5Content.landing(id)
            landmarks.forEach { tile -> assertEquals("${map.name}: expected exactly one landmark $tile", 1, map.findAll(tile).size) }
        }
        val old = read()
        require(old.snapshot.active == null)
        var snapshot = V5FocusAccounting.credit(old.snapshot, FocusCheckpoint("qa-v5-new-locations-prerequisites", 9000,
            taskTitle = "测试前置资源 · 非真实学习", cumulativeVerifiedLockSeconds = 9000))
        val v = snapshot.v5!!
        val buildings = mapOf("base_lights" to 1, "workshop" to 1, "greenhouse" to 1, "signal" to 1, "warp" to 1, "companions" to 1)
        snapshot = snapshot.copy(revision = old.snapshot.revision + 1, eventSeq = old.snapshot.eventSeq + 1,
            scene = ExpeditionScene.BASE, baseMenu = BaseMenu.EXPEDITION, tutorial = snapshot.tutorial.copy(completed = true),
            completedExpeditions = setOf(1, 2, 3, 4), regionAccess = setOf(1, 2, 3, 4), milestones = setOf("POWER", "TOW", "TRACKS", "ANTENNA", "TOWER"),
            inventory = Materials(4, 4, 4), base = snapshot.base.copy(facilities = buildings.keys - "base_lights" + "workshop_lights",
                companions = setOf("yaya", "maintenance"), consumables = mapOf("glow" to 2, "echo" to 2)),
            v5 = v.copy(buildings = buildings, unlockedBuilds = buildings.keys,
                companions = setOf("yaya", "maintenance").associateWith { CompanionProgress(it) },
                lockResources = v.lockResources.copy(spent = listOf(LockSpend("qa-prerequisite-warp", "build:warp", 2))), visitedRegions = setOf(1, 2, 3, 4)),
            message = "界面测试前置档案：主线导航、模块、跃迁台与测绘线索已经准备；5/6区等待实际操作。")
        V5FocusAccounting.validate(snapshot)
        assertTrue(snapshot.regionFlags.isEmpty()); assertTrue(snapshot.regionMechanisms.isEmpty()); assertTrue(snapshot.v5!!.sideQuestClaims.isEmpty())
        assertTrue(snapshot.v5!!.ownedTools.isEmpty()); assertFalse("lanlan" in snapshot.base.companions)
        AtomicExpeditionStore(deviceDirectory).write(old.copy(snapshot = snapshot, phase = DeviceSessionPhase.IDLE, session = null,
            page = DevicePage.EXPLORE, lowMotion = true))
        return snapshot
    }

    private fun read(): ExpeditionDeviceState = requireNotNull(AtomicExpeditionStore(deviceDirectory).read())
    private fun map() = requireNotNull(reducer.currentMap(read().snapshot))
    private fun MapDefinition.findAll(tile: Char): List<GridPoint> = rows.flatMapIndexed { y, row ->
        row.mapIndexedNotNull { x, value -> if (value == tile) GridPoint(x, y) else null }
    }
    private fun waitDevice(predicate: (ExpeditionDeviceState) -> Boolean) {
        compose.waitUntil(20_000) { runCatching { predicate(read()) }.getOrDefault(false) }; compose.waitForIdle()
    }
    private fun waitTag(tag: String) { compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle() }
    private fun inside(matcher: SemanticsMatcher) = compose.onNode(matcher and hasAnyAncestor(hasTestTag("V4DeviceSurface")))
    private fun revealInside(matcher: SemanticsMatcher, requireEnabled: Boolean = true) {
        fun visible() = runCatching { if (requireEnabled) inside(matcher).assertIsEnabled(); inside(matcher).isDisplayed() }.getOrDefault(false)
        compose.waitUntil(15_000) {
            if (visible()) true else {
                val lists = compose.onAllNodes(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("V4DeviceSurface")))
                (0 until lists.fetchSemanticsNodes().size).any { i -> runCatching { lists[i].performScrollToNode(matcher); visible() }.getOrDefault(false) }
            }
        }
    }
    private fun clickOption(id: String) { val matcher = hasTestTag("V4Option-$id"); revealInside(matcher); inside(matcher).performClick() }
    private fun openTerminal() {
        compose.onNodeWithText("设备", useUnmergedTree = true).performClick(); waitTag("V4OpenDevice")
        compose.onNodeWithTag("V4OpenDevice").performScrollTo().performClick(); waitTag("V4DeviceSurface")
        compose.onNodeWithTag("V4DeviceTab-EXPLORE").performClick()
        waitDevice { it.snapshot.scene == ExpeditionScene.BASE && it.snapshot.baseMenu == BaseMenu.EXPEDITION }
    }
    private fun selectAndEnter(id: Int, requirePermit: Boolean) {
        compose.onNodeWithTag("V4DeviceTab-EXPLORE").performClick()
        waitDevice { it.snapshot.scene == ExpeditionScene.BASE && it.snapshot.baseMenu == BaseMenu.EXPEDITION }
        clickOption("select:$id"); waitDevice { it.snapshot.selectedExpeditionId == id }
        if (requirePermit) {
            assertFalse(id in read().snapshot.v5!!.visitedRegions)
            clickOption("v5:unlock:$id"); waitDevice { id in it.snapshot.regionAccess }
            assertFalse("Buying a navigation permit must not fabricate exploration", id in read().snapshot.v5!!.visitedRegions)
        }
        clickOption("open:$id")
        waitDevice { it.snapshot.active?.expeditionId == id && it.snapshot.scene == ExpeditionScene.MAP }
        assertTrue(id in read().snapshot.v5!!.visitedRegions)
    }
    private fun closeInspection() {
        if (read().snapshot.scene == ExpeditionScene.INSPECT) { clickOption("close"); waitDevice { it.snapshot.scene == ExpeditionScene.MAP } }
    }
    private fun returnFromField() { approachAndTouch('S'); clickOption("return"); waitDevice { it.snapshot.active == null && it.snapshot.scene == ExpeditionScene.BASE } }
    private fun neighbors(p: GridPoint) = listOf(GridPoint(p.x, p.y - 1), GridPoint(p.x + 1, p.y), GridPoint(p.x, p.y + 1), GridPoint(p.x - 1, p.y))
    private fun distance(a: GridPoint, b: GridPoint) = abs(a.x - b.x) + abs(a.y - b.y)
    private fun walkTo(destination: GridPoint) = walkUntil { it == destination }
    private fun walkUntil(reached: (GridPoint) -> Boolean) {
        closeInspection()
        val snapshot = read().snapshot; val run = requireNotNull(snapshot.active); val map = requireNotNull(reducer.currentMap(snapshot))
        val queue = ArrayDeque<GridPoint>(); queue.add(run.position)
        val parent = linkedMapOf<GridPoint, GridPoint?>(run.position to null); var end: GridPoint? = null
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (reached(current)) { end = current; break }
            neighbors(current).forEach { p -> if (p !in parent && reducer.passable(snapshot, map, p) && p !in run.mechanism.crates.values) { parent[p] = current; queue.add(p) } }
        }
        val path = mutableListOf<GridPoint>(); var cursor = end ?: error("No legal UI route in ${map.name}, ${run.mechanism}")
        while (cursor != run.position) { path += cursor; cursor = requireNotNull(parent[cursor]) }
        path.asReversed().forEach(::moveToAdjacent)
    }
    private fun approachAndTouch(tile: Char) {
        val target = read().snapshot.active!!.mechanism.crates[tile.toString()] ?: map().find(tile)
        walkUntil { if (tile == 'S') it == target else distance(it, target) <= 1 }; touchObject(tile)
    }
    private fun moveToAdjacent(destination: GridPoint) {
        val p = read().snapshot.active!!.position
        val input = when (destination) { GridPoint(p.x, p.y - 1) -> DeviceInput.UP; GridPoint(p.x + 1, p.y) -> DeviceInput.RIGHT;
            GridPoint(p.x, p.y + 1) -> DeviceInput.DOWN; GridPoint(p.x - 1, p.y) -> DeviceInput.LEFT; else -> error("Nonadjacent movement $p -> $destination") }
        val matcher = hasTestTag("V4Move-${input.name}"); revealInside(matcher); inside(matcher).performClick()
        waitDevice { it.snapshot.active?.position == destination }; assertEquals(ExpeditionScene.MAP, read().snapshot.scene); movements++
    }
    private fun touchObject(tile: Char) {
        val snapshot = read().snapshot; val target = snapshot.active!!.mechanism.crates[tile.toString()] ?: map().find(tile)
        revealInside(hasTestTag("V4GameBoard"), requireEnabled = false)
        val node = compose.onNodeWithTag("V4GameBoard"); val bounds = node.fetchSemanticsNode().boundsInRoot; val viewport = BoardViewport(bounds.width, bounds.height)
        val point = Offset(viewport.left + (target.x * 48f + 24f) * viewport.scale, viewport.top + (target.y * 48f + 24f) * viewport.scale)
        node.performTouchInput { click(point) }
        waitDevice { it.snapshot.scene == ExpeditionScene.INSPECT && it.snapshot.inspectionSite == tile.toString() }
        touches += buildJsonObject { put("region", snapshot.active!!.expeditionId); put("object", tile.toString()); put("localX", point.x); put("localY", point.y); put("acknowledged", true) }
    }
    private data class Train(val vehicle: GridPoint, val first: GridPoint, val second: GridPoint)
    private fun actualDeliveryPath(): List<GridPoint> {
        val snapshot = read().snapshot; val run = snapshot.active!!; val map = map(); val dock = map.find('H'); val goal = map.find('G')
        val start = Train(run.position, run.mechanism.crates.getValue("X"), run.mechanism.crates.getValue("Y"))
        val queue = ArrayDeque<Train>(); queue.add(start); val parent = linkedMapOf<Train, Train?>(start to null); var end: Train? = null
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (distance(current.first, dock) <= 1 && distance(current.second, dock) <= 1 && distance(current.vehicle, goal) <= 1) { end = current; break }
            neighbors(current.vehicle).forEach { p -> if (p != current.first && p != current.second && reducer.passable(snapshot, map, p)) {
                val next = Train(p, current.vehicle, current.first); if (next !in parent) { parent[next] = current; queue.add(next) }
            } }
        }
        val path = mutableListOf<GridPoint>(); var cursor = end ?: error("The real two-trailer mechanism has no legal delivery route")
        while (cursor != start) { path += cursor.vehicle; cursor = requireNotNull(parent[cursor]) }
        return path.asReversed()
    }
    private fun tilePixels(point: GridPoint): IntArray {
        waitTag("V4DeviceProjection-${read().snapshot.revision}")
        revealInside(hasTestTag("V4GameBoard"), requireEnabled = false)
        val image = compose.onNodeWithTag("V4GameBoard").captureToImage().asAndroidBitmap()
        val viewport = BoardViewport(image.width.toFloat(), image.height.toFloat())
        // A normalized 12x12 sample inside the tile is independent of device density and letterboxing.
        return IntArray(144) { n ->
            val x = (viewport.left + (point.x * 48f + 8f + (n % 12) * 32f / 11) * viewport.scale).toInt().coerceIn(0, image.width - 1)
            val y = (viewport.top + (point.y * 48f + 8f + (n / 12) * 32f / 11) * viewport.scale).toInt().coerceIn(0, image.height - 1)
            image.getPixel(x, y)
        }
    }
    private fun pixelDifference(a: IntArray, b: IntArray): Double = a.indices.sumOf { i ->
        abs(android.graphics.Color.red(a[i]) - android.graphics.Color.red(b[i])) + abs(android.graphics.Color.green(a[i]) - android.graphics.Color.green(b[i])) + abs(android.graphics.Color.blue(a[i]) - android.graphics.Color.blue(b[i]))
    } / (a.size * 3.0 * 255)
    private fun assertCratesPainted(run: ExpeditionRun) {
        listOf("X", "Y").forEach { id ->
            val pixels = tilePixels(run.mechanism.crates.getValue(id))
            assertTrue("Crate $id must be painted at its actual moving position", pixels.count { p ->
                abs(android.graphics.Color.red(p) - 179) < 12 && abs(android.graphics.Color.green(p) - 152) < 12 && abs(android.graphics.Color.blue(p) - 104) < 12
            } >= 12)
        }
    }
    private fun capture(name: String, tag: String = "V4DeviceSurface") {
        waitTag(tag)
        if (tag == "V4DeviceSurface") waitTag("V4DeviceProjection-${read().snapshot.revision}")
        val bitmap = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        FileOutputStream(File(evidence, "$name.png")).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)); it.fd.sync() }
    }
    private fun writeEvidence(final: ExpeditionSnapshot?) {
        val json = buildJsonObject {
            put("status", if (succeeded) "passed" else "failed"); put("profile", profile); put("exactOriginalNamespaceRestored", true)
            put("fixtureBoundary", "One prerequisite-only snapshot written while Activity closed; 9000 synthetic study seconds and six synthetic crystals (two assigned to an already-built warp), old four-region navigation, modules and starting companions. This is NOT evidence of real learning or earning those prerequisites.")
            put("newLocationsPrecompleted", false); put("newRewardsPregranted", false); put("gameplaySnapshotWritesAfterFixture", false)
            put("subsequentMutations", "Actual Activity: rendered map touches, menu/DPAD controls and final phone tool-install button")
            put("movementInputs", movements); put("touches", JsonArray(touches)); put("waterPixelsChangeAsserted", succeeded); put("bothMovingCratePixelsAsserted", succeeded)
            final?.let { s -> put("completedNewRegions", JsonArray(s.completedExpeditions.filter { it >= 5 }.sorted().map(::JsonPrimitive)))
                put("newSideQuestClaims", JsonArray(s.v5!!.sideQuestClaims.sorted().map(::JsonPrimitive))); put("companions", JsonArray(s.base.companions.sorted().map(::JsonPrimitive)))
                put("ownedTools", JsonArray(s.v5!!.ownedTools.sorted().map(::JsonPrimitive))); put("equippedTool", s.v5!!.equippedTool)
                put("endingEnergyUnits", s.v5!!.energy.balanceUnits); put("endingSyntheticStudySeconds", s.v5!!.study.totalEffectiveSeconds)
                put("endingCrystals", s.v5!!.lockResources.balance); put("engineeringSupplies", s.v5!!.engineeringSupplies) }
        }
        FileOutputStream(File(evidence, "new-locations-evidence.json")).use { it.write(json.toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
    }
}
