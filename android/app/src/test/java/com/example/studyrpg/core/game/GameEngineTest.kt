package com.example.studyrpg.core.game

import com.example.studyrpg.core.model.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class GameEngineTest {
    private val loader = javaClass.classLoader!!
    private val content = GameContent.parse(loader.getResource("game_rules.v1.json")!!.readText(), loader.getResource("game_catalog.v1.json")!!.readText())
    private val engine = GameEngine(content.rules, content.catalog)
    private fun initial() = engine.newWorld("world", "device", "controller", WorldEnvironment.SIMULATION)
    private fun session(world: WorldSnapshot, seconds: Long, id: String = "session-${world.lastEventSeq + 1}", planned: Long = maxOf(60, seconds), locked: Boolean = false,
                        reason: SessionEndReason = SessionEndReason.EARLY_END, occurrence: String? = null,
                        start: Long = Instant.parse("2026-09-12T02:00:00Z").toEpochMilli()) =
        FocusSession(id, world.deviceId, world.worldId, occurrenceId = occurrence, plannedSeconds = planned, effectiveSeconds = seconds,
            lockMode = if (locked) LockMode.LOCKBOX else LockMode.UNLOCKED, lockFlowEligible = locked,
            endReason = reason, clockQuality = ClockQuality.SYNCED,
            segments = listOf(FocusSegment("$id-segment", 0, seconds, start, start + seconds * 1000)))
    private fun learn(world: WorldSnapshot, seconds: Long, id: String = "session-${world.lastEventSeq + 1}", planned: Long = maxOf(60, seconds), locked: Boolean = false,
                      reason: SessionEndReason = SessionEndReason.EARLY_END, final: Boolean = true, occurrence: String? = null) =
        engine.applySession(world, SessionUpdate("event-${world.lastEventSeq + 1}", world.lastEventSeq + 1, session(world, seconds, id, planned, locked, reason, occurrence), final)).world
    private fun command(world: WorldSnapshot, kind: WorldCommandKind, target: String? = null, placements: List<Placement> = emptyList(), occurrence: String? = null, isLeaf: Boolean = true) =
        WorldCommand("command-${world.commandHighWater + 1}", world.commandHighWater + 1, world.controllerId, world.worldId,
            expectedRevision = world.revision, kind = kind, targetId = target, placements = placements, occurrenceId = occurrence, completionVersion = 1, isLeaf = isLeaf)

    @Test fun R01_fragmentedSecondsPreserveRemainder() {
        val world = learn(learn(initial(), 30), 30)
        assertEquals(1, world.stardust); assertEquals(60, world.totalEffectiveSeconds); assertEquals(0, world.baseRemainderSeconds)
    }
    @Test fun R02_completeLockGivesTwentyPercentOnce() {
        val world = learn(initial(), 1500, locked = true, reason = SessionEndReason.TARGET_REACHED)
        assertEquals(30, world.stardust); assertEquals(25, world.sessions.single().baseStardust); assertEquals(5, world.sessions.single().lockBonusStardust)
        assertEquals(1500, world.totalEffectiveSeconds)
    }
    @Test fun R03_earlyAndUnlockedKeepOnlyBase() {
        assertEquals(25, learn(initial(), 1500, locked = true).stardust)
        assertEquals(25, learn(initial(), 1500, reason = SessionEndReason.TARGET_REACHED).stardust)
    }
    @Test fun R04_duplicateFinalEventTenTimesDoesNothing() {
        val original = initial()
        val update = SessionUpdate("event", 1, session(original, 1500), true)
        val expected = engine.applySession(original, update).world
        var world = expected
        repeat(10) { world = engine.applySession(world, update).world }
        assertEquals(expected, world)
    }
    @Test fun R05_checkpointOnlyAddsOutstandingDelta() {
        val checkpoint = learn(initial(), 1200, id = "session", planned = 1500, final = false)
        val final = learn(checkpoint, 1500, id = "session", planned = 1500)
        assertEquals(25, final.stardust); assertEquals(1500, final.totalEffectiveSeconds); assertEquals(25, final.sessions.single().baseStardust)
    }
    @Test fun R06_reopenedOccurrenceCannotReceiveAgain() {
        val world = learn(initial(), 600, occurrence = "task")
        val first = engine.executeCommand(world, command(world, WorldCommandKind.CLAIM_TASK_COMPLETION, occurrence = "task"))
        val second = engine.executeCommand(first.world, command(first.world, WorldCommandKind.CLAIM_TASK_COMPLETION, occurrence = "task").copy(completionVersion = 2))
        assertEquals("ALREADY_AWARDED", second.result.code); assertEquals(11, second.world.stardust); assertEquals(1, second.world.completionAwards.size)
    }
    @Test fun R07_fourQualifiedTasksOnlyThreeAwards() {
        var world = initial()
        repeat(4) { i ->
            world = learn(world, 600, occurrence = "task-$i")
            world = engine.executeCommand(world, command(world, WorldCommandKind.CLAIM_TASK_COMPLETION, occurrence = "task-$i")).world
        }
        assertEquals(43, world.stardust); assertEquals(3, world.completionAwards.size); assertEquals(4, world.completedOccurrences.size)
    }
    @Test fun R08_parentCannotEarnExtraCompletionReward() {
        val world = learn(initial(), 1800, occurrence = "parent")
        val result = engine.executeCommand(world, command(world, WorldCommandKind.CLAIM_TASK_COMPLETION, occurrence = "parent", isLeaf = false))
        assertEquals("INVALID_TASK", result.result.code); assertEquals(world.stardust, result.world.stardust)
    }
    @Test fun R09_oneSproutAt1500SecondsHarvestsAndContinues() {
        val world = learn(initial(), 1500)
        assertEquals(1, world.materials); assertEquals(600, world.plants.single().progressSeconds); assertEquals(1, world.harvestCount)
    }
    @Test fun R10_threeDifferentPlantsAtOneHour() {
        val world = learn(initial().copy(plants = listOf(PlantPlot("a"), PlantPlot("b", "moon_mint"), PlantPlot("c", "crystal_fern"))), 3600)
        assertEquals(listOf(4L, 2L, 1L), world.plants.map { it.harvests }); assertEquals(11, world.materials); assertEquals(900, world.plants[2].progressSeconds)
    }
    @Test fun R11_nextPlantChangesOnlyAfterCurrentHarvest() {
        val world = learn(initial().copy(plants = listOf(PlantPlot("plot-1", progressSeconds = 600, nextPlantId = "moon_mint"))), 900)
        assertEquals("moon_mint", world.plants.single().plantId); assertEquals(600, world.plants.single().progressSeconds); assertEquals(1, world.materials)
    }
    @Test fun R12_buildingFinishesOnceAndDoesNotAutoSpend() {
        val world = learn(initial().copy(build = ActiveProject("greenhouse_l1")), 1500)
        assertNull(world.build); assertEquals(1, world.buildCount); assertEquals(1, world.buildings["greenhouse"]); assertEquals(25, world.stardust)
    }
    @Test fun R13_insufficientFundsKeepsBusinessStateAndConsumesCommandSequence() {
        val world = initial().copy(totalEffectiveSeconds = 1800)
        val result = engine.executeCommand(world, command(world, WorldCommandKind.START_BUILD, "greenhouse_l1"))
        assertEquals("INSUFFICIENT_RESOURCE", result.result.code); assertEquals(world.revision, result.world.revision)
        assertEquals(0, result.world.stardust); assertNull(result.world.build); assertEquals(1, result.world.commandHighWater)
    }
    @Test fun R14_lostPurchaseResultReturnsReceiptWithoutDoubleSpend() {
        val world = initial().copy(stardust = 10)
        val buy = command(world, WorldCommandKind.BUY_DECOR, "path_light")
        val result = engine.executeCommand(world, buy)
        val replay = engine.executeCommand(result.world, buy)
        assertEquals(CommandStatus.DUPLICATE, replay.result.status); assertEquals(result.world, replay.world); assertEquals(5, replay.world.stardust); assertEquals(1, replay.world.inventory.size)
        assertEquals("SEQ_PAYLOAD_MISMATCH", engine.executeCommand(result.world, buy.copy(targetId = "planter")).result.code)
    }
    @Test fun R15_expiredReceiptNeverExecutesOldSequence() {
        val world = initial().copy(stardust = 10)
        val buy = command(world, WorldCommandKind.BUY_DECOR, "path_light")
        val purchased = engine.executeCommand(world, buy).world.copy(commandReceipts = emptyList())
        val replay = engine.executeCommand(purchased, buy)
        assertEquals("RESULT_EXPIRED", replay.result.code); assertEquals(purchased, replay.world)
    }
    @Test fun R16_layoutRejectionPreservesOwnershipAndPositions() {
        val world = initial().copy(inventory = listOf(InventoryItem("a", "bench", "event"), InventoryItem("b", "path_light", "event")), placements = listOf(Placement("a", 0, 0)))
        listOf(listOf(Placement("a", 0, 0), Placement("b", 1, 0)), listOf(Placement("a", 9, 2)), listOf(Placement("missing", 0, 0))).forEach { layout ->
            val rejected = engine.executeCommand(world, command(world, WorldCommandKind.APPLY_LAYOUT, placements = layout))
            assertEquals("INVALID_PLACEMENT", rejected.result.code); assertEquals(world.inventory, rejected.world.inventory); assertEquals(world.placements, rejected.world.placements)
        }
        val moved = engine.executeCommand(world, command(world, WorldCommandKind.APPLY_LAYOUT, placements = listOf(Placement("a", 5, 0, 90)))).world
        assertEquals(world.inventory, moved.inventory); assertEquals(1, moved.layoutVersion)
    }
    @Test fun R20_crossMidnightPausedIntervalsAndUtcChangesDoNotAddTime() {
        val start = Instant.parse("2026-09-12T15:59:30Z").toEpochMilli()
        val initial = initial()
        val session = session(initial, 90, start = start).copy(segments = listOf(FocusSegment("a", 0, 60, start, start + 60_000), FocusSegment("b", 1, 30, start + 660_000, start + 690_000)))
        val world = engine.applySession(initial, SessionUpdate("event", 1, session, true)).world
        assertEquals(90, world.totalEffectiveSeconds); assertEquals(30L, world.dailyEffectiveSeconds["2026-09-12"]); assertEquals(60L, world.dailyEffectiveSeconds["2026-09-13"])
        assertEquals(listOf(30L, 30L, 30L), world.sessions.single().segments.map { it.effectiveSeconds })
        assertEquals(listOf("2026-09-12", "2026-09-13", "2026-09-13"), world.sessions.single().segments.map { it.localDate })
        val unknown = session.copy(sessionId = "unknown", clockQuality = ClockQuality.UNKNOWN)
        val next = engine.applySession(world, SessionUpdate("event-2", 2, unknown, true)).world
        assertEquals(90, next.unknownDateSeconds); assertEquals(world.dailyEffectiveSeconds, next.dailyEffectiveSeconds)
    }
    @Test fun crossMidnightRecordFragmentsPreserveIdsAcrossCheckpointReplay() {
        val original = initial()
        val start = Instant.parse("2026-09-12T15:59:30Z").toEpochMilli()
        val before = session(original, 20, id = "midnight", planned = 120, start = start)
        val checkpoint = engine.applySession(original, SessionUpdate("event-1", 1, before, false)).world
        val crossing = before.copy(effectiveSeconds = 60, segments = listOf(before.segments.single().copy(effectiveSeconds = 60, endedAtUtc = start + 60_000)))
        val after = engine.applySession(checkpoint, SessionUpdate("event-2", 2, crossing, false)).world
        val afterIds = after.sessions.single().segments.map { it.segmentId }
        val final = crossing.copy(effectiveSeconds = 120, segments = listOf(crossing.segments.single().copy(effectiveSeconds = 120, endedAtUtc = start + 120_000)))
        val completed = engine.applySession(after, SessionUpdate("event-3", 3, final, true)).world
        assertEquals(afterIds, completed.sessions.single().segments.map { it.segmentId })
        assertEquals(listOf(30L, 90L), completed.sessions.single().segments.map { it.effectiveSeconds })
        assertEquals(120, completed.totalEffectiveSeconds); assertEquals(2, completed.stardust)
    }
    @Test fun R26_readOnlyIdleWorldHasNoPassageOfTimeGrowth() {
        val world = initial()
        repeat(100) { assertEquals(world, GameContent.json.decodeFromString<WorldSnapshot>(GameContent.json.encodeToString(WorldSnapshot.serializer(), world))) }
        assertEquals(0, world.stardust); assertEquals(0, world.plants.single().progressSeconds)
    }
    @Test fun R27_newPlotGetsOnlyTimeAfterBuildingCompletesAndCheckpointsAreInvariant() {
        val start = initial().copy(build = ActiveProject("greenhouse_l1"))
        val full = learn(start, 1500, id = "session", planned = 1500)
        var split = start
        (60L..1500L step 60).forEach { seconds -> split = learn(split, seconds, id = "session", planned = 1500, final = seconds == 1500L) }
        assertEquals(600, full.plants[0].progressSeconds); assertEquals(300, full.plants[1].progressSeconds)
        assertEquals(full.plants, split.plants); assertEquals(full.materials, split.materials); assertEquals(full.stardust, split.stardust)
        assertEquals(full.buildings, split.buildings); assertEquals(full.totalEffectiveSeconds, split.totalEffectiveSeconds)
    }
    @Test fun R28_terminalRejectionAdvancesHighWaterAndNextSequenceWorks() {
        val world = initial()
        val failed = engine.executeCommand(world, command(world, WorldCommandKind.BUY_DECOR, "path_light"))
        assertEquals("INSUFFICIENT_RESOURCE", failed.result.code); assertEquals(1, failed.world.commandHighWater)
        assertEquals(failed.result, engine.commandStatus(failed.world, "controller", 1))
        val rename = command(failed.world, WorldCommandKind.RENAME_PARTNER).copy(partnerName = "芽芽二号")
        val renamed = engine.executeCommand(failed.world, rename)
        assertEquals(CommandStatus.APPLIED, renamed.result.status); assertEquals(2, renamed.world.commandHighWater)
        assertEquals("COMMAND_SEQ_GAP", engine.executeCommand(renamed.world, rename.copy(commandSeq = 4, expectedRevision = renamed.world.revision)).result.code)
    }
    @Test fun craftingAndMilestoneInventoryAreGrantedExactlyOnce() {
        val initial = initial().copy(stardust = 100, materials = 50, buildings = mapOf("habitat" to 1, "workshop" to 1))
        val crafting = engine.executeCommand(initial, command(initial, WorldCommandKind.START_CRAFT, "terrarium")).world
        val done = learn(crafting, 600)
        assertEquals(1, done.craftCount); assertNull(done.craft); assertEquals(1, done.inventory.count { it.itemId == "terrarium" })
        assertEquals(1, done.inventory.count { it.itemId == "partner_cap" }); assertEquals(1, done.inventory.count { it.itemId == "first_light" })
    }
    @Test fun busySessionRejectsAndDoesNotSilentlyQueueCommand() {
        val world = initial().copy(stardust = 100)
        val result = engine.executeCommand(world, command(world, WorldCommandKind.BUY_DECOR, "path_light"), busy = true)
        assertEquals("BUSY_SESSION", result.result.code); assertEquals(100, result.world.stardust); assertEquals(1, result.world.commandHighWater)
    }
    @Test fun completionDeclarationDateSurvivesDelayedSyncAndCannotReopenQuota() {
        var world = initial()
        repeat(4) { index ->
            world = learn(world, 600, occurrence = "task-$index")
            world = engine.executeCommand(world, command(world, WorldCommandKind.CLAIM_TASK_COMPLETION, occurrence = "task-$index").copy(sourceDate = "2026-09-13")).world
        }
        assertEquals(setOf("2026-09-13"), world.completionAwards.map { it.sourceDate }.toSet())
        val reopen = engine.executeCommand(world, command(world, WorldCommandKind.CLAIM_TASK_COMPLETION, occurrence = "task-3").copy(sourceDate = "2026-09-14", completionVersion = 2))
        assertEquals("COMPLETION_ALREADY_PROCESSED", reopen.result.code); assertEquals(world.stardust, reopen.world.stardust)
    }
    @Test fun unknownDateStillAllowsBaseGrowthButCannotApproveDailyAward() {
        val original = initial()
        val unknown = session(original, 600, occurrence = "task").copy(clockQuality = ClockQuality.UNKNOWN)
        val world = engine.applySession(original, SessionUpdate("event", 1, unknown, true)).world
        val result = engine.executeCommand(world, command(world, WorldCommandKind.CLAIM_TASK_COMPLETION, occurrence = "task").copy(sourceDate = "2026-09-12"))
        assertEquals(10, world.stardust); assertEquals("CLOCK_UNCERTAIN", result.result.code)
        val afterClockSync = engine.executeCommand(result.world,
            command(result.world, WorldCommandKind.CLAIM_TASK_COMPLETION, occurrence = "task").copy(sourceDate = "2026-09-12"), clockQuality = ClockQuality.SYNCED)
        assertEquals("OK", afterClockSync.result.code); assertEquals(11, afterClockSync.world.stardust)
        assertEquals(600, afterClockSync.world.unknownDateSeconds)
    }
}
