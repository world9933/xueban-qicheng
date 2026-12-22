package com.example.studyrpg.core.game

import com.example.studyrpg.core.model.*
import org.junit.Assert.*
import org.junit.Test

class GameAbandonCommandTest {
    private val content = GameContent.parse(javaClass.classLoader!!.getResource("game_rules.v1.json")!!.readText(), javaClass.classLoader!!.getResource("game_catalog.v1.json")!!.readText())
    private val engine = GameEngine(content.rules, content.catalog)
    private fun initial() = engine.newWorld("world", "device", "controller").copy(stardust = 100, materials = 50)
    private fun purchase(world: WorldSnapshot) = WorldCommand("purchase-${world.commandHighWater + 1}", world.commandHighWater + 1,
        world.controllerId, world.worldId, world.worldEpoch, world.revision, kind = WorldCommandKind.BUY_DECOR, targetId = "path_light")

    @Test fun staleCancellationChangesOnlyCommandLedgerAndPreservesOriginalIntent() {
        val world = initial().copy(revision = 17, lastEventSeq = 23, build = ActiveProject("greenhouse_l1", 100), craft = ActiveProject("terrarium", 42))
        val command = purchase(world).copy(expectedRevision = 0, rulesVersion = 999)
        val cancelled = engine.abandonCommand(world, command)
        assertEquals(CommandStatus.REJECTED, cancelled.result.status)
        assertEquals("USER_CANCELLED", cancelled.result.code)
        assertEquals(17L, cancelled.result.worldRevision)
        assertEquals(23L, cancelled.result.eventSeq)
        assertNull(cancelled.event)
        assertEquals(world, cancelled.world.copy(commandHighWater = world.commandHighWater, commandReceipts = world.commandReceipts))
        assertEquals(1L, cancelled.world.commandHighWater)
        val receipt = cancelled.world.commandReceipts.single()
        assertEquals(command.commandId, receipt.commandId)
        assertEquals(command.commandSeq, receipt.commandSeq)
        assertEquals(cancelled.result, receipt.result)
        assertTrue(receipt.payloadDigest.matches(Regex("[a-f0-9]{64}")))
        // The regular execution path validates the exact same original digest and cannot execute it.
        assertEquals(cancelled.result, engine.executeCommand(cancelled.world, command).result)
    }

    @Test fun repeatedCancellationAndLateExecutionNeverSpendAndNextSequenceWorks() {
        val world = initial()
        val command = purchase(world)
        val first = engine.abandonCommand(world, command)
        val repeated = engine.abandonCommand(first.world, command)
        assertEquals(first, repeated)
        val lateExecution = engine.executeCommand(repeated.world, command)
        assertEquals(first, lateExecution)
        val next = engine.executeCommand(lateExecution.world, purchase(lateExecution.world))
        assertEquals(CommandStatus.APPLIED, next.result.status)
        assertEquals(2L, next.world.commandHighWater)
        assertEquals(95L, next.world.stardust)
        assertEquals(1, next.world.inventory.count { it.itemId == "path_light" })
    }

    @Test fun cancellingAnAlreadyAppliedCommandReturnsItsOriginalSuccessWithoutUndoingOrCharging() {
        val world = initial()
        val command = purchase(world)
        val applied = engine.executeCommand(world, command)
        val cancellation = engine.abandonCommand(applied.world, command)
        assertEquals(applied.world, cancellation.world)
        assertEquals(applied.result, cancellation.result)
        assertEquals(CommandStatus.APPLIED, cancellation.result.status)
        assertNull(cancellation.event)
    }

    @Test fun cancellingAnAlreadyRejectedCommandPreservesItsOriginalReason() {
        val world = initial()
        val command = purchase(world)
        val rejected = engine.executeCommand(world, command, busy = true)
        val cancelled = engine.abandonCommand(rejected.world, command)
        assertEquals("BUSY_SESSION", cancelled.result.code)
        assertEquals(rejected, cancelled)
    }

    @Test fun invalidIdentitySequenceAndChangedPayloadCannotConsumeOrReplaceReceipts() {
        val world = initial()
        val command = purchase(world)
        listOf(command.copy(controllerId = "other"), command.copy(worldId = "other"), command.copy(worldEpoch = 2)).forEach {
            val result = engine.abandonCommand(world, it)
            assertEquals("UNPAIRED", result.result.code)
            assertEquals(world, result.world)
        }
        val gap = engine.abandonCommand(world, command.copy(commandSeq = 2))
        assertEquals("COMMAND_SEQ_GAP", gap.result.code)
        assertEquals(world, gap.world)
        val cancelled = engine.abandonCommand(world, command)
        listOf(command.copy(commandId = "replacement"), command.copy(targetId = "planter"),
            command.copy(expectedRevision = 1), command.copy(rulesVersion = 2)).forEach {
            val conflict = engine.abandonCommand(cancelled.world, it)
            assertEquals("SEQ_PAYLOAD_MISMATCH", conflict.result.code)
            assertEquals(cancelled.world, conflict.world)
            assertNull(conflict.event)
        }
    }

    @Test fun expiredCancellationResultNeverReusesConsumedSequence() {
        val compactEngine = GameEngine(content.rules.copy(retainedCommandResults = 1), content.catalog)
        val world = initial()
        val firstCommand = purchase(world)
        val first = compactEngine.abandonCommand(world, firstCommand)
        val second = compactEngine.abandonCommand(first.world, purchase(first.world))
        val expired = compactEngine.abandonCommand(second.world, firstCommand)
        assertEquals("RESULT_EXPIRED", expired.result.code)
        assertEquals(second.world, expired.world)
        assertEquals(2L, expired.world.commandHighWater)
        assertEquals(100L, expired.world.stardust)
    }
}
