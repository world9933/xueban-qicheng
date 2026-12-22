package com.example.studyrpg.v3

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import com.example.studyrpg.legacyProfileRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.studyrpg.MainActivity
import com.example.studyrpg.core.database.*
import com.example.studyrpg.feature.tasks.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TaskTreeLayoutTest {
    @get:Rule val compose=createComposeRule()

    @Test fun fiveLevelsUseEqualLeadingWidthsAndNeverMoveLeafTitlesLeft() {
        val titles=listOf("数学", "章二", "节 3", "例题复习", "独立完成练习")
        val nodes=(1..5).map { level -> TaskNodeEntity("n$level","list",if(level==1) null else "n${level-1}",titles[level-1]) }
        val workspace=TaskWorkspace(listOf(TaskListEntity("list","数学")),nodes)
        val rows=TaskTreePresentation.rows(workspace,1,"",null,emptySet(),false,false,LocalDate.of(2026,9,12))
        var compact by mutableStateOf(false)
        var expectedStep=20
        compose.setContent {
            val base=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density,if(compact) 2f else 1f)) {
                MaterialTheme(colorScheme=if(compact) darkColorScheme() else lightColorScheme()) {
                    androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                    BoxWithConstraints(Modifier.width(if(compact) 320.dp else 480.dp)) {
                        expectedStep=TaskTreePresentation.indentStepDp(maxWidth.value,LocalDensity.current.fontScale)
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                            rows.forEach { row -> TaskTreeItem(row,expectedStep.dp,false,false,false,"",false,{},{},{},{},{}) }
                        }
                    }
                    }
                    }
                }
            }
        }
        repeat(2) { mode ->
            compose.runOnIdle { compact=mode==1 }
            compose.waitForIdle()
            val positions=(1..5).map { level ->
                val bounds=compose.onNodeWithTag("task-leading-n$level",useUnmergedTree=true).getUnclippedBoundsInRoot()
                assertEquals(48f,(bounds.right-bounds.left).value,.1f)
                compose.onNodeWithTag("task-title-n$level",useUnmergedTree=true).getUnclippedBoundsInRoot().left.value
            }
            positions.zipWithNext().forEach { (parent,child) -> assertEquals(expectedStep.toFloat(),child-parent,.1f) }
            (1..4).forEach { level -> compose.onNodeWithTag("task-status-n$level").assert(hasClickAction()).assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState)) }
            compose.onNodeWithTag("task-status-n5").assertIsOff()
            val instrumentation=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            val evidence=java.io.File(instrumentation.targetContext.getExternalFilesDir(null),
                "qa/task-tree-${if(mode==0) "default" else "320dp-font200-dark"}.png")
            check(evidence.parentFile!!.isDirectory || evidence.parentFile!!.mkdirs())
            instrumentation.uiAutomation.takeScreenshot().also { bitmap ->
                evidence.outputStream().use { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) }
                bitmap.recycle()
            }
        }
    }
}

@RunWith(AndroidJUnit4::class)
class TaskTreeInteractionTest {
    @get:Rule val compose=legacyProfileRule()

    @Test fun parentExpansionSurvivesRecreationAndBatchCompletionRequiresCountedConfirmation(): Unit {
        val db=StudyDatabase.open(compose.activity,"real")
        val tasks=TaskRepository(db)
        val marker=UUID.randomUUID().toString().take(8)
        val date=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()
        val fixture=runBlocking {
            tasks.initialize()
            val list=db.dao().lists().first { it.deletedAt==null }.id
            val parent=tasks.saveTask(TaskEdit(listId=list,title="层级验收$marker",planDate=date))
            val first=tasks.saveTask(TaskEdit(listId=list,parentId=parent,title="第一步$marker",planDate=date))
            val second=tasks.saveTask(TaskEdit(listId=list,parentId=parent,title="第二步$marker",planDate=date))
            listOf(parent,first,second)
        }
        val parent=fixture.first()
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithText("任务",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("任务",useUnmergedTree=true).performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-workspace").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("task-workspace").performScrollToNode(hasTestTag("task-row-$parent"))
            compose.onNodeWithTag("task-title-$parent",useUnmergedTree=true).performClick()
            compose.onNodeWithTag("task-status-$parent").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription,"已折叠"))
            compose.onNodeWithTag("task-row-${fixture[1]}").assertDoesNotExist()
            assertTrue(runBlocking { db.dao().occurrences().filter { it.nodeId in fixture.drop(1) }.all { it.status=="OPEN" } })

            compose.activityRule.scenario.recreate()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-workspace").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("task-workspace").performScrollToNode(hasTestTag("task-row-$parent"))
            compose.onNodeWithTag("task-status-$parent").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription,"已折叠"))
            compose.onNodeWithTag("task-status-$parent").performClick()
            compose.onNodeWithTag("task-more-$parent").performClick()
            compose.onNodeWithText("完成全部子任务").performClick()
            compose.onNodeWithText("将完成 2 项子任务。",substring=true).assertIsDisplayed()
            assertTrue(runBlocking { db.dao().occurrences().filter { it.nodeId in fixture.drop(1) }.all { it.status=="OPEN" } })
            compose.onNodeWithText("确认").performClick()
            compose.waitUntil(10_000) { runBlocking { db.dao().occurrences().filter { it.nodeId in fixture.drop(1) }.all { it.status=="COMPLETED" } } }
        } finally { runBlocking { tasks.softDelete(parent) } }
    }
}
