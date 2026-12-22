package com.example.studyrpg.v2

import androidx.compose.ui.test.*
import com.example.studyrpg.legacyProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.MainActivity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.feature.tasks.TaskRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class UiSmokeTest {
    @get:Rule val compose = legacyProfileRule()

    @Test fun previewTaskPersistsThroughActivityRecreationAndFourPagesRemainReachable() {
        compose.waitUntil(15000) { compose.onAllNodesWithText("星芽基地").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("星芽基地").assertIsDisplayed()
        compose.onNodeWithText("任务", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("task-workspace").performScrollToNode(hasText("添加任务"))
        compose.waitUntil(10000) { compose.onAllNodes(hasText("添加任务") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("添加任务").performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(10000) { compose.onAllNodesWithText("任务标题").fetchSemanticsNodes().isNotEmpty() }
        val title = "界面验收-${UUID.randomUUID().toString().take(8)}"
        compose.onNodeWithText("任务标题").performTextInput(title)
        compose.onNode(hasText("任务标题") and hasSetTextAction()).assertTextContains(title)
        // This smoke test verifies saving and recreation. Invoke the same accessible click action
        // so an opening IME cannot move the footer between coordinate lookup and touch dispatch.
        // LongInputUiTest separately retains its physical click with the IME visibly open.
        compose.onNodeWithText("保存任务").assertIsEnabled()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { assertTrue(it()) }
        compose.waitUntil(10000) { compose.onAllNodesWithText("任务标题").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("task-workspace").performScrollToNode(hasText(title))
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15000) { compose.onAllNodesWithTag("task-workspace").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("task-workspace").performScrollToNode(hasText(title))
        compose.onNodeWithText(title).assertIsDisplayed()
        val db = StudyDatabase.open(compose.activity, "real")
        val created = runBlocking { db.dao().nodes().single { it.title == title } }
        assertTrue(created.planDate != null)
        compose.onNodeWithText("足迹", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("设备", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("家园", useUnmergedTree = true).performClick()
        compose.onNodeWithText("星芽基地").assertIsDisplayed()
        // Clean only the record this test created, preserving unrelated user data.
        runBlocking { TaskRepository(db).softDelete(created.id) }
    }
}
