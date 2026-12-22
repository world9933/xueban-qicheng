package com.example.studyrpg.v2

import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import com.example.studyrpg.legacyProfileRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.example.studyrpg.MainActivity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.feature.tasks.TaskRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Run on a dedicated emulator with the software keyboard enabled, including at 320 dp/font scale 2. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class LongInputUiTest {
    @get:Rule val compose = legacyProfileRule()

    @Test
    fun maximumChineseFieldsSurviveRecreationAndSaveAboveIme(): Unit {
        val marker = UUID.randomUUID().toString().replace("-", "").take(12)
        val title = ("长文验收${marker}：" + "每天认真读书记录思考慢慢完成学习计划".repeat(10)).take(120)
        val note = ("长文备注${marker}\n" + "今天阅读一段文字，记录问题与收获；明天继续完成学习计划。\n".repeat(200)).take(5000)
        assertEquals(120, title.codePointCount(0, title.length))
        assertEquals(5000, note.codePointCount(0, note.length))

        val database = StudyDatabase.open(compose.activity, "real")
        try {
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("星芽基地").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("任务", useUnmergedTree = true).performClick()
            compose.onNodeWithTag("task-workspace").performScrollToNode(hasText("添加任务"))
            waitForEnabledText("添加任务")
            compose.onNodeWithText("添加任务").performScrollTo().assertIsDisplayed().performClick()

            waitForField("任务标题")
            field("任务标题").performScrollTo().performClick().performTextInput(title)
            waitForEnabledText("更多：备注、日期、清单与重复")
            compose.onNodeWithText("更多：备注、日期、清单与重复")
                .performScrollTo().assertIsDisplayed().performClick()
            waitForField("备注")
            field("备注").performScrollTo().performClick().performTextInput(note)
            assertEditorText("任务标题", title)
            assertEditorText("备注", note)
            assertSaveAboveIme()

            // Rebuild the actual Activity while both fields are still unsaved.
            compose.activityRule.scenario.recreate()
            waitForField("任务标题")
            waitForField("备注")
            assertEditorText("任务标题", title)
            assertEditorText("备注", note)

            // A 5000-character field can be taller than the viewport. Its own click action
            // requests focus and shows the IME without tapping an offscreen center point.
            field("备注").performScrollTo().performSemanticsAction(SemanticsActions.OnClick) { click ->
                assertTrue("The restored note field must accept focus", click())
            }
            assertSaveAboveIme()
            // Do not dismiss the keyboard or scroll the footer into view before this click.
            compose.onNodeWithText("保存任务").assertIsDisplayed().assertIsEnabled().performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasText("任务标题") and hasSetTextAction()).fetchSemanticsNodes().isEmpty() &&
                    runBlocking { database.dao().nodes().any { it.title == title && it.deletedAt == null } }
            }

            val saved = runBlocking { database.dao().nodes().single { it.title == title && it.deletedAt == null } }
            assertEquals("The full title must reach Room unchanged", title, saved.title)
            assertEquals("The full note, including newlines, must reach Room unchanged", note, saved.note)
            assertEquals(120, saved.title.codePointCount(0, saved.title.length))
            assertEquals(5000, saved.note.codePointCount(0, saved.note.length))
            assertNotNull(saved.planDate)
        } finally {
            // Never clear the shared real-profile database or delete unrelated records.
            // On an earlier UI failure an unsaved draft remains available for diagnosis.
            runBlocking {
                val repository = TaskRepository(database)
                database.dao().nodes().filter { it.title == title && it.deletedAt == null }.forEach {
                    repository.softDelete(it.id)
                    assertNotNull(database.dao().node(it.id)?.deletedAt)
                }
            }
        }
    }

    private fun field(label: String) = compose.onNode(hasText(label) and hasSetTextAction())

    private fun waitForField(label: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(label) and hasSetTextAction() and isEnabled())
                .fetchSemanticsNodes().size == 1
        }
    }

    private fun waitForEnabledText(text: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().size == 1
        }
    }

    private fun assertEditorText(label: String, expected: String) {
        assertEquals(label, expected, field(label).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    private fun assertSaveAboveIme() {
        field("备注").assertIsFocused()
        compose.waitUntil(15_000) {
            compose.runOnUiThread {
                // The editor owns a Dialog window, so Activity decor insets are insufficient.
                WindowInspector.getGlobalWindowViews().any { root ->
                    root.hasWindowFocus() && ViewCompat.getRootWindowInsets(root)
                        ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                }
            }
        }
        waitForEnabledText("保存任务")
        compose.onNodeWithText("保存任务").assertIsDisplayed().assertIsEnabled()
    }
}
