package com.example.studyrpg.expedition.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.expedition.core.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real three-key UI through the reducer; only temporary in-memory worlds are used. */
class WallCollisionUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun reducedMotionStillShowsEachCommittedWallPulseAndReloadDoesNotReplay(): Unit {
        val content = InstrumentationRegistry.getInstrumentation().targetContext.assets
            .open(ExpeditionContent.ASSET_PATH).bufferedReader().use { ExpeditionContent.parse(it.readText()) }
        val reducer = ExpeditionReducer(content)
        val world = mutableStateOf(ExpeditionSnapshot("collision-ui", "device", "controller", "expedition-demo",
            rulesVersion = 2, contentVersion = 1, snapshotSchemaVersion = 1, assetVersion = 2))
        val screenGeneration = mutableIntStateOf(0)
        var time = 0L
        fun send(kind: ExpeditionActionKind, expedition: Int? = null, checkpoint: FocusCheckpoint? = null) {
            val before = world.value
            world.value = reducer.reduce(before, ExpeditionAction("action-${before.lastActionSeq + 1}",
                before.lastActionSeq + 1, before.worldId, kind = kind, expeditionId = expedition, checkpoint = checkpoint)).snapshot
        }
        fun input(button: GameButton, phase: ButtonPhase) {
            val before = world.value
            world.value = reducer.reduce(before, ExpeditionAction("action-${before.lastActionSeq + 1}",
                before.lastActionSeq + 1, before.worldId, kind = ExpeditionActionKind.INPUT,
                button = button, buttonPhase = phase, monotonicMillis = ++time)).snapshot
        }
        send(ExpeditionActionKind.SKIP_TUTORIAL)
        send(ExpeditionActionKind.CREDIT_FOCUS, checkpoint = FocusCheckpoint("focus", 1200))
        send(ExpeditionActionKind.SELECT_EXPEDITION, expedition = 1)
        send(ExpeditionActionKind.ENTER_MAP)
        input(GameButton.K1, ButtonPhase.DOWN); input(GameButton.K1, ButtonPhase.UP)
        val position = world.value.active!!.position
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    key(screenGeneration.intValue) {
                        ExpeditionHardwareScreen(world.value, content, ::input, reduceMotion = true)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("ExpeditionCollisionFeedback").assertDoesNotExist()
        repeat(2) {
            compose.onNodeWithTag("ExpeditionKeyK2").performSemanticsAction(SemanticsActions.OnClick) { click -> assertTrue(click()) }
            compose.mainClock.advanceTimeBy(32)
            compose.onNodeWithTag("ExpeditionCollisionFeedback").assertIsDisplayed()
                .assertContentDescriptionEquals("碰到障碍，原地停留")
            assertEquals(position, world.value.active!!.position)
            assertEquals("WALL_BLOCKED", world.value.receipts.last().result.code)
            compose.mainClock.advanceTimeBy(240)
            compose.onNodeWithTag("ExpeditionCollisionFeedback").assertDoesNotExist()
        }
        val saved = ExpeditionContent.json.encodeToString(world.value)
        compose.runOnIdle {
            world.value = ExpeditionContent.json.decodeFromString(saved)
            screenGeneration.intValue++
        }
        compose.mainClock.advanceTimeBy(32)
        compose.onNodeWithTag("ExpeditionCollisionFeedback").assertDoesNotExist()
        assertEquals(position, world.value.active!!.position)
    }
}
