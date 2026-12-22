package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

/** Real semantic movement and object interactions; no teleports or injected solved flags in campaign tests. */
class V4EngineTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource("expedition/content.v1.json")!!.readText())
    private val reducer = ExpeditionReducer(content)

    private inner class Game(var state: ExpeditionSnapshot = reducer.newWorld("world", "device", "controller", "expedition-demo")) {
        fun send(kind: ExpeditionActionKind, id: Int? = null, target: String? = null, input: DeviceInput? = null, option: String? = null,
            checkpoint: FocusCheckpoint? = null, type: CommissionType? = null, item: String? = null, slot: Int? = null,
            equipment: Equipment? = null, focusState: ExpeditionFocusState? = null): ExpeditionReduction {
            val seq = state.lastActionSeq + 1
            return reducer.reduce(state, ExpeditionAction("a-$seq", seq, state.worldId, state.worldEpoch, kind, expeditionId = id,
                targetId = target, deviceInput = input, optionId = option, checkpoint = checkpoint, commissionType = type, itemId = item,
                slot = slot, equipment = equipment, focusState = focusState)).also { state = it.snapshot }
        }
        fun accepted(result: ExpeditionReduction) { assertTrue("${result.result.code}: ${result.snapshot.message}", result.result.accepted) }
        fun key(input: DeviceInput) { accepted(send(ExpeditionActionKind.DEVICE_INPUT, input = input)) }
        fun close() { if (state.scene == ExpeditionScene.INSPECT) key(DeviceInput.BACK) }
        fun reload() { state = ExpeditionContent.json.decodeFromString(ExpeditionContent.json.encodeToString(state)) }
        fun credit(seconds: Long, session: String = "study") { accepted(send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint(session, seconds, "task", "数学复习", "数学 / 第一章", "课程", "occurrence-1"))) }
        fun skip() { accepted(send(ExpeditionActionKind.SKIP_TUTORIAL)) }
        fun open(id: Int) { accepted(send(ExpeditionActionKind.SELECT_EXPEDITION, id = id)); accepted(send(ExpeditionActionKind.OPEN_REGION, id = id)) }
        fun map() = requireNotNull(reducer.currentMap(state))
        fun route(destination: GridPoint) {
            close()
            val run = requireNotNull(state.active)
            val origin = run.position
            if (origin == destination) return
            val queue = ArrayDeque<GridPoint>(); queue.add(origin)
            val parent = mutableMapOf<GridPoint, GridPoint?>(); parent[origin] = null
            while (queue.isNotEmpty() && destination !in parent) {
                val current = queue.removeFirst()
                neighbors(current).forEach { next ->
                    if (next !in parent && reducer.passable(state, map(), next) && next !in run.mechanism.crates.values) { parent[next] = current; queue.add(next) }
                }
            }
            assertTrue("${map().name}: no route $origin -> $destination; ${run.mechanism}", destination in parent)
            val path = mutableListOf<GridPoint>(); var next = destination
            while (next != origin) { path += next; next = requireNotNull(parent[next]) }
            path.asReversed().forEach { point ->
                val before = requireNotNull(state.active).position
                key(inputFor(before, point))
                assertEquals(point, state.active?.position)
                assertEquals("Crossing an object must never auto-inspect", ExpeditionScene.MAP, state.scene)
            }
        }
        fun go(site: Char) = route(map().find(site))
        fun mechanism(site: Char, command: String) {
            go(site); accepted(send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.INTERACT, target = site.toString()))
            assertEquals(site.toString(), state.inspectionSite)
            accepted(send(ExpeditionActionKind.MECHANISM, target = command))
        }
        fun collect(site: Char) { go(site); accepted(send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.INTERACT, target = site.toString())); accepted(send(ExpeditionActionKind.COLLECT)); close() }
        fun finish() { close(); go('S'); accepted(send(ExpeditionActionKind.RETURN_BASE)); assertNull(state.active) }
        fun tow(crateId: String, destination: GridPoint? = null, exact: Boolean = false) {
            close()
            val crate = state.active!!.mechanism.crates.getValue(crateId)
            val reachable = mutableSetOf(state.active!!.position)
            val walking = ArrayDeque<GridPoint>(); walking.add(state.active!!.position)
            while (walking.isNotEmpty()) neighbors(walking.removeFirst()).forEach { p ->
                if (reducer.passable(state, map(), p) && p !in state.active!!.mechanism.crates.values && reachable.add(p)) walking.add(p)
            }
            val candidates = neighbors(crate).filter { it in reachable }
            // Search player/crate positions, including actual towing movement. Other cargo remains a collision obstacle.
            data class PairState(val player: GridPoint, val cargo: GridPoint)
            var solution: Pair<GridPoint, List<GridPoint>>? = null
            for (start in candidates) {
                val origin = PairState(start, crate)
                val queue = ArrayDeque<PairState>(); queue.add(origin)
                val parent = mutableMapOf<PairState, PairState?>(); parent[origin] = null
                var end: PairState? = null
                while (queue.isNotEmpty() && parent.size < 12000) {
                    val current = queue.removeFirst()
                    if (current.cargo != crate && (destination == null || if (exact) current.cargo == destination else distance(current.cargo, destination) <= 1)) { end = current; break }
                    neighbors(current.player).forEach { next ->
                        val otherCrates = state.active!!.mechanism.crates.filterKeys { it != crateId }.values
                        if (next != current.cargo && next !in otherCrates && reducer.passable(state, map(), next)) {
                            val candidate = PairState(next, current.player)
                            if (candidate !in parent) { parent[candidate] = current; queue.add(candidate) }
                        }
                    }
                }
                if (end != null) {
                    val points = mutableListOf<GridPoint>(); var current = end
                    while (current != origin) { points += requireNotNull(current).player; current = parent[current] }
                    solution = start to points.asReversed(); break
                }
            }
            assertNotNull("${map().name}: towing $crateId to $destination must have a solution", solution)
            val (start, steps) = requireNotNull(solution)
            route(start)
            // Direct target is still proximity-checked by the reducer. A focused object needn't be under the vehicle.
            val run = state.active!!
            val facing = directionFor(run.position, crate)
            // Face via a blocked step toward the crate; no movement or hidden state injection.
            send(ExpeditionActionKind.DEVICE_INPUT, input = inputFor(run.position, crate))
            assertEquals(facing, state.active!!.facing)
            key(DeviceInput.INTERACT)
            assertEquals(crateId, state.inspectionSite)
            accepted(send(ExpeditionActionKind.MECHANISM, target = "attach")); close()
            steps.forEach { point -> key(inputFor(state.active!!.position, point)) }
            // Drop using the semantic interaction toward the trailing crate.
            val trailing = state.active!!.mechanism.crates.getValue(crateId)
            send(ExpeditionActionKind.DEVICE_INPUT, input = inputFor(state.active!!.position, trailing))
            key(DeviceInput.INTERACT)
            accepted(send(ExpeditionActionKind.MECHANISM, target = "attach")); close()
            assertNull(state.active!!.mechanism.attachedCrate)
        }
        fun completeRegion(id: Int, routeName: String = "default") {
            when (id) {
                1 -> {
                    if (routeName == "power") mechanism('p', "power:tools") else { mechanism('e', "emergency"); accepted(send(ExpeditionActionKind.MECHANISM, target = "emergency")) }
                    mechanism('G', "goal")
                    assertTrue("POWER" in state.milestones)
                    assertEquals(ExpeditionStatus.EXPLORING, state.active!!.status)
                    tow("X")
                }
                2 -> {
                    mechanism('G', "goal")
                    mechanism('v', if (routeName == "bridge") "bridge" else "drain")
                    go('M')
                    mechanism('h', "rescue")
                }
                3 -> {
                    mechanism('n', "antenna"); mechanism('1', "scan"); mechanism('2', "scan")
                    mechanism('n', "locate:6:3")
                    mechanism('f', "plant_sample")
                    mechanism('G', "goal")
                }
                4 -> {
                    mechanism('p', "power:lift"); go('l')
                    mechanism('p', "power:receiver")
                    mechanism('p', "power:lift")
                    mechanism('p', "power:tower")
                    tow("X")
                    go('M'); mechanism('1', "scan"); mechanism('2', "scan"); mechanism('G', "goal")
                }
            }
            assertEquals("${map().name} objective completes through mechanics", ExpeditionStatus.REPAIRED, state.active!!.status)
        }
    }
    private fun neighbors(p: GridPoint) = listOf(p.copy(y = p.y - 1), p.copy(x = p.x + 1), p.copy(y = p.y + 1), p.copy(x = p.x - 1))
    private fun distance(a: GridPoint, b: GridPoint) = kotlin.math.abs(a.x - b.x) + kotlin.math.abs(a.y - b.y)
    private fun directionFor(a: GridPoint, b: GridPoint) = when { b.x > a.x -> Direction.EAST; b.x < a.x -> Direction.WEST; b.y > a.y -> Direction.SOUTH; else -> Direction.NORTH }
    private fun inputFor(a: GridPoint, b: GridPoint) = when (directionFor(a, b)) { Direction.NORTH -> DeviceInput.UP; Direction.EAST -> DeviceInput.RIGHT; Direction.SOUTH -> DeviceInput.DOWN; Direction.WEST -> DeviceInput.LEFT }

    @Test fun studyBanksBeforeSelectionAndOpeningIsAtomicAndPermanent() {
        val game = Game(); game.skip(); game.credit(7237)
        assertEquals(7237L, game.state.focus.reserveSeconds)
        game.accepted(game.send(ExpeditionActionKind.SELECT_EXPEDITION, id = 1))
        assertNull(game.state.active)
        assertEquals(7237L, game.state.focus.reserveSeconds)
        val seq = game.state.lastActionSeq + 1
        val open = ExpeditionAction("confirmed-open", seq, game.state.worldId, kind = ExpeditionActionKind.OPEN_REGION, expeditionId = 1)
        val opened = reducer.reduce(game.state, open)
        assertTrue(opened.result.accepted)
        game.state = opened.snapshot
        game.reload()
        val retried = reducer.reduce(game.state, open)
        assertEquals(opened.result, retried.result)
        assertEquals(6037L, retried.snapshot.focus.reserveSeconds)
        assertEquals(setOf(1), game.state.regionAccess)
        game.finish()
        game.accepted(game.send(ExpeditionActionKind.VISIT, id = 1))
        assertEquals(6037L, game.state.focus.reserveSeconds)
        assertEquals("occurrence-1", game.state.focus.allocations.single().source.occurrenceId)
        FocusAccounting.validate(game.state.focus)
    }

    @Test fun freePrologueCannotBeCompletedBeforeActuallyOpeningTheGate() {
        val game = Game(); game.accepted(game.send(ExpeditionActionKind.TUTORIAL))
        assertEquals(RunKind.PROLOGUE, game.state.active!!.kind)
        val map = game.map()
        val reachable = mutableSetOf(game.state.active!!.position)
        val queue = ArrayDeque<GridPoint>(); queue.add(game.state.active!!.position)
        while (queue.isNotEmpty()) neighbors(queue.removeFirst()).forEach { p -> if (reducer.passable(game.state, map, p) && reachable.add(p)) queue.add(p) }
        assertFalse("The trapped companion is physically behind the only closed gate", map.find('G') in reachable)
        assertFalse(map.find('g') in reachable)
        game.go('e'); game.accepted(game.send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.INTERACT, target = "e"))
        assertFalse(game.send(ExpeditionActionKind.MECHANISM, target = "emergency").result.accepted)
        assertEquals("HANDLE_REQUIRED", game.state.receipts.last().result.code)
        assertFalse(game.state.tutorial.completed)
        assertTrue(game.state.base.companions.isEmpty())
    }

    @Test fun prologueEmergencyAndPowerBothRescueWithoutFocusOrMaterialAwards() {
        for (route in listOf("emergency", "power")) {
            val game = Game(); game.accepted(game.send(ExpeditionActionKind.TUTORIAL))
            if (route == "emergency") { game.mechanism('h', "take_handle"); game.mechanism('e', "emergency"); game.accepted(game.send(ExpeditionActionKind.MECHANISM, target = "emergency")) }
            else { game.mechanism('f', "take_cell"); game.mechanism('p', "power:lights") }
            game.mechanism('G', "goal")
            assertTrue("yaya_following" in game.state.active!!.mechanism.flags)
            assertFalse("Companion is only permanent after returning home", "yaya" in game.state.base.companions)
            game.finish()
            assertNull(game.state.active)
            assertTrue("yaya" in game.state.base.companions)
            assertTrue("workshop_lights" in game.state.base.facilities)
            assertTrue("prologue_rescue" in game.state.base.memories)
            assertEquals(0L, game.state.focus.totalCreditedSeconds)
            assertEquals(Materials(), game.state.inventory)
            val base = game.state.base
            game.accepted(game.send(ExpeditionActionKind.TUTORIAL))
            game.mechanism('f', "take_cell"); game.mechanism('p', "power:lights"); game.mechanism('G', "goal"); game.finish()
            assertEquals(base, game.state.base)
            assertEquals(0L, game.state.focus.totalCreditedSeconds)
        }
    }

    @Test fun allFourRegionsRequireDifferentAbilitiesAndPersistFunctionalBaseChanges() {
        val game = Game(); game.skip(); game.credit(7200)
        for (id in 1..4) {
            game.open(id); game.completeRegion(id)
            game.reload()
            assertEquals(ExpeditionStatus.REPAIRED, game.state.active!!.status)
            game.finish()
        }
        assertEquals(setOf(1, 2, 3, 4), game.state.completedExpeditions)
        assertTrue(game.state.milestones.containsAll(setOf("POWER", "TOW", "TRACKS", "ANTENNA", "TOWER")))
        assertTrue(game.state.base.facilities.containsAll(setOf("workshop", "greenhouse", "signal", "tower")))
        assertTrue("maintenance" in game.state.base.companions)
        assertTrue(game.state.base.unlockedPlants.containsAll(setOf("glow_moss", "echo_fern", "star_flower")))
        assertTrue("tower_reply" in game.state.base.memories)
        assertEquals(2400L, game.state.focus.reserveSeconds)
        assertEquals(Materials(), game.state.inventory)
    }

    @Test fun powerRouteAndBridgeRouteArePlayableAlternatives() {
        val game = Game(); game.skip(); game.credit(3600)
        game.open(1); game.completeRegion(1, "power"); game.finish()
        game.open(2); game.completeRegion(2, "bridge")
        assertTrue("bridge_crossed" in game.state.active!!.mechanism.flags)
        assertFalse("drained" in game.state.active!!.mechanism.flags)
    }

    @Test fun forestOffersMeasuredLocationOrPoweredDirectionalRelayWithoutRevealingTheReceiver() {
        for (route in listOf("measure", "relay")) {
            val game = Game(); game.skip(); game.credit(7200)
            for (id in 1..2) { game.open(id); game.completeRegion(id); game.finish() }
            game.open(3)
            assertFalse(V4Content.targetVisible(game.state.active))
            game.go('G')
            assertFalse(game.send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.INTERACT, target = "G").result.accepted)
            assertEquals("TARGET_UNLOCATED", game.state.receipts.last().result.code)
            game.mechanism('n', "antenna")
            val energy = game.state.focus.reserveSeconds
            if (route == "measure") {
                game.mechanism('1', "scan"); game.mechanism('2', "scan")
                assertFalse("Recording points alone does not choose the receiver", V4Content.targetVisible(game.state.active))
                game.go('n'); game.accepted(game.send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.INTERACT, target = "n"))
                val offered = reducer.menuOptions(game.state).filter { it.id.startsWith("mechanism:locate:") }
                assertEquals(3, offered.size)
                assertFalse(game.send(ExpeditionActionKind.MECHANISM, target = "locate:5:2").result.accepted)
                assertEquals("SIGNAL_MISMATCH", game.state.receipts.last().result.code)
                assertFalse(V4Content.targetVisible(game.state.active))
                game.accepted(game.send(ExpeditionActionKind.SELECT_OPTION, option = "mechanism:locate:6:3"))
                assertTrue(game.state.active!!.mechanism.poweredSystems.isEmpty())
            } else {
                game.mechanism('p', "power:receiver")
                game.mechanism('r', "align:WEST")
                assertEquals(Direction.WEST, V4Content.relayDirection(game.state.active!!.mechanism))
                assertFalse(V4Content.targetVisible(game.state.active))
                game.accepted(game.send(ExpeditionActionKind.SELECT_OPTION, option = "mechanism:align:EAST"))
                assertEquals(Direction.EAST, V4Content.relayDirection(game.state.active!!.mechanism))
                assertTrue("Facility route does not require repeated point visits", game.state.active!!.mechanism.measurements.isEmpty())
            }
            assertTrue("signal_route:$route" in game.state.active!!.mechanism.flags)
            assertEquals(energy, game.state.focus.reserveSeconds)
            game.reload(); assertTrue(V4Content.targetVisible(game.state.active))
            game.mechanism('G', "goal"); assertEquals(ExpeditionStatus.REPAIRED, game.state.active!!.status)
            game.finish(); val base = game.state.base; val inventory = game.state.inventory
            game.accepted(game.send(ExpeditionActionKind.VISIT, id = 3))
            game.mechanism('G', "goal"); game.finish()
            assertEquals(base, game.state.base); assertEquals(inventory, game.state.inventory)
        }
    }

    @Test fun towerPressureBypassReplacesBridgeSequenceAndDarkSideRewardIsFinite() {
        val game = Game(); game.skip(); game.credit(9000)
        for (id in 1..3) { game.open(id); game.completeRegion(id); game.finish() }
        // One real crop funds optional illumination; neither main route requires it.
        game.accepted(game.send(ExpeditionActionKind.PLANT, item = "glow_moss", slot = 0))
        game.credit(10800); game.accepted(game.send(ExpeditionActionKind.HARVEST, slot = 0))
        game.open(4)
        game.go('e'); game.accepted(game.send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.INTERACT, target = "e"))
        assertFalse(game.send(ExpeditionActionKind.MECHANISM, target = "bypass").result.accepted)
        assertEquals("PRESSURE_REQUIRED", game.state.receipts.last().result.code)
        game.tow("X", game.map().find('o'), exact = true)
        assertEquals(game.map().find('o'), game.state.active!!.mechanism.crates["X"])
        game.mechanism('e', "bypass")
        assertTrue(V4Content.bypassPowered(game.state.active!!, game.map()))
        game.mechanism('p', "power:tower")
        game.go('M'); game.mechanism('1', "scan"); game.mechanism('2', "scan")
        game.mechanism('G', "goal")
        assertEquals(ExpeditionStatus.REPAIRED, game.state.active!!.status)
        assertFalse("Alternate route never needs to cross the powered bridge", "bridge_crossed" in game.state.active!!.mechanism.flags)
        assertFalse("Alternate route never locks the conventional receiver", "receiver_latched" in game.state.active!!.mechanism.flags)
        val balance = game.state.focus.reserveSeconds
        game.accepted(game.send(ExpeditionActionKind.USE_ITEM, item = "glow"))
        game.collect('D'); assertTrue("塔基维护图" in game.state.base.memories)
        game.reload(); game.finish()
        val inventory = game.state.inventory
        assertEquals(Materials(lens = 1), inventory)
        game.accepted(game.send(ExpeditionActionKind.VISIT, id = 4))
        assertTrue("D" in game.state.active!!.claimedSites)
        assertEquals(balance, game.state.focus.reserveSeconds)
        game.accepted(game.send(ExpeditionActionKind.RESET_MECHANISM))
        assertFalse(V4Content.bypassPowered(game.state.active!!, game.map()))
        assertTrue("D" in game.state.active!!.claimedSites)
        game.finish(); assertEquals(inventory, game.state.inventory)
    }

    @Test fun signalCommissionHidesTargetUntilTwoDistinctSamplesAndKeepsClaimedTargetVisibleAfterReset() {
        val game = Game(); game.skip(); game.credit(2400); game.open(1); game.completeRegion(1); game.finish()
        game.accepted(game.send(ExpeditionActionKind.START_COMMISSION, id = 1, type = CommissionType.SIGNAL))
        assertFalse(V4Content.targetVisible(game.state.active))
        game.mechanism('n', "antenna"); game.mechanism('1', "scan"); game.mechanism('1', "scan")
        assertFalse(V4Content.targetVisible(game.state.active))
        game.mechanism('2', "scan"); assertTrue(V4Content.targetVisible(game.state.active))
        game.mechanism('G', "goal"); val cargo = game.state.active!!.cargo
        game.accepted(game.send(ExpeditionActionKind.RESET_MECHANISM))
        assertTrue(V4Content.targetVisible(game.state.active)); assertEquals(cargo, game.state.active!!.cargo)
        game.mechanism('G', "goal"); assertEquals(cargo, game.state.active!!.cargo)
    }

    @Test fun cratePositionsAndClaimsPersistAcrossFreeVisitsAndCrossingNeverInspects() {
        val game = Game(); game.skip(); game.credit(1200); game.open(1)
        game.collect('A')
        game.completeRegion(1)
        val changedCrates = game.state.active!!.mechanism.crates
        game.finish()
        assertEquals(Materials(alloy = 2), game.state.inventory)
        game.accepted(game.send(ExpeditionActionKind.VISIT, id = 1))
        assertEquals(changedCrates, game.state.active!!.mechanism.crates)
        game.go('A'); assertEquals(ExpeditionScene.MAP, game.state.scene)
        game.accepted(game.send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.INTERACT, target = "A"))
        val unavailable = reducer.menuOptions(game.state).single { it.id == "collect" }
        assertFalse(unavailable.enabled)
        assertTrue(unavailable.label.contains("空箱"))
        val previous = game.state.active!!.cargo
        assertFalse(game.send(ExpeditionActionKind.COLLECT).result.accepted)
        assertEquals(previous, game.state.active!!.cargo)
        game.reload(); game.close(); game.go('S'); game.go('A')
        assertEquals(ExpeditionScene.MAP, game.state.scene)
    }

    @Test fun allNineCommissionLayoutsAreSolvableAndRotateWithoutRewardRefresh() {
        val game = Game(); game.skip(); game.credit(18000)
        game.open(1); game.completeRegion(1); game.finish()
        val variantMaps = mutableMapOf<CommissionType, MutableSet<List<String>>>()
        for (type in CommissionType.entries) repeat(3) { variant ->
            game.accepted(game.send(ExpeditionActionKind.START_COMMISSION, id = 1, type = type))
            val instance = game.state.active!!.runId
            assertEquals(variant, game.state.active!!.variant)
            variantMaps.getOrPut(type) { mutableSetOf() }.add(game.map().rows)
            val balance = game.state.focus.reserveSeconds
            game.accepted(game.send(ExpeditionActionKind.PAUSE)); game.accepted(game.send(ExpeditionActionKind.RETURN_BASE)); game.reload()
            assertEquals(instance, game.state.active!!.runId)
            assertEquals(balance, game.state.focus.reserveSeconds)
            game.accepted(game.send(ExpeditionActionKind.RESUME))
            when (type) {
                CommissionType.TRANSPORT -> game.tow("X", game.map().find('G'))
                CommissionType.POWER -> { game.mechanism('p', "power:lift"); game.go('l'); game.mechanism('p', "power:receiver") }
                CommissionType.SIGNAL -> { game.mechanism('n', "antenna"); game.mechanism('1', "scan"); game.mechanism('2', "scan") }
            }
            game.mechanism('G', "goal")
            val cargo = game.state.active!!.cargo
            assertEquals(3, cargo.units)
            game.accepted(game.send(ExpeditionActionKind.MECHANISM, target = "goal"))
            assertEquals(cargo, game.state.active!!.cargo)
            when (type) {
                CommissionType.TRANSPORT -> { game.tow("Y", game.map().find('H')); game.mechanism('H', "optional") }
                CommissionType.POWER -> { game.mechanism('p', "power:lift"); game.mechanism('p', "power:lights"); game.mechanism('h', "optional") }
                CommissionType.SIGNAL -> { game.mechanism('3', "scan"); game.accepted(game.send(ExpeditionActionKind.MECHANISM, target = "optional")) }
            }
            assertTrue("commission_optional" in game.state.active!!.claimedSites)
            assertEquals("Optional memories never turn into a second material faucet", cargo, game.state.active!!.cargo)
            game.reload()
            val inventory = game.state.inventory
            game.accepted(game.send(ExpeditionActionKind.END_COMMISSION))
            assertEquals(inventory + cargo, game.state.inventory)
            assertEquals(balance, game.state.focus.reserveSeconds)
            game.accepted(game.send(ExpeditionActionKind.END_COMMISSION))
            assertEquals(inventory + cargo, game.state.inventory)
        }
        variantMaps.values.forEach { assertEquals(3, it.size) }
        assertEquals(3, game.state.commissionCounts[CommissionType.TRANSPORT])
        assertFalse("ANTENNA" in game.state.milestones) // Borrowed commission scanner is not a campaign reward.
    }

    @Test fun newPlantsNeverConsumeHistoricalCheckpointsRefundsOrTimePastTheFirstHarvest() {
        val game = Game(); game.skip(); game.credit(7200)
        game.accepted(game.send(ExpeditionActionKind.PLANT, item = "glow_moss", slot = 0))
        game.credit(7200); game.credit(3600)
        assertEquals(0L, game.state.base.plantSlots.single().growthSeconds)
        game.credit(10800)
        assertEquals(1800L, game.state.base.plantSlots.single().growthSeconds)
        game.accepted(game.send(ExpeditionActionKind.HARVEST, slot = 0))
        assertEquals(1, game.state.base.consumables["glow"])
        assertFalse(game.send(ExpeditionActionKind.HARVEST, slot = 0).result.accepted)
        game.accepted(game.send(ExpeditionActionKind.PLANT, item = "glow_moss", slot = 0))
        game.credit(10800)
        assertEquals(0L, game.state.base.plantSlots.single().growthSeconds)
        game.open(1)
        assertEquals(0L, game.state.base.plantSlots.single().growthSeconds)
        game.accepted(game.send(ExpeditionActionKind.USE_ITEM, item = "glow"))
        assertEquals(0, game.state.base.consumables["glow"])
        game.accepted(game.send(ExpeditionActionKind.USE_ITEM, item = "glow"))
        assertEquals(0, game.state.base.consumables["glow"])
        assertTrue("glow" in game.state.active!!.mechanism.usedItems)
        game.finish(); game.accepted(game.send(ExpeditionActionKind.VISIT, id = 1))
        assertFalse(game.send(ExpeditionActionKind.USE_ITEM, item = "glow").result.accepted)
        assertEquals("ITEM_EMPTY", game.state.receipts.last().result.code)
    }

    @Test fun migrationRefundsOnlyUnenteredPreparationsAndDoesNotDoubleRefund() {
        var ledger = FocusAccounting.credit(FocusLedger(), FocusCheckpoint("session", 1801))
        ledger = FocusAccounting.allocate(ledger, "prepared", 1200)
        val legacy = ExpeditionSnapshot("world", "device", "controller", "expedition-demo", revision = 17, eventSeq = 29,
            focus = ledger, active = ExpeditionRun("prepared", 1, ExpeditionStatus.READY, 1200), scene = ExpeditionScene.BASE)
        val upgraded = ExpeditionMigration.toV4(legacy)
        assertEquals(1801L, upgraded.focus.reserveSeconds)
        assertNull(upgraded.active)
        assertEquals(1, upgraded.selectedExpeditionId)
        assertEquals(18L, upgraded.revision)
        assertEquals(30L, upgraded.eventSeq)
        assertEquals(upgraded, ExpeditionMigration.toV4(upgraded))
        assertTrue(upgraded.focus.allocations.any { it.refundOf != null })
        assertEquals(4, upgraded.rulesVersion)
    }

    @Test fun migrationKeepsOldLiveMapAndCoordinatesThenNewVisitsUseNewContentWithoutReclaiming() {
        var ledger = FocusAccounting.credit(FocusLedger(), FocusCheckpoint("session", 2400))
        ledger = FocusAccounting.allocate(ledger, "old-run", 1200)
        val run = ExpeditionRun("old-run", 1, ExpeditionStatus.REPAIRED, 1200, content.map(1).find('S'), cargo = Materials(alloy = 2), claimedSites = setOf("A"))
        val old = ExpeditionSnapshot("world", "device", "controller", "expedition-demo", active = run, scene = ExpeditionScene.MAP, focus = ledger,
            milestones = setOf("POWER"), tutorial = TutorialState(completed = true))
        val game = Game(ExpeditionMigration.toV4(old))
        assertEquals(content.map(1).rows, game.map().rows)
        assertEquals(run.position, game.state.active!!.position)
        assertEquals(run.cargo, game.state.active!!.cargo)
        assertEquals(1200L, game.state.focus.reserveSeconds)
        game.accepted(game.send(ExpeditionActionKind.RETURN_BASE))
        assertEquals(Materials(alloy = 2), game.state.inventory)
        assertEquals(2, game.state.regionContentVersions[1])
        game.accepted(game.send(ExpeditionActionKind.VISIT, id = 1))
        assertEquals(V4Content.region(1).rows, game.map().rows)
        assertTrue("A" in game.state.active!!.claimedSites)
        assertEquals(1200L, game.state.focus.reserveSeconds)
        assertTrue("legacy_goal_complete" in game.state.active!!.mechanism.flags)
        assertFalse("goal_complete" in game.state.active!!.mechanism.flags)
        assertEquals(ExpeditionStatus.EXPLORING, game.state.active!!.status)
    }

    @Test fun pausedOrUnsettledFocusBlocksEveryGameplayMutationAndCreditsRemainIdempotent() {
        val game = Game(); game.skip(); game.credit(2400); game.open(1)
        for (phase in listOf(ExpeditionFocusState.FOCUSING, ExpeditionFocusState.PAUSED, ExpeditionFocusState.RECOVERY, ExpeditionFocusState.RESULT)) {
            game.accepted(game.send(ExpeditionActionKind.SET_FOCUS_STATE, focusState = phase))
            val run = game.state.active
            assertFalse(game.send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.RIGHT).result.accepted)
            assertFalse(game.send(ExpeditionActionKind.RESET_MECHANISM).result.accepted)
            assertEquals(run, game.state.active)
            game.credit(2400)
            assertEquals(2400L, game.state.focus.totalCreditedSeconds)
        }
    }

    @Test fun cosmeticUnlockConsumesPigmentOnceAndInstallRemainsPermanentAcrossReload() {
        val game = Game(); game.skip()
        game.state = game.state.copy(base = game.state.base.copy(unlockedPlants = game.state.base.unlockedPlants + "star_flower"))
        game.accepted(game.send(ExpeditionActionKind.PLANT, item = "star_flower", slot = 0))
        game.credit(2700)
        game.accepted(game.send(ExpeditionActionKind.HARVEST, slot = 0))
        assertEquals(1, game.state.base.consumables["pigment"])
        game.accepted(game.send(ExpeditionActionKind.APPLY_COSMETIC, item = "vehicle_amber"))
        assertEquals(0, game.state.base.consumables["pigment"])
        game.reload()
        game.accepted(game.send(ExpeditionActionKind.APPLY_COSMETIC, item = "vehicle_teal"))
        game.accepted(game.send(ExpeditionActionKind.APPLY_COSMETIC, item = "vehicle_amber"))
        assertEquals("vehicle_amber", game.state.base.equippedCosmetics["vehicle"])
        assertEquals(0, game.state.base.consumables["pigment"])
        assertTrue("vehicle_amber" in game.state.base.ownedCosmetics)
        assertFalse(game.send(ExpeditionActionKind.APPLY_COSMETIC, item = "vehicle_night").result.accepted)
        assertEquals(9, V4Content.cosmetics.size)
    }

    @Test fun cargoConstraintDisablesTheScreenOptionBeforeAttemptAndNeverConsumesACounter() {
        val game = Game(); game.skip(); game.credit(1200); game.open(1)
        game.collect('A'); game.collect('B')
        game.go('C'); game.accepted(game.send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.INTERACT, target = "C"))
        assertEquals(3, game.state.active!!.cargo.units)
        val option = reducer.menuOptions(game.state).single { it.id == "collect" }
        assertFalse(option.enabled)
        assertTrue(option.label.contains("剩余0格"))
        val before = game.state.active
        assertFalse(game.send(ExpeditionActionKind.COLLECT).result.accepted)
        assertEquals(before, game.state.active)
        assertEquals(Int.MAX_VALUE, game.state.active!!.collectionsRemaining)
    }

    @Test fun discardedCommissionKeepsSpentEnergyAndNeverRefreshesTheSameInstance() {
        val game = Game(); game.skip(); game.credit(2400); game.open(1); game.completeRegion(1); game.finish()
        game.accepted(game.send(ExpeditionActionKind.START_COMMISSION, id = 1, type = CommissionType.POWER))
        val balance = game.state.focus.reserveSeconds
        val id = game.state.active!!.runId
        game.mechanism('p', "power:lift"); game.reload()
        assertTrue("lift" in game.state.active!!.mechanism.poweredSystems)
        game.accepted(game.send(ExpeditionActionKind.RETURN_BASE))
        assertEquals(id, game.state.active!!.runId)
        assertEquals(Materials(), game.state.inventory)
        game.accepted(game.send(ExpeditionActionKind.END_COMMISSION))
        assertEquals(balance, game.state.focus.reserveSeconds)
        assertEquals(Materials(), game.state.inventory)
        game.accepted(game.send(ExpeditionActionKind.START_COMMISSION, id = 1, type = CommissionType.POWER))
        assertNotEquals(id, game.state.active!!.runId)
        assertEquals(1, game.state.active!!.variant)
        assertTrue(game.state.active!!.mechanism.poweredSystems.isEmpty())
        assertEquals(balance - 600, game.state.focus.reserveSeconds)
    }

    @Test fun migratedOldWireReceiptStillReplaysButCannotSmuggleNewArguments() {
        val oldWire = """{"actionId":"old","localActionSeq":1,"worldId":"world","worldEpoch":1,"kind":"SKIP_TUTORIAL","expeditionId":null,"equipment":null,"button":null,"buttonPhase":null,"monotonicMillis":0,"checkpoint":null,"focusState":null}"""
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(oldWire.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val receipt = LocalActionResult("old", 1, true, "OK", 1, 1, "选择第一段远征，再选择学习任务。")
        val old = ExpeditionSnapshot("world", "device", "controller", "expedition-demo", revision = 1, eventSeq = 1, scene = ExpeditionScene.BASE,
            tutorial = TutorialState(completed = true), lastActionSeq = 1, receipts = listOf(LocalActionReceipt("old", 1, hash, receipt)))
        val migrated = ExpeditionMigration.toV4(old)
        val retry = ExpeditionAction("old", 1, "world", kind = ExpeditionActionKind.SKIP_TUTORIAL)
        val result = reducer.reduce(migrated, retry)
        assertEquals(receipt, result.result)
        assertEquals(migrated, result.snapshot)
        assertEquals("ACTION_PAYLOAD_MISMATCH", reducer.reduce(migrated, retry.copy(slot = 1)).result.code)
    }

    @Test fun migratedReadOnlyVisitRetainsPositionButNeverRecreditsHistoricalCargo() {
        val history = ExpeditionRun("finished", 1, ExpeditionStatus.COMPLETED, cargo = Materials(alloy = 2), claimedSites = setOf("A"))
        val old = ExpeditionSnapshot("world", "device", "controller", "expedition-demo", history = listOf(history), completedExpeditions = setOf(1),
            inventory = Materials(alloy = 2), milestones = setOf("POWER"), visit = VisitState(1, GridPoint(3, 5), Direction.WEST), scene = ExpeditionScene.MAP)
        val game = Game(ExpeditionMigration.toV4(old))
        assertNull(game.state.visit)
        assertEquals(GridPoint(3, 5), game.state.active!!.position)
        assertEquals(Direction.WEST, game.state.active!!.facing)
        assertEquals(Materials(), game.state.active!!.cargo)
        assertEquals(content.map(1).rows, game.map().rows)
        game.accepted(game.send(ExpeditionActionKind.END_COMMISSION))
        assertEquals(Materials(alloy = 2), game.state.inventory)
        game.accepted(game.send(ExpeditionActionKind.VISIT, id = 1))
        assertEquals(V4Content.region(1).rows, game.map().rows)
    }

    @Test fun explicitTouchChecksDistanceFacingObjectOutranksReturnPointAndHintsAreProgressive() {
        val game = Game(); game.skip(); game.credit(1200); game.open(1)
        assertFalse(game.send(ExpeditionActionKind.DEVICE_INPUT, input = DeviceInput.INTERACT, target = "G").result.accepted)
        assertEquals("OBJECT_TOO_FAR", game.state.receipts.last().result.code)
        game.key(DeviceInput.RIGHT); game.key(DeviceInput.INTERACT)
        assertEquals("p", game.state.inspectionSite)
        game.close()
        game.mechanism('e', "emergency"); game.accepted(game.send(ExpeditionActionKind.MECHANISM, target = "emergency"))
        game.mechanism('G', "goal"); game.tow("X")
        game.close()
        val texts = (1..3).map { game.accepted(game.send(ExpeditionActionKind.HINT)); game.state.message }
        assertEquals(3, texts.toSet().size)
    }
}
