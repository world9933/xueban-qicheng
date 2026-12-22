package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class ExpeditionReducerTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource("expedition/content.v1.json")!!.readText())
    private val reducer = ExpeditionReducer(content)
    private inner class Game {
        // V3 compatibility fixtures intentionally exercise the archived rules and maps.
        var state = ExpeditionSnapshot("world", "device", "controller", "expedition-demo")
        var tick = 0L
        fun send(kind: ExpeditionActionKind, map: Int? = null, equipment: Equipment? = null, checkpoint: FocusCheckpoint? = null,
            focus: ExpeditionFocusState? = null): ExpeditionReduction {
            val action = ExpeditionAction("action-${state.lastActionSeq + 1}", state.lastActionSeq + 1, state.worldId, kind = kind,
                expeditionId = map, equipment = equipment, checkpoint = checkpoint, focusState = focus)
            return reducer.reduce(state, action).also { state = it.snapshot }
        }
        fun input(button: GameButton, phase: ButtonPhase, time: Long = ++tick): ExpeditionReduction {
            tick = maxOf(tick, time)
            return reducer.reduce(state, ExpeditionAction("action-${state.lastActionSeq + 1}", state.lastActionSeq + 1, state.worldId,
                kind = ExpeditionActionKind.INPUT, button = button, buttonPhase = phase, monotonicMillis = time)).also { state = it.snapshot }
        }
        fun key(button: GameButton): ExpeditionReduction { input(button, ButtonPhase.DOWN); return input(button, ButtonPhase.UP) }
        fun long(button: GameButton): ExpeditionReduction { input(button, ButtonPhase.DOWN); input(button, ButtonPhase.TICK, tick + 600); return input(button, ButtonPhase.UP) }
        fun option(id: String) {
            val options = reducer.menuOptions(state)
            val selected = options.indexOfFirst { it.id == id }
            assertTrue("Option $id exists in ${state.scene}", selected >= 0)
            repeat(Math.floorMod(selected - state.menuIndex, options.size)) { key(GameButton.K3) }
            assertTrue("Option $id accepted", key(GameButton.K2).result.accepted)
        }
        fun ready(seconds: Long = 1200) {
            send(ExpeditionActionKind.SKIP_TUTORIAL)
            send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("focus", seconds, taskTitle = "数学", taskPath = "数学 / 第二章"))
            assertTrue(send(ExpeditionActionKind.SELECT_EXPEDITION, map = 1).result.accepted)
            assertTrue(send(ExpeditionActionKind.ENTER_MAP).result.accepted)
        }
        fun face(direction: Direction) {
            repeat(4) { if ((state.visit?.facing ?: state.active!!.facing) != direction) key(GameButton.K3) }
        }
        fun closeInspection() { if (state.scene == ExpeditionScene.INSPECT) option("close") }
        fun travel(destination: GridPoint) {
            closeInspection()
            val map = reducer.currentMap(state)!!
            val origin = state.visit?.position ?: state.active!!.position
            val queue = ArrayDeque<GridPoint>(); queue.add(origin)
            val parent = mutableMapOf<GridPoint, GridPoint?>(); parent[origin] = null
            while (queue.isNotEmpty() && destination !in parent) {
                val p = queue.removeFirst()
                listOf(GridPoint(p.x, p.y - 1), GridPoint(p.x + 1, p.y), GridPoint(p.x, p.y + 1), GridPoint(p.x - 1, p.y)).forEach { next ->
                    val tile = map.tile(next)
                    val equipment = if (state.visit != null) state.equipped else state.active!!.lockedEquipment
                    val passable = tile != '#' && (tile != 'M' || "TRACKS" in state.milestones) && (tile != 'D' || equipment == Equipment.SEARCHLIGHT)
                    if (next !in parent && passable) { parent[next] = p; queue.add(next) }
                }
            }
            assertTrue("${map.name}: $destination must be reachable", destination in parent)
            val path = mutableListOf<GridPoint>(); var point = destination
            while (point != origin) { path += point; point = parent[point]!! }
            path.asReversed().forEach { next ->
                closeInspection()
                val current = state.visit?.position ?: state.active!!.position
                face(when { next.x > current.x -> Direction.EAST; next.x < current.x -> Direction.WEST; next.y > current.y -> Direction.SOUTH; else -> Direction.NORTH })
                assertTrue(key(GameButton.K2).result.accepted)
                assertEquals(next, state.visit?.position ?: state.active!!.position)
            }
        }
        fun collect(site: Char) { travel(reducer.currentMap(state)!!.find(site)); assertTrue(send(ExpeditionActionKind.COLLECT).result.accepted) }
        fun repair() {
            travel(reducer.currentMap(state)!!.find('G'))
            assertTrue(send(ExpeditionActionKind.START_WIRING).result.accepted)
            val solution = content.template(state.active!!.wiring!!.template).solution
            while (!state.active!!.wiring!!.completed) {
                val wiring = state.active!!.wiring!!
                val cell = wiring.rotatableCells[wiring.selectedIndex]
                if (wiring.orientations[cell] == solution[cell]) key(GameButton.K3) else key(GameButton.K2)
            }
            assertEquals(ExpeditionStatus.REPAIRED, state.active!!.status)
            long(GameButton.K1)
        }
        fun finish() {
            repair()
            if (state.active!!.expeditionId == 4) assertFalse("The chapter souvenir waits for the final return to S", state.chapterSouvenir)
            travel(reducer.currentMap(state)!!.find('S'))
            assertTrue(send(ExpeditionActionKind.RETURN_BASE).result.accepted)
        }
    }

    @Test fun G01_G02_F09_zeroOrdinaryMaterialsCompleteAllFourMapsAndKeepFortyMinutes() {
        val game = Game(); game.ready(7200)
        for (id in 1..4) {
            if (id > 1) { game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = id); game.send(ExpeditionActionKind.ENTER_MAP) }
            game.finish()
        }
        assertEquals(setOf(1, 2, 3, 4), game.state.completedExpeditions)
        assertEquals(setOf("POWER", "TRACKS", "ANTENNA", "TOWER"), game.state.milestones)
        assertEquals(Materials(), game.state.inventory)
        assertTrue(game.state.ownedEquipment.isEmpty())
        assertTrue(game.state.chapterSouvenir)
        assertEquals(ExpeditionScene.ENDING, game.state.scene)
        assertEquals(2400L, game.state.focus.reserveSeconds)
        assertEquals(4800L, game.state.focus.netAllocatedSeconds)
        assertEquals(4, game.state.history.size)
        game.send(ExpeditionActionKind.RETURN_BASE)
        assertFalse(game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 5).result.accepted)
        FocusAccounting.validate(game.state.focus)
    }

    @Test fun F01_F02_F03_F05_fifoCheckpointsSplitExactlyAndDuplicatesDoNotCredit() {
        val game = Game(); game.send(ExpeditionActionKind.SKIP_TUTORIAL); game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 1)
        val math = FocusCheckpoint("math", 300, "task-1", "数学", "数学 / 二章", "课程")
        game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = math)
        game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = math.copy(committedEffectiveSeconds = 720))
        game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("english", 480, taskTitle = "英语"))
        assertEquals(1200L, game.state.active!!.allocatedSeconds)
        assertEquals(0L, game.state.focus.reserveSeconds)
        val before = game.state.focus
        game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = math.copy(committedEffectiveSeconds = 720))
        game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = math)
        assertEquals(before, game.state.focus)
        game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("extra", 1800))
        assertEquals(1800L, game.state.focus.reserveSeconds)
        val continuous = Game(); continuous.send(ExpeditionActionKind.SKIP_TUTORIAL); continuous.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 1)
        continuous.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("single", 1500))
        assertEquals(1200L, continuous.state.active!!.allocatedSeconds)
        assertEquals(300L, continuous.state.focus.reserveSeconds)
        assertEquals(listOf("数学 / 二章", "数学 / 二章", ""), before.allocations.map { it.source.taskPath })
    }

    @Test fun F07_refundAuditRestoresOriginalFifoOrderAndPreservesSources() {
        val game = Game(); game.send(ExpeditionActionKind.SKIP_TUTORIAL)
        game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("old", 900, taskTitle = "原任务", taskPath = "旧路径"))
        game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 1)
        game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("new", 600, taskTitle = "新任务"))
        val firstRun = game.state.active!!.runId
        game.send(ExpeditionActionKind.CANCEL_PREPARATION)
        assertEquals(1500L, game.state.focus.reserveSeconds)
        assertEquals(0L, game.state.focus.netAllocatedSeconds)
        assertEquals(2, game.state.focus.allocations.count { it.refundOf != null })
        assertEquals(0L, FocusAccounting.allocated(game.state.focus, firstRun))
        game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 1)
        val used = game.state.focus.allocations.filter { it.runId == game.state.active!!.runId }
        assertEquals(listOf("old", "new"), used.map { it.source.sessionId })
        assertEquals(listOf(900L, 300L), used.map { it.seconds })
        val before = game.state.focus
        assertEquals("SESSION_SOURCE_CHANGED", game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("old", 901, taskTitle = "改名后")).result.code)
        assertEquals(before, game.state.focus)
    }

    @Test fun F04_F06_F10_focusPauseRecoveryResultBlockAllGameOperationsButCheckpointContinues() {
        val game = Game(); game.send(ExpeditionActionKind.SKIP_TUTORIAL); game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 1)
        for (phase in listOf(ExpeditionFocusState.FOCUSING, ExpeditionFocusState.PAUSED, ExpeditionFocusState.RECOVERY, ExpeditionFocusState.RESULT)) {
            assertTrue(game.send(ExpeditionActionKind.SET_FOCUS_STATE, focus = phase).result.accepted)
            val before = game.state.active
            assertEquals("FOCUS_BLOCKED", game.send(ExpeditionActionKind.ENTER_MAP).result.code)
            assertEquals(before, game.state.active)
            assertEquals("FOCUS_BLOCKED", game.key(GameButton.K2).result.code)
        }
        game.send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("confirmed", 1500))
        assertEquals(ExpeditionStatus.READY, game.state.active!!.status)
        assertEquals(ExpeditionFocusState.RESULT, game.state.focusState)
        assertEquals(ExpeditionScene.BASE, game.state.scene)
        game.send(ExpeditionActionKind.SET_FOCUS_STATE, focus = ExpeditionFocusState.REST)
        assertTrue(game.send(ExpeditionActionKind.ENTER_MAP).result.accepted)
        assertEquals(1500L, game.state.focus.totalCreditedSeconds)
    }

    @Test fun G03_G07_G08_rackAndSearchlightCreateDifferentFiniteChoices() {
        val rack = Game(); rack.ready(2400); rack.collect('A'); rack.finish()
        assertTrue(rack.send(ExpeditionActionKind.CRAFT, equipment = Equipment.RACK).result.accepted)
        assertEquals(Materials(), rack.state.inventory)
        assertEquals("ALREADY_OWNED", rack.send(ExpeditionActionKind.CRAFT, equipment = Equipment.RACK).result.code)
        rack.send(ExpeditionActionKind.EQUIP, equipment = Equipment.RACK)
        rack.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 2); rack.send(ExpeditionActionKind.ENTER_MAP)
        rack.collect('B'); rack.repair(); rack.collect('A')
        assertEquals(4, rack.state.active!!.cargo.units)
        assertEquals(0, rack.state.active!!.collectionsRemaining)
        rack.travel(content.map(2).find('C'))
        assertEquals("COLLECTION_LIMIT", rack.send(ExpeditionActionKind.COLLECT).result.code)
        rack.travel(GridPoint(6, 5)); rack.closeInspection(); rack.face(Direction.EAST)
        assertEquals("SEARCHLIGHT_REQUIRED", rack.key(GameButton.K2).result.code)

        val light = Game(); light.ready(2400); light.collect('B'); light.collect('C'); light.finish()
        light.send(ExpeditionActionKind.CRAFT, equipment = Equipment.SEARCHLIGHT)
        light.send(ExpeditionActionKind.EQUIP, equipment = Equipment.SEARCHLIGHT)
        light.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 2); light.send(ExpeditionActionKind.ENTER_MAP)
        light.collect('B'); light.repair(); light.travel(content.map(2).find('D'))
        val before = light.state.active!!
        assertEquals("CARGO_FULL", light.send(ExpeditionActionKind.COLLECT).result.code)
        assertEquals(before, light.state.active)
        assertTrue(light.state.archives.isEmpty())
        assertEquals(3, reducer.capacity(light.state.active!!))
    }

    @Test fun G04_tracksImmediatelyOpenMudAndGRemainsReachableBeforeInstallation() {
        val game = Game(); game.ready(2400); game.finish()
        game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 2); game.send(ExpeditionActionKind.ENTER_MAP)
        game.travel(content.map(2).find('G')); game.closeInspection(); game.face(Direction.EAST)
        assertEquals("TRACKS_REQUIRED", game.key(GameButton.K2).result.code)
        assertEquals(GridPoint(3, 3), game.state.active!!.position)
        game.repair(); game.face(Direction.EAST)
        assertTrue(game.key(GameButton.K2).result.accepted)
        assertEquals(GridPoint(4, 3), game.state.active!!.position)
    }

    @Test fun darkSiteCollectsWholeBundleAndArchiveOnceWithoutTakingCorePartSpace() {
        val game = Game(); game.ready(2400); game.collect('B'); game.collect('C'); game.finish()
        game.send(ExpeditionActionKind.CRAFT, equipment = Equipment.SEARCHLIGHT)
        game.send(ExpeditionActionKind.EQUIP, equipment = Equipment.SEARCHLIGHT)
        game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 2); game.send(ExpeditionActionKind.ENTER_MAP)
        game.repair(); game.collect('D')
        assertEquals(Materials(alloy = 1, lens = 1), game.state.active!!.cargo)
        assertEquals(1, game.state.active!!.collectionsRemaining)
        assertEquals(setOf("河岸维护员的笔记"), game.state.archives)
        assertEquals("ALREADY_COLLECTED", game.send(ExpeditionActionKind.COLLECT).result.code)
        assertFalse(game.state.active!!.keyPartAcquired)
        assertEquals(ExpeditionStatus.REPAIRED, game.state.active!!.status)
    }

    @Test fun G05_signalUsesWalkableDistanceInsteadOfStraightLine() {
        val game = Game(); game.ready(4800)
        repeat(3) { index -> if (index > 0) { game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = index + 1); game.send(ExpeditionActionKind.ENTER_MAP) }; game.finish() }
        game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 4); game.send(ExpeditionActionKind.ENTER_MAP)
        assertEquals(11, reducer.signalDistance(game.state))
        assertEquals("弱", reducer.signal(game.state))
        game.travel(GridPoint(4, 3)); game.closeInspection()
        // G is two columns away, but the wall forces a six-step route through the south.
        assertEquals(6, reducer.signalDistance(game.state))
        assertEquals("中", reducer.signal(game.state))
        game.travel(GridPoint(6, 4))
        assertEquals(1, reducer.signalDistance(game.state))
        assertEquals("强", reducer.signal(game.state))
    }

    @Test fun G06_onlyRealWireConnectionsPowerTheOutput() {
        content.maps.forEach { map ->
            val initial = content.initialWiring(map.id)
            assertFalse(reducer.connected(initial))
            val solution = initial.copy(orientations = content.template(initial.template).solution)
            assertTrue(reducer.connected(solution))
            assertEquals((0..5).toSet(), reducer.poweredCells(solution))
            for (cell in 0..5) {
                val broken = solution.copy(orientations = solution.orientations.mapIndexed { i, v -> if (i == cell) (v + 1) % 4 else v })
                assertFalse("${map.id}: broken cell $cell", reducer.connected(broken))
            }
        }
    }

    @Test fun G09_G10_F08_savedFieldAndReadonlyVisitNeverRefundOrRefresh() {
        val game = Game(); game.ready(); game.collect('B'); game.travel(content.map(1).find('G')); game.send(ExpeditionActionKind.START_WIRING)
        game.key(GameButton.K2); game.key(GameButton.K3)
        val before = game.state.active
        game.long(GameButton.K2)
        assertEquals(ExpeditionScene.PAUSE, game.state.scene)
        game.send(ExpeditionActionKind.RETURN_BASE)
        assertEquals("ALREADY_ENTERED", game.send(ExpeditionActionKind.CANCEL_PREPARATION).result.code)
        assertEquals("EQUIPMENT_LOCKED", game.send(ExpeditionActionKind.EQUIP).result.code)
        game.state = ExpeditionContent.json.decodeFromString(ExpeditionContent.json.encodeToString(game.state))
        game.send(ExpeditionActionKind.RESUME)
        assertEquals(ExpeditionScene.WIRING, game.state.scene)
        assertEquals(before, game.state.active)
        assertEquals(1200L, game.state.focus.netAllocatedSeconds)
        game.long(GameButton.K1); game.finish()
        val inventory = game.state.inventory
        val completed = game.state.history
        game.send(ExpeditionActionKind.VISIT, map = 1)
        game.travel(content.map(1).find('B'))
        assertEquals("READ_ONLY_VISIT", game.send(ExpeditionActionKind.COLLECT).result.code)
        game.send(ExpeditionActionKind.RETURN_BASE)
        assertEquals(inventory, game.state.inventory)
        assertEquals(completed, game.state.history)
    }

    @Test fun D02_D03_D05_D06_actionDedupeAndCompatibilityNeverReplayRewards() {
        val game = Game(); game.ready(); game.travel(content.map(1).find('A'))
        val action = ExpeditionAction("collect-once", game.state.lastActionSeq + 1, game.state.worldId, kind = ExpeditionActionKind.COLLECT)
        val result = reducer.reduce(game.state, action)
        assertTrue(result.result.accepted)
        val duplicate = reducer.reduce(result.snapshot, action)
        assertEquals(result.snapshot, duplicate.snapshot)
        assertEquals(result.result, duplicate.result)
        assertTrue(duplicate.effects.isEmpty())
        assertEquals("ACTION_PAYLOAD_MISMATCH", reducer.reduce(result.snapshot, action.copy(kind = ExpeditionActionKind.RETURN_BASE)).result.code)
        assertEquals("ACTION_SEQ_GAP", reducer.reduce(result.snapshot, action.copy(actionId = "gap", localActionSeq = action.localActionSeq + 2)).result.code)
        val unsupported = result.snapshot.copy(rulesVersion = 99)
        assertEquals(unsupported, reducer.reduce(unsupported, action).snapshot)
        assertEquals("INCOMPATIBLE_VERSION", reducer.reduce(unsupported, action).result.code)
    }

    @Test fun D02_D03_duplicateCraftAndCompletedInstallationNeverSpendOrAwardAgainAfterReload() {
        val game = Game(); game.ready(2400); game.collect('A'); game.finish()
        val inventoryBeforeCraft = game.state.inventory
        val cost = content.recipes.single { it.equipment == Equipment.RACK }.cost
        val craftAction = ExpeditionAction("craft-rack-once", game.state.lastActionSeq + 1, game.state.worldId,
            kind = ExpeditionActionKind.CRAFT, equipment = Equipment.RACK)
        val crafted = reducer.reduce(game.state, craftAction)
        assertTrue(crafted.result.accepted)
        assertEquals(listOf("CRAFTED"), crafted.effects)
        assertEquals(inventoryBeforeCraft - cost, crafted.snapshot.inventory)
        assertEquals(setOf(Equipment.RACK), crafted.snapshot.ownedEquipment)
        game.state = ExpeditionContent.json.decodeFromString(ExpeditionContent.json.encodeToString(crafted.snapshot))
        val craftRetry = reducer.reduce(game.state, craftAction)
        assertEquals(crafted.result, craftRetry.result)
        assertEquals(game.state, craftRetry.snapshot)
        assertTrue(craftRetry.effects.isEmpty())
        val newCraftAttempt = game.send(ExpeditionActionKind.CRAFT, equipment = Equipment.RACK)
        assertEquals("ALREADY_OWNED", newCraftAttempt.result.code)
        assertFalse(newCraftAttempt.result.accepted)
        assertTrue(newCraftAttempt.effects.isEmpty())
        assertEquals(crafted.snapshot.inventory, game.state.inventory)
        assertEquals(crafted.snapshot.ownedEquipment, game.state.ownedEquipment)

        game.send(ExpeditionActionKind.EQUIP, equipment = Equipment.RACK)
        game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 2)
        game.send(ExpeditionActionKind.ENTER_MAP)
        game.collect('B')
        game.travel(content.map(2).find('G'))
        assertTrue(game.send(ExpeditionActionKind.START_WIRING).result.accepted)
        val milestoneBefore = game.state.milestones
        val inventoryBeforeInstall = game.state.inventory
        val cargoBeforeInstall = game.state.active!!.cargo
        var installAction: ExpeditionAction? = null
        var installedResult: LocalActionResult? = null
        var rotations = 0
        val solution = content.template(game.state.active!!.wiring!!.template).solution
        while (!game.state.active!!.wiring!!.completed) {
            check(++rotations <= 48) { "The wiring fixture must complete with bounded real rotations" }
            val wiring = game.state.active!!.wiring!!
            val cell = wiring.rotatableCells[wiring.selectedIndex]
            if (wiring.orientations[cell] == solution[cell]) game.key(GameButton.K3)
            else {
                val action = ExpeditionAction("installation-${game.state.lastActionSeq + 1}", game.state.lastActionSeq + 1,
                    game.state.worldId, kind = ExpeditionActionKind.ROTATE_WIRE)
                val result = reducer.reduce(game.state, action)
                assertTrue(result.result.accepted)
                game.state = result.snapshot
                if ("MODULE_INSTALLED" in result.effects) {
                    assertNull("Only the completing rotation may install the module", installAction)
                    installAction = action; installedResult = result.result
                    assertEquals(listOf("WIRES_POWERED", "MODULE_INSTALLED"), result.effects)
                }
            }
        }
        val installed = game.state
        assertNotNull(installAction)
        assertEquals(ExpeditionStatus.REPAIRED, installed.active!!.status)
        assertFalse(installed.active!!.keyPartAcquired)
        assertEquals(milestoneBefore + content.map(2).milestone, installed.milestones)
        assertEquals(inventoryBeforeInstall, installed.inventory)
        assertEquals(cargoBeforeInstall, installed.active!!.cargo)
        game.state = ExpeditionContent.json.decodeFromString(ExpeditionContent.json.encodeToString(installed))
        val installRetry = reducer.reduce(game.state, requireNotNull(installAction))
        assertEquals(installedResult, installRetry.result)
        assertEquals(installed, installRetry.snapshot)
        assertTrue(installRetry.effects.isEmpty())

        fun assertNoInstallationChanges(result: ExpeditionReduction) {
            assertTrue("A repeat attempt must not emit another installation or reward effect", result.effects.isEmpty())
            assertEquals(installed.active, result.snapshot.active)
            assertEquals(installed.inventory, result.snapshot.inventory)
            assertEquals(installed.ownedEquipment, result.snapshot.ownedEquipment)
            assertEquals(installed.milestones, result.snapshot.milestones)
            assertEquals(installed.archives, result.snapshot.archives)
            assertEquals(installed.chapterSouvenir, result.snapshot.chapterSouvenir)
            assertEquals(installed.focus, result.snapshot.focus)
        }
        val freshRotation = game.send(ExpeditionActionKind.ROTATE_WIRE)
        assertFalse(freshRotation.result.accepted)
        assertEquals("ALREADY_REPAIRED", freshRotation.result.code)
        assertNoInstallationChanges(freshRotation)
        game.long(GameButton.K1)
        assertEquals(ExpeditionScene.MAP, game.state.scene)
        val reopenInstallation = game.send(ExpeditionActionKind.START_WIRING)
        assertTrue(reopenInstallation.result.accepted)
        assertEquals(ExpeditionScene.WIRING, reopenInstallation.snapshot.scene)
        assertNoInstallationChanges(reopenInstallation)
        val rotationAfterReopen = game.send(ExpeditionActionKind.ROTATE_WIRE)
        assertEquals("ALREADY_REPAIRED", rotationAfterReopen.result.code)
        assertNoInstallationChanges(rotationAfterReopen)
    }

    @Test fun longPressTriggersExactlyOnceAndNeverFallsThroughToShortConfirm() {
        val game = Game(); game.ready()
        val before = game.state.active
        game.input(GameButton.K2, ButtonPhase.DOWN, 100)
        game.input(GameButton.K2, ButtonPhase.TICK, 699)
        assertEquals(ExpeditionScene.MAP, game.state.scene)
        game.input(GameButton.K2, ButtonPhase.TICK, 700)
        assertEquals(ExpeditionScene.PAUSE, game.state.scene)
        game.input(GameButton.K2, ButtonPhase.TICK, 1000)
        game.input(GameButton.K2, ButtonPhase.UP, 1100)
        assertEquals(ExpeditionScene.PAUSE, game.state.scene)
        assertEquals(before, game.state.active)
        game.option("resume")
        assertEquals(ExpeditionScene.MAP, game.state.scene)
    }

    @Test fun tutorialIsPlayableAndRepeatableWithoutEconomicOrMainlineRewards() {
        val game = Game()
        game.option("tutorial")
        game.key(GameButton.K2); game.key(GameButton.K2); game.key(GameButton.K2)
        assertNotNull(game.state.tutorial.wiring)
        while (game.state.scene == ExpeditionScene.TUTORIAL) {
            val wiring = game.state.tutorial.wiring!!
            val cell = wiring.rotatableCells[wiring.selectedIndex]
            if (wiring.orientations[cell] == content.template(wiring.template).solution[cell]) game.key(GameButton.K3) else game.key(GameButton.K2)
        }
        assertTrue(game.state.tutorial.completed)
        assertEquals(Materials(), game.state.inventory)
        assertTrue(game.state.milestones.isEmpty())
        assertTrue(game.state.history.isEmpty())
        assertEquals(0L, game.state.focus.totalCreditedSeconds)
        game.option("tutorial"); game.long(GameButton.K1)
        assertEquals(ExpeditionScene.BASE, game.state.scene)
        assertTrue(game.state.history.isEmpty())
    }

    @Test fun baseShowsThreePrimaryEntriesAndWorkshopUsesTheSameThreeKeys() {
        val game = Game(); game.ready(); game.collect('A'); game.finish()
        assertEquals(BaseMenu.MAIN, game.state.baseMenu)
        assertEquals(listOf("expedition", "workshop", "archive", "tutorial"), reducer.menuOptions(game.state).map { it.id })
        game.option("workshop")
        assertEquals(ExpeditionScene.BASE, game.state.scene)
        assertEquals(BaseMenu.WORKSHOP, game.state.baseMenu)
        game.option("craft:RACK")
        game.option("equip:RACK")
        assertEquals(Equipment.RACK, game.state.equipped)
        assertEquals(Materials(), game.state.inventory)
        game.long(GameButton.K1)
        assertEquals(BaseMenu.MAIN, game.state.baseMenu)
        assertEquals(0, game.state.menuIndex)
        assertEquals(Equipment.RACK, game.state.equipped)
        assertNull(game.state.input.hold)
    }

    @Test fun archiveSubmenuReadsDiscoveredStoryAndRestoresItsSelection() {
        val game = Game(); game.ready(2400); game.collect('B'); game.collect('C'); game.finish()
        game.send(ExpeditionActionKind.CRAFT, equipment = Equipment.SEARCHLIGHT)
        game.send(ExpeditionActionKind.EQUIP, equipment = Equipment.SEARCHLIGHT)
        game.send(ExpeditionActionKind.SELECT_EXPEDITION, map = 2); game.send(ExpeditionActionKind.ENTER_MAP)
        game.repair(); game.collect('D'); game.finish()
        game.option("archive")
        assertEquals(BaseMenu.ARCHIVE, game.state.baseMenu)
        assertTrue(reducer.menuOptions(game.state).any { it.id == "visit:2" })
        val inventory = game.state.inventory
        game.option("read:河岸维护员的笔记")
        assertEquals(content.archiveTexts.getValue("河岸维护员的笔记"), game.state.message)
        assertTrue(content.archiveTexts.values.all { it.length <= 80 })
        val restored = ExpeditionContent.json.decodeFromString<ExpeditionSnapshot>(ExpeditionContent.json.encodeToString(game.state))
        assertEquals(BaseMenu.ARCHIVE, restored.baseMenu)
        assertEquals(game.state.menuIndex, restored.menuIndex)
        assertEquals(inventory, restored.inventory)
        game.state = restored
        game.long(GameButton.K1)
        assertEquals(BaseMenu.MAIN, game.state.baseMenu)
        game.option("expedition")
        assertEquals(BaseMenu.EXPEDITION, game.state.baseMenu)
        game.option("select:3")
        assertEquals(ExpeditionStatus.PREPARING, game.state.active!!.status)
        game.option("cancel")
        assertEquals(BaseMenu.MAIN, game.state.baseMenu)
        assertNull(game.state.active)
    }
}
