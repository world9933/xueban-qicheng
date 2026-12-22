package com.example.studyrpg.expedition.ui

import androidx.compose.material3.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.example.studyrpg.app.AppController
import com.example.studyrpg.feature.tasks.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FirstTaskEditorTest {
    @get:Rule val compose = createComposeRule()
    @Test fun titleOnlySavesWithLockDefaultAndNoUnusedChoices() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val guard = ExactDemoNamespaceGuard(context, "expedition-simulator")
        val store = ViewModelStore()
        lateinit var controller: AppController
        try {
            guard.prepare()
            compose.runOnUiThread { controller=AppController(context,"expedition-simulator"); store.put("test",controller) }
            compose.waitUntil(20000) { controller.state.loaded && controller.state.tasks.activeLists.isNotEmpty() }
            // An old ordinary-focus preference must not override the new task default.
            runBlocking { controller.tasks.saveTask(TaskEdit(listId=controller.state.tasks.activeLists.first().id,title="旧普通任务",lockRequired=false)) }
            compose.setContent { MaterialTheme { Surface { TasksScreen(controller,learningContext=TaskLearningContext(),simpleTaskEditor=true) } } }
            compose.onNodeWithTag("task-workspace").performScrollToNode(hasText("添加任务"))
            compose.onNodeWithText("添加任务").performClick()
            compose.onNodeWithTag("TaskSave").assertIsNotEnabled()
            compose.onNodeWithTag("task-lock-required").assertIsOn()
            listOf("学习安排","今天学习","以后学习","航行目标：","支持项目：","同行伙伴：").forEach {
                compose.onNodeWithText(it,substring=true).assertDoesNotExist()
            }
            compose.onNodeWithTag("task-planned-minutes").assertDoesNotExist()
            compose.onNodeWithText("任务标题").performTextInput("只填标题即可保存")
            compose.onNodeWithTag("TaskSave").assertIsEnabled().assertIsDisplayed().performClick()
            compose.waitUntil(10000) { controller.state.tasks.activeNodes.any { it.title=="只填标题即可保存" } }
            val saved=controller.state.tasks.activeNodes.single { it.title=="只填标题即可保存" }
            assertTrue(saved.lockRequired); assertTrue(saved.sendToDevice)
            assertEquals(AppController.today(),saved.planDate)
            assertNull(saved.projectId);assertNull(saved.companionId);assertNull(saved.voyageGoalId)
            runBlocking { assertTrue(controller.tasks.deviceQueue().items.any { it.nodeId==saved.id }) }
            compose.onNodeWithText("添加任务").performClick()
            compose.onNodeWithText("任务标题").performTextInput("键盘完成保存")
            compose.onNodeWithText("任务标题").performImeAction()
            compose.waitUntil(10000) { controller.state.tasks.activeNodes.any { it.title=="键盘完成保存" } }
        } finally {
            compose.runOnUiThread { store.clear() }
            guard.restore()
        }
    }
}
