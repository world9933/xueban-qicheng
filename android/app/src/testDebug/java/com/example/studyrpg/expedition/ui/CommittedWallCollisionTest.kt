package com.example.studyrpg.expedition.ui

import com.example.studyrpg.expedition.core.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class CommittedWallCollisionTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource("expedition/content.v1.json")!!.readText())
    private val reducer = ExpeditionReducer(content)

    private inner class Game {
        var snapshot = ExpeditionSnapshot("collision-world", "device", "controller", "expedition-demo",
            rulesVersion = 2, contentVersion = 1, snapshotSchemaVersion = 1, assetVersion = 2)
        private var time = 0L
        init {
            send(ExpeditionActionKind.SKIP_TUTORIAL)
            send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("focus", 1200))
            send(ExpeditionActionKind.SELECT_EXPEDITION, expedition = 1)
            send(ExpeditionActionKind.ENTER_MAP)
            key(GameButton.K1) // Start (1,1), now facing the north wall.
        }
        private fun send(kind: ExpeditionActionKind, expedition: Int? = null, checkpoint: FocusCheckpoint? = null) {
            snapshot = reducer.reduce(snapshot, ExpeditionAction("action-${snapshot.lastActionSeq + 1}",
                snapshot.lastActionSeq + 1, snapshot.worldId, kind = kind, expeditionId = expedition, checkpoint = checkpoint)).snapshot
        }
        fun input(button: GameButton, phase: ButtonPhase): ExpeditionReduction = reducer.reduce(snapshot,
            ExpeditionAction("action-${snapshot.lastActionSeq + 1}", snapshot.lastActionSeq + 1, snapshot.worldId,
                kind = ExpeditionActionKind.INPUT, button = button, buttonPhase = phase, monotonicMillis = ++time))
            .also { snapshot = it.snapshot }
        fun key(button: GameButton): ExpeditionReduction { input(button, ButtonPhase.DOWN); return input(button, ButtonPhase.UP) }
        fun reload() { snapshot = ExpeditionContent.json.decodeFromString(ExpeditionContent.json.encodeToString(snapshot)) }
    }

    @Test fun eachCommittedCollisionTriggersAgainEvenWhenTheMessageIsIdentical() {
        val game = Game()
        val tracker = CommittedWallCollisionTracker(game.snapshot)
        val position = game.snapshot.active!!.position
        val economy = game.snapshot.focus
        var firstMessage: String? = null
        repeat(2) {
            game.input(GameButton.K2, ButtonPhase.DOWN)
            assertTrue(tracker.consume(game.snapshot).isEmpty())
            val collision = game.input(GameButton.K2, ButtonPhase.UP)
            assertEquals("WALL_BLOCKED", collision.result.code)
            assertEquals(listOf(collision.result.localActionSeq), tracker.consume(game.snapshot))
            assertTrue(tracker.consume(game.snapshot).isEmpty())
            assertEquals(position, game.snapshot.active!!.position)
            assertEquals(economy, game.snapshot.focus)
            if (firstMessage == null) firstMessage = game.snapshot.message else assertEquals(firstMessage, game.snapshot.message)
        }
    }

    @Test fun conflatedSnapshotsDeliverEveryNewWallReceiptAndIgnoreLaterKeyDown() {
        val game = Game()
        val tracker = CommittedWallCollisionTracker(game.snapshot)
        val first = game.key(GameButton.K2).result.localActionSeq
        val second = game.key(GameButton.K2).result.localActionSeq
        game.input(GameButton.K3, ButtonPhase.DOWN)
        assertEquals(listOf(first, second), tracker.consume(game.snapshot))
        assertTrue(tracker.consume(game.snapshot).isEmpty())
        game.input(GameButton.K3, ButtonPhase.UP)
        assertTrue(tracker.consume(game.snapshot).isEmpty())
    }

    @Test fun loadedFailedSnapshotAndOlderPresentationsNeverReplayButANewCollisionDoes() {
        val game = Game()
        val beforeCollision = game.snapshot
        game.key(GameButton.K2)
        game.reload()
        val tracker = CommittedWallCollisionTracker(game.snapshot)
        assertTrue(tracker.consume(game.snapshot).isEmpty())
        assertTrue(tracker.consume(beforeCollision).isEmpty())
        assertTrue(tracker.consume(game.snapshot).isEmpty())
        val next = game.key(GameButton.K2).result.localActionSeq
        assertEquals(listOf(next), tracker.consume(game.snapshot))
        game.reload()
        assertTrue(tracker.consume(game.snapshot).isEmpty())
        assertTrue(CommittedWallCollisionTracker(game.snapshot).consume(game.snapshot).isEmpty())
        assertTrue(tracker.consume(game.snapshot.copy(worldId = "different-loaded-world")).isEmpty())
    }

    @Test fun v4SemanticDirectionReportsAndReplaysNeitherWallNorRestoredFailure() {
        var snapshot = reducer.newWorld("v4-collision", "device", "controller", "expedition-demo")
        fun send(kind: ExpeditionActionKind, input: DeviceInput? = null): ExpeditionReduction {
            return reducer.reduce(snapshot, ExpeditionAction("v4-${snapshot.lastActionSeq + 1}", snapshot.lastActionSeq + 1,
                snapshot.worldId, kind = kind, deviceInput = input)).also { snapshot = it.snapshot }
        }
        send(ExpeditionActionKind.TUTORIAL)
        val tracker = CommittedWallCollisionTracker(snapshot)
        val position = snapshot.active!!.position
        repeat(2) {
            val result = send(ExpeditionActionKind.DEVICE_INPUT, DeviceInput.UP)
            assertEquals("PATH_BLOCKED", result.result.code)
            assertEquals(listOf(result.result.localActionSeq), tracker.consume(snapshot))
            assertTrue(tracker.consume(snapshot).isEmpty())
            assertEquals(position, snapshot.active!!.position)
        }
        val restored = ExpeditionContent.json.decodeFromString<ExpeditionSnapshot>(ExpeditionContent.json.encodeToString(snapshot))
        assertTrue(CommittedWallCollisionTracker(restored).consume(restored).isEmpty())
    }
}
