package com.example.studyrpg.expedition.core

import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class V5EngineTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource("expedition/content.v1.json")!!.readText())
    private val reducer = ExpeditionReducer(content)
    private inner class Game(var s: ExpeditionSnapshot = reducer.newWorldV5("world", "device", "controller", "expedition-demo")) {
        fun send(kind: ExpeditionActionKind, item: String? = null, target: String? = null, id: Int? = null, input: DeviceInput? = null,
            cp: FocusCheckpoint? = null, utc: Long? = null, mono: Long = 0, boot: String? = null, option: String? = null,
            slot: Int? = null, type: CommissionType? = null): ExpeditionReduction {
            val seq = s.lastActionSeq + 1
            return reducer.reduce(s, ExpeditionAction("a-$seq", seq, s.worldId, s.worldEpoch, kind, expeditionId = id, itemId = item, targetId = target,
                deviceInput = input, checkpoint = cp, utcMillis = utc, monotonicMillis = mono, clockBootId = boot, optionId = option, slot = slot, commissionType = type)).also { s = it.snapshot }
        }
        fun yes(r: ExpeditionReduction) { assertTrue("${r.result.code}: ${r.snapshot.message}", r.result.accepted) }
        fun credit(seconds: Long, locked: Long = 0, session: String = "study", project: String? = "workshop", companion: String? = "yaya", dates: Map<String, Long> = emptyMap()) =
            send(ExpeditionActionKind.CREDIT_FOCUS, cp = FocusCheckpoint(session, seconds, "task", "数学", "数学/第一章", "课程", "today", locked, project, companion, effectiveDateSeconds = dates)).also(::yes)
        fun skip() { yes(send(ExpeditionActionKind.SKIP_TUTORIAL)) }
        fun reload() { s = ExpeditionContent.json.decodeFromString(ExpeditionContent.json.encodeToString(s)) }
        fun key(input: DeviceInput) { yes(send(ExpeditionActionKind.DEVICE_INPUT, input = input)) }
        fun close() { if (s.scene == ExpeditionScene.INSPECT) key(DeviceInput.BACK) }
        fun map() = requireNotNull(reducer.currentMap(s))
        fun walk(to: GridPoint) {
            close(); val start = requireNotNull(s.active).position
            val parents = mutableMapOf<GridPoint, GridPoint?>(); parents[start] = null
            val queue = ArrayDeque<GridPoint>(); queue.add(start)
            while (queue.isNotEmpty() && to !in parents) {
                val current = queue.removeFirst()
                neighbors(current).forEach { p -> if (p !in parents && reducer.passable(s, map(), p) && p !in s.active!!.mechanism.crates.values) { parents[p] = current; queue.add(p) } }
            }
            assertTrue("${map().name}: no path $start -> $to", to in parents)
            val path = mutableListOf<GridPoint>(); var cursor = to
            while (cursor != start) { path += cursor; cursor = requireNotNull(parents[cursor]) }
            path.asReversed().forEach { p -> key(direction(s.active!!.position, p)); assertEquals(p, s.active!!.position) }
        }
        fun go(c: Char) = walk(map().find(c))
        fun inspect(c: Char) { yes(send(ExpeditionActionKind.DEVICE_INPUT, target = c.toString(), input = DeviceInput.INTERACT)); assertEquals(c.toString(), s.inspectionSite) }
        fun mechanism(c: Char, operation: String) { go(c); inspect(c); yes(send(ExpeditionActionKind.SELECT_OPTION, option = "mechanism:$operation")); close() }
        fun open(id: Int) { yes(send(ExpeditionActionKind.OPEN_REGION, id = id)) }
        fun finish() { go('S'); yes(send(ExpeditionActionKind.RETURN_BASE)); assertNull(s.active) }
        fun ready() { skip(); credit(9000, 9000); s = s.copy(inventory = Materials(30, 30, 30), milestones = s.milestones + setOf("POWER", "TRACKS", "ANTENNA"), completedExpeditions = setOf(1, 2),
            v5 = s.v5!!.copy(buildings = s.v5!!.buildings + ("warp" to 1)), base = s.base.copy(consumables = mapOf("glow" to 8, "echo" to 8, "pigment" to 8))) }
    }
    private fun neighbors(p: GridPoint) = listOf(GridPoint(p.x, p.y - 1), GridPoint(p.x + 1, p.y), GridPoint(p.x, p.y + 1), GridPoint(p.x - 1, p.y))
    private fun direction(a: GridPoint, b: GridPoint) = when { b.x > a.x -> DeviceInput.RIGHT; b.x < a.x -> DeviceInput.LEFT; b.y > a.y -> DeviceInput.DOWN; else -> DeviceInput.UP }
    private fun distance(a: GridPoint, b: GridPoint) = kotlin.math.abs(a.x - b.x) + kotlin.math.abs(a.y - b.y)

    @Test fun ordinaryAndLockedHaveEqualSurveyButDifferentExactEnergyAndCrystals() {
        val ordinary = Game(); ordinary.skip(); ordinary.credit(1500)
        val locked = Game(); locked.skip(); locked.credit(1500, 1500)
        assertEquals(ordinary.s.v5!!.chart.completedCells, locked.s.v5!!.chart.completedCells)
        assertEquals(3000L, ordinary.s.v5!!.energy.balanceUnits); assertEquals(4500L, locked.s.v5!!.energy.balanceUnits)
        assertEquals(0L, ordinary.s.v5!!.lockResources.balance); assertEquals(1L, locked.s.v5!!.lockResources.balance)
        assertEquals(0L, locked.s.focus.totalCreditedSeconds)
        assertTrue(locked.s.regionAccess.isEmpty()); assertTrue(locked.s.completedExpeditions.isEmpty()); assertTrue(locked.s.v5!!.visitedRegions.isEmpty())
    }
    @Test fun zeroCheckpointIsHarmlessAndFutureRewardVersionIsRejected() {
        val g = Game(); g.skip(); val before = g.s.v5
        g.credit(0); assertEquals(before, g.s.v5)
        assertFalse(g.send(ExpeditionActionKind.CREDIT_FOCUS, cp = FocusCheckpoint("future", 1, rewardRulesVersion = 99)).result.accepted)
        assertEquals(before, g.s.v5)
    }
    @Test fun fragmentedMixedSessionAndCrossSessionCrystalCarryNeverLoseFractions() {
        val g = Game(); g.skip()
        for (n in 1L..119L) g.credit(n, n)
        assertEquals(357L, g.s.v5!!.energy.balanceUnits)
        g.credit(1000, 119); g.credit(1381, 1381, "next")
        assertEquals(1500L, g.s.v5!!.study.totalVerifiedLockSeconds)
        assertEquals(1L, g.s.v5!!.lockResources.minted); assertEquals(0L, g.s.v5!!.lockResources.remainderSeconds)
        assertEquals(6262L, g.s.v5!!.energy.balanceUnits)
        assertEquals(2381L, g.s.v5!!.chart.totalSurveySeconds)
    }
    @Test fun replayAndSourceFreezeProtectAllThreeLedgersAndDatedContributions() {
        val g = Game(); g.skip()
        g.credit(300, 150, dates = mapOf("2026-09-13" to 300))
        g.credit(600, 300, dates = mapOf("2026-09-13" to 400, "2026-09-14" to 200))
        val before = g.s.v5
        g.credit(600, 300, dates = mapOf("2026-09-13" to 400, "2026-09-14" to 200))
        assertEquals(before, g.s.v5)
        assertFalse(g.send(ExpeditionActionKind.CREDIT_FOCUS, cp = FocusCheckpoint("study", 700, "other", cumulativeVerifiedLockSeconds = 300)).result.accepted)
        assertEquals(before, g.s.v5)
        assertEquals(listOf("2026-09-13", "2026-09-13", "2026-09-14"), g.s.v5!!.chart.contributions.map { it.localDate })
        assertEquals(600L, g.s.v5!!.chart.contributions.sumOf { it.endSecond - it.startSecond })
    }
    @Test fun storedDayOfStudyCanFundPermanentRegionsWithoutChangingSurvey() {
        val g = Game(); g.skip(); g.credit(28_800)
        val surveyed = g.s.v5!!.chart
        g.open(1); assertEquals(55_200L, g.s.v5!!.energy.balanceUnits)
        g.reload(); g.yes(g.send(ExpeditionActionKind.END_COMMISSION)); g.open(1)
        assertEquals(55_200L, g.s.v5!!.energy.balanceUnits); assertEquals(surveyed, g.s.v5!!.chart)
        assertTrue(1 in g.s.v5!!.visitedRegions); assertFalse(1 in g.s.completedExpeditions)
        assertEquals(2400L, g.s.v5!!.energy.allocations.sumOf { it.units })
    }
    @Test fun constructionUsesRealClockContinuesOfflineAndNeverConsumesStudyAsTime() {
        val g = Game(); g.skip(); g.s = g.s.copy(inventory = Materials(10, 10), v5 = g.s.v5!!.copy(unlockedBuilds = g.s.v5!!.unlockedBuilds + "workshop"))
        g.yes(g.send(ExpeditionActionKind.BUILD, item = "workshop", utc = 100_000, mono = 5000, boot = "boot1"))
        val job = g.s.v5!!.buildJobs.single(); val inventory = g.s.inventory
        assertFalse("workshop" in g.s.base.facilities)
        assertFalse(g.send(ExpeditionActionKind.BUILD, item = "workshop", utc = 101_000).result.accepted)
        assertEquals(inventory, g.s.inventory)
        g.credit(20_000); assertEquals(0L, g.s.v5!!.buildJobs.single().elapsedMillis)
        g.yes(g.send(ExpeditionActionKind.ADVANCE_TIME, utc = 9_000_000, mono = 105_000, boot = "boot1"))
        assertEquals(100_000L, g.s.v5!!.buildJobs.single().elapsedMillis)
        g.reload(); g.yes(g.send(ExpeditionActionKind.ADVANCE_TIME, utc = 9_200_000, mono = 100, boot = "boot2"))
        assertEquals(1, g.s.v5!!.buildings["workshop"]); assertTrue("workshop" in g.s.base.facilities)
        assertTrue(g.s.v5!!.buildJobs.single().completed); assertFalse(job.id in g.s.v5!!.unveilingSeen)
        g.yes(g.send(ExpeditionActionKind.ACK_UNVEILING, item = job.id, utc = 9_200_001, mono = 101, boot = "boot2"))
        assertTrue(job.id in g.s.v5!!.unveilingSeen); assertEquals(inventory, g.s.inventory)
    }
    @Test fun clockRollbackAndDuplicateSupplyCannotFinishUpgradeTwice() {
        val g = Game(); g.ready(); g.s = g.s.copy(v5 = g.s.v5!!.copy(buildings = g.s.v5!!.buildings + ("workshop" to 1), engineeringSupplies = 2), base = g.s.base.copy(facilities = g.s.base.facilities + "workshop"))
        g.yes(g.send(ExpeditionActionKind.BUILD, item = "workshop", utc = 1000, mono = 1000, boot = "b")); val id = g.s.v5!!.buildJobs.single().id
        g.yes(g.send(ExpeditionActionKind.ACCELERATE_BUILD, item = id, utc = 1000, mono = 1000, boot = "b"))
        assertEquals(600_000L, g.s.v5!!.buildJobs.single().elapsedMillis); assertEquals(1, g.s.v5!!.engineeringSupplies)
        assertFalse(g.send(ExpeditionActionKind.ACCELERATE_BUILD, item = id, utc = 1000, mono = 1000, boot = "b").result.accepted)
        g.yes(g.send(ExpeditionActionKind.ADVANCE_TIME, utc = 0, mono = 0, boot = "b")); assertEquals(600_000L, g.s.v5!!.buildJobs.single().elapsedMillis)
        g.yes(g.send(ExpeditionActionKind.ADVANCE_TIME, utc = 1000, mono = 1000, boot = "b")); assertEquals(600_000L, g.s.v5!!.buildJobs.single().elapsedMillis)
        assertEquals(1, g.s.v5!!.buildings["workshop"])
    }
    @Test fun tutorialConstructionCanSkipFreeAndDifferentBuildingsWorkInParallel() {
        val g = Game(); g.skip(); assertFalse("workshop_lights" in g.s.base.facilities)
        g.yes(g.send(ExpeditionActionKind.BUILD, item = "base_lights", utc = 0)); val id = g.s.v5!!.buildJobs.single().id
        assertEquals(8000L, g.s.v5!!.buildJobs.single().durationMillis)
        g.yes(g.send(ExpeditionActionKind.ACK_UNVEILING, item = id, utc = 100)); assertTrue("workshop_lights" in g.s.base.facilities)
        assertEquals(0, g.s.v5!!.engineeringSupplies)
        g.s = g.s.copy(inventory = Materials(20, 20), base = g.s.base.copy(consumables = mapOf("glow" to 2)), v5 = g.s.v5!!.copy(unlockedBuilds = g.s.v5!!.unlockedBuilds + setOf("workshop", "greenhouse")))
        g.yes(g.send(ExpeditionActionKind.BUILD, item = "workshop", utc = 1000)); g.yes(g.send(ExpeditionActionKind.BUILD, item = "greenhouse", utc = 1000))
        assertEquals(2, g.s.v5!!.buildJobs.count { !it.completed })
        g.yes(g.send(ExpeditionActionKind.ADVANCE_TIME, utc = 601_000)); assertEquals(0, g.s.v5!!.buildJobs.count { !it.completed })
        assertEquals(2, V5Rules.plantSlots(g.s))
    }
    @Test fun growthStartsAfterPlantingAndTrainingConsumesRealNewCollaborationAndPlants() {
        val g = Game(); g.skip(); g.credit(4000)
        g.yes(g.send(ExpeditionActionKind.PLANT, item = "glow_moss", slot = 0))
        assertEquals(0L, g.s.base.plantSlots.single().growthSeconds)
        g.credit(5800); g.yes(g.send(ExpeditionActionKind.HARVEST, slot = 0))
        g.yes(g.send(ExpeditionActionKind.TRAIN_COMPANION, item = "yaya"))
        assertEquals(1, g.s.v5!!.companions.getValue("yaya").stage)
        assertEquals(5800L, g.s.v5!!.companions.getValue("yaya").collaborationSeconds)
        assertEquals(0, g.s.base.consumables["glow"])
        assertFalse(g.send(ExpeditionActionKind.TRAIN_COMPANION, item = "yaya").result.accepted)
        assertTrue(V5Rules.plantUses("glow").any { "培养" in it })
    }
    @Test fun migratedHundredHourPlayerRetainsEverythingAndCanDiscoverAllNewQuests() {
        var old = reducer.newWorld("old", "d", "c", "expedition-demo")
        old = old.copy(focus = FocusAccounting.credit(old.focus, FocusCheckpoint("legacy", 360_600)), regionAccess = setOf(1, 2, 3), permanentClaims = setOf("region:1:A"), base = old.base.copy(facilities = setOf("workshop", "greenhouse")))
        val migrated = ExpeditionV5Migration.toV5(old)
        assertEquals(migrated, ExpeditionV5Migration.toV5(migrated))
        assertEquals(old.focus, migrated.focus); assertEquals(721_200L, migrated.v5!!.energy.balanceUnits)
        assertEquals(0L, migrated.v5!!.lockResources.balance); assertTrue(migrated.v5!!.chart.discoveries.isEmpty())
        assertEquals(1, migrated.v5!!.buildings["workshop"]); assertEquals(old.permanentClaims, migrated.permanentClaims)
        val g = Game(migrated); g.credit(900, session = "new")
        assertEquals(setOf("lost_scout"), g.s.v5!!.chart.discoveries.keys)
        g.credit(8400, session = "new")
        assertEquals(V5Content.sideQuests.map { it.id }.toSet(), g.s.v5!!.chart.discoveries.keys)
        assertTrue(g.s.v5!!.ownedTools.isEmpty()); assertTrue(g.s.v5!!.sideQuestClaims.isEmpty())
        assertTrue(g.s.v5!!.chart.contributions.first().localDate == null)
    }
    @Test fun oldActiveSessionCanExtendWithoutRetroactiveLockBonusOrSourceRewrite() {
        val old = reducer.newWorld("w", "d", "c", "expedition-demo").copy(focus = FocusAccounting.credit(FocusLedger(), FocusCheckpoint("legacy", 100)))
        val g = Game(ExpeditionV5Migration.toV5(old))
        g.yes(g.send(ExpeditionActionKind.CREDIT_FOCUS, cp = FocusCheckpoint("legacy", 200, rewardRulesVersion = 4)))
        assertEquals(400L, g.s.v5!!.energy.balanceUnits); assertEquals(0L, g.s.v5!!.lockResources.minted)
        assertFalse(g.send(ExpeditionActionKind.CREDIT_FOCUS, cp = FocusCheckpoint("legacy", 300, cumulativeVerifiedLockSeconds = 100, rewardRulesVersion = 5)).result.accepted)
        assertEquals(200L, g.s.v5!!.study.totalEffectiveSeconds)
    }
    @Test fun ordinarySideQuestsRequireActualMechanismsAndNeverRepeatOnFreeRevisit() {
        val g = Game(); g.ready(); g.open(1); g.go('h')
        assertFalse(g.send(ExpeditionActionKind.RESOLVE_SIDE_QUEST, target = "lost_scout").result.accepted)
        g.mechanism('p', "power:tools"); g.go('h'); g.inspect('h')
        g.yes(g.send(ExpeditionActionKind.SELECT_OPTION, option = "v5:quest:lost_scout"))
        assertTrue("lingling" in g.s.base.companions); assertEquals(1, g.s.v5!!.engineeringSupplies)
        assertEquals(0L, g.s.v5!!.companions.getValue("lingling").collaborationSeconds)
        g.finish(); g.open(1); g.go('h'); assertFalse(g.send(ExpeditionActionKind.RESOLVE_SIDE_QUEST, target = "lost_scout").result.accepted)
        assertEquals(1, g.s.v5!!.engineeringSupplies); g.finish(); g.open(2)
        g.mechanism('v', "drain"); g.go('M'); g.yes(g.send(ExpeditionActionKind.USE_ITEM, item = "glow")); g.go('D'); g.inspect('D')
        g.yes(g.send(ExpeditionActionKind.SELECT_OPTION, option = "v5:quest:river_blueprint")); assertTrue("long_scanner" in g.s.v5!!.ownedTools)
        assertEquals(2, g.s.v5!!.engineeringSupplies)
    }
    @Test fun lockedGreenhouseIsRealPlayableLocationAndPermissionDoesNotPretendItWasVisited() {
        val g = Game(); g.ready(); val crystals = g.s.v5!!.lockResources.balance
        g.yes(g.send(ExpeditionActionKind.UNLOCK_LANDING, id = 5)); assertFalse(5 in g.s.v5!!.visitedRegions)
        assertEquals(crystals - 1, g.s.v5!!.lockResources.balance)
        g.open(5); g.go('G'); assertFalse(g.send(ExpeditionActionKind.MECHANISM, target = "goal").result.accepted)
        g.mechanism('v', "drain"); g.go('M'); g.mechanism('p', "power:lights"); g.mechanism('G', "goal")
        g.go('h'); g.inspect('h'); g.yes(g.send(ExpeditionActionKind.SELECT_OPTION, option = "v5:quest:glass_garden"))
        assertTrue("lanlan" in g.s.base.companions); assertFalse(5 in g.s.completedExpeditions)
        g.finish(); assertTrue(5 in g.s.completedExpeditions); val supplies = g.s.v5!!.engineeringSupplies
        g.open(5); g.go('h'); assertFalse(g.send(ExpeditionActionKind.RESOLVE_SIDE_QUEST, target = "glass_garden").result.accepted)
        assertEquals(crystals - 1, g.s.v5!!.lockResources.balance); assertEquals(supplies, g.s.v5!!.engineeringSupplies)
    }
    @Test fun doubleTrailerUsesTwoRealCratesAndCargoPortRewardsOnlyActualDelivery() {
        val g = Game(); g.ready(); g.yes(g.send(ExpeditionActionKind.UNLOCK_LANDING, id = 6)); g.open(6)
        g.mechanism('p', "power:tools"); g.walk(GridPoint(2, 2)); g.inspect('X')
        g.yes(g.send(ExpeditionActionKind.SELECT_OPTION, option = "mechanism:attach")); g.yes(g.send(ExpeditionActionKind.SELECT_OPTION, option = "v5:trailer:Y")); g.close()
        val original = g.s.active!!.mechanism.crates
        g.key(DeviceInput.DOWN)
        assertEquals(GridPoint(2, 2), g.s.active!!.mechanism.crates["X"]); assertEquals(original["X"], g.s.active!!.mechanism.crates["Y"])
        data class Chain(val p: GridPoint, val x: GridPoint, val y: GridPoint)
        val start = Chain(g.s.active!!.position, g.s.active!!.mechanism.crates.getValue("X"), g.s.active!!.mechanism.crates.getValue("Y"))
        val parent = mutableMapOf<Chain, Chain?>(); parent[start] = null; val queue = ArrayDeque<Chain>(); queue.add(start); var end: Chain? = null
        while (queue.isNotEmpty()) {
            val c = queue.removeFirst()
            if (distance(c.x, g.map().find('H')) <= 1 && distance(c.y, g.map().find('H')) <= 1 && distance(c.p, g.map().find('G')) <= 1) { end = c; break }
            neighbors(c.p).forEach { p -> if (p != c.x && p != c.y && reducer.passable(g.s, g.map(), p)) { val n = Chain(p, c.p, c.x); if (n !in parent) { parent[n] = c; queue.add(n) } } }
        }
        assertNotNull("Two actual cargo segments must reach H with G accessible", end)
        val path = mutableListOf<GridPoint>(); var cursor = requireNotNull(end)
        while (cursor != start) { path += cursor.p; cursor = requireNotNull(parent[cursor]) }
        path.asReversed().forEach { g.key(direction(g.s.active!!.position, it)) }
        g.inspect('G'); g.yes(g.send(ExpeditionActionKind.SELECT_OPTION, option = "mechanism:goal"))
        g.yes(g.send(ExpeditionActionKind.LINK_TRAILER, target = "Y")); g.close()
        val first = g.s.active!!.mechanism.crates.getValue("X"); g.inspect('X'); g.yes(g.send(ExpeditionActionKind.MECHANISM, target = "attach")); g.close()
        assertEquals(first, g.s.active!!.mechanism.crates["X"])
        g.go('h'); g.inspect('h'); g.yes(g.send(ExpeditionActionKind.SELECT_OPTION, option = "v5:quest:cargo_beacon"))
        assertTrue("cargo_train" in g.s.v5!!.ownedTools); g.finish(); assertTrue(6 in g.s.completedExpeditions)
    }
    @Test fun remoteScannerChangesMeasurementReachWithoutCompletingThePuzzleAndCompanionExtendsIt() {
        val g = Game(); g.ready(); g.s = g.s.copy(v5 = g.s.v5!!.copy(ownedTools = setOf("long_scanner"), equippedTool = "long_scanner"))
        g.open(3); g.mechanism('n', "antenna")
        g.go('S')
        val point = g.map().find('1')
        val origin = g.s.active!!.position
        assertTrue(distance(origin, point) > 1)
        g.yes(g.send(ExpeditionActionKind.REMOTE_SCAN, target = "1")); assertEquals(origin, g.s.active!!.position)
        assertEquals(distance(point, g.map().find('G')), g.s.active!!.mechanism.measurements["1"])
        assertFalse(V4Content.targetVisible(g.s.active!!)); assertFalse(3 in g.s.completedExpeditions)
        val range = V5Rules.scanRange(g.s)
        g.s = g.s.copy(v5 = g.s.v5!!.copy(companions = g.s.v5!!.companions + ("lingling" to CompanionProgress("lingling", 21600, 3)), selectedCompanionId = "lingling"))
        assertEquals(range + 1, V5Rules.scanRange(g.s))
    }
    @Test fun energyRefundRestoresExactSourceAndHalfPointsOnce() {
        val g = Game(); g.skip(); g.credit(61, 61, "locked"); g.credit(60, session = "ordinary")
        val ledger = g.s.v5!!.energy
        val spent = V5FocusAccounting.spend(ledger, "operation", 240)
        assertEquals(63L, spent.balanceUnits)
        assertEquals(listOf("locked", "ordinary"), spent.allocations.map { it.source.sessionId })
        val refunded = V5FocusAccounting.refund(spent, "operation")
        assertEquals(ledger.balanceUnits, refunded.balanceUnits); assertEquals(ledger.lots, refunded.lots)
        assertEquals(refunded, V5FocusAccounting.refund(refunded, "operation"))
    }
    @Test fun everyThreeActuallyCompletedCommissionsGrantOneSupplyButAbandonedRunsDoNot() {
        val g = Game(); g.ready(); g.open(1); g.yes(g.send(ExpeditionActionKind.END_COMMISSION))
        g.yes(g.send(ExpeditionActionKind.START_COMMISSION, id = 1, type = CommissionType.SIGNAL))
        g.yes(g.send(ExpeditionActionKind.END_COMMISSION)); assertEquals(0, g.s.v5!!.validCommissionIds.size)
        repeat(3) { index ->
            g.yes(g.send(ExpeditionActionKind.START_COMMISSION, id = 1, type = CommissionType.SIGNAL))
            g.mechanism('n', "antenna"); g.mechanism('1', "scan"); g.mechanism('2', "scan"); g.mechanism('G', "goal")
            assertEquals(0, g.s.v5!!.engineeringSupplies)
            g.yes(g.send(ExpeditionActionKind.END_COMMISSION)); g.reload()
            assertEquals(index + 1, g.s.v5!!.validCommissionIds.size)
        }
        assertEquals(1, g.s.v5!!.engineeringSupplies); assertEquals(1, g.s.v5!!.commissionSupplyClaims)
        val settled = g.s.v5; val inventory = g.s.inventory
        g.yes(g.send(ExpeditionActionKind.END_COMMISSION)) // The existing protocol acknowledges an already-closed field.
        assertEquals(settled, g.s.v5); assertEquals(inventory, g.s.inventory)
        assertEquals(1, g.s.v5!!.engineeringSupplies)
    }
    @Test fun companionRangeAssistanceIsDurableAndDoesNotCompleteRealObjectives() {
        val g = Game(); g.ready(); g.s = g.s.copy(v5 = g.s.v5!!.copy(companions = g.s.v5!!.companions + ("lanlan" to CompanionProgress("lanlan", 21600, 3)), selectedCompanionId = "lanlan"))
        g.open(3); val time = g.s.v5!!.study.totalEffectiveSeconds
        g.yes(g.send(ExpeditionActionKind.COMPANION_ASSIST))
        assertTrue("echo" in g.s.active!!.mechanism.usedItems); assertFalse(V4Content.targetVisible(g.s.active!!))
        g.reload(); assertFalse(g.send(ExpeditionActionKind.COMPANION_ASSIST).result.accepted)
        assertEquals(time, g.s.v5!!.study.totalEffectiveSeconds); assertEquals(ExpeditionStatus.EXPLORING, g.s.active!!.status)
    }
    @Test fun warpRequiresTwoVerifiedCrystalsAndActualConstructionBeforeLaterMainRegions() {
        val g = Game(); g.skip(); g.credit(3000)
        g.s = g.s.copy(inventory = Materials(20, 20, 20), completedExpeditions = setOf(1, 2), v5 = g.s.v5!!.copy(unlockedBuilds = g.s.v5!!.unlockedBuilds + "warp"))
        assertFalse(g.send(ExpeditionActionKind.BUILD, item = "warp", utc = 0).result.accepted)
        g.credit(3000, 3000, "verified")
        assertEquals(2L, g.s.v5!!.lockResources.balance)
        g.yes(g.send(ExpeditionActionKind.BUILD, item = "warp", utc = 0, mono = 0, boot = "b"))
        assertEquals(0L, g.s.v5!!.lockResources.balance)
        assertEquals(2L, g.s.v5!!.buildJobs.single().paidCrystals)
        assertEquals(Materials(2, 2, 1), g.s.v5!!.buildJobs.single().paidMaterials)
        assertFalse(g.send(ExpeditionActionKind.OPEN_REGION, id = 3).result.accepted)
        val energy = g.s.v5!!.energy.balanceUnits
        g.s = g.s.copy(focusState = ExpeditionFocusState.FOCUSING)
        g.yes(g.send(ExpeditionActionKind.ADVANCE_TIME, utc = 900_000, mono = 900_000, boot = "b"))
        assertEquals(1, g.s.v5!!.buildings["warp"])
        g.s = g.s.copy(focusState = ExpeditionFocusState.IDLE)
        g.open(3); assertEquals(energy - 2400, g.s.v5!!.energy.balanceUnits)
        assertEquals(0L, g.s.v5!!.lockResources.balance)
    }
    @Test fun commissionPowerSystemsRemainSolvableWhenHostedAtNewLanding() {
        val g = Game(); g.ready(); g.yes(g.send(ExpeditionActionKind.UNLOCK_LANDING, id = 5))
        g.yes(g.send(ExpeditionActionKind.START_COMMISSION, id = 5, type = CommissionType.POWER))
        g.mechanism('p', "power:lift"); g.go('l'); g.mechanism('p', "power:receiver"); g.mechanism('G', "goal")
        assertTrue("commission_main" in g.s.active!!.claimedSites)
        g.yes(g.send(ExpeditionActionKind.END_COMMISSION)); assertEquals(1, g.s.v5!!.validCommissionIds.size)
    }
}
