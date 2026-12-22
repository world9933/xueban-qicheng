package com.example.studyrpg.v5

import com.example.studyrpg.core.database.TaskNodeEntity
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.feature.tasks.*
import org.junit.Assert.*
import org.junit.Test

class TaskDraftCompatibilityTest {
    @Test fun oldFlatAndWrappedDraftsDoNotInventLockPreference() {
        val flat="""{"listId":"list","title":"原有未保存任务"}"""
        val wrapped="""{"form":$flat,"recurrence":"DAILY","weekdays":[2],"onlyThisOccurrence":true}"""
        assertFalse(requireNotNull(TaskDraftCompatibility.restore(flat,emptyList())).form.lockRequired)
        val restored=requireNotNull(TaskDraftCompatibility.restore(wrapped,emptyList()))
        assertFalse(restored.form.lockRequired)
        assertEquals("DAILY",restored.recurrence)
        assertEquals(listOf(2),restored.weekdays)
        assertTrue(restored.onlyThisOccurrence)
        assertTrue(TaskEdit(listId="list",title="全新任务").lockRequired)
    }

    @Test fun legacyEditsRetainCurrentPreferencesWhileExplicitNewDraftOverridesThem() {
        val previous=TaskNodeEntity(id="old",listId="list",title="已有任务",lockRequired=true,projectId="warp",companionId="yaya",sendToDevice=false,voyageGoalId="deep_echo",plannedMinutes=60)
        val raw="""{"form":{"id":"old","listId":"list","title":"继续编辑"}}"""
        val restored=requireNotNull(TaskDraftCompatibility.restore(raw,listOf(previous)))
        assertTrue(restored.form.lockRequired)
        assertEquals("warp",restored.form.projectId)
        assertEquals("yaya",restored.form.companionId)
        assertFalse(restored.form.sendToDevice)
        assertEquals("deep_echo",restored.form.voyageGoalId)
        assertEquals(60,restored.form.plannedMinutes)
        val changed=restored.copy(form=restored.form.copy(lockRequired=false,projectId=null,companionId=null,sendToDevice=true))
        assertEquals(changed,TaskDraftCompatibility.restore(GameContent.json.encodeToString(changed),listOf(previous)))
        assertNull(TaskDraftCompatibility.restore("broken",emptyList()))
    }
}
