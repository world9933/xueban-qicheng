package com.example.studyrpg.v3

import com.example.studyrpg.core.database.TaskListEntity
import com.example.studyrpg.core.database.TaskNodeEntity
import com.example.studyrpg.core.database.TaskOccurrenceEntity
import com.example.studyrpg.feature.tasks.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class TaskTreePresentationTest {
    private val date=LocalDate.of(2026,9,12)
    private fun node(id:String,parent:String?=null,plan:String?=null,list:String="list")=TaskNodeEntity(id,list,parent,title=id,planDate=plan)
    private fun occurrence(id:String,complete:Boolean=false)=TaskOccurrenceEntity(TaskRules.occurrenceId(id),id,
        status=if(complete) "COMPLETED" else "OPEN",titleSnapshot=id,listNameSnapshot="学习收件箱")
    private fun workspace(nodes:List<TaskNodeEntity>,occurrences:List<TaskOccurrenceEntity> = emptyList())=
        TaskWorkspace(listOf(TaskListEntity("list","学习收件箱"),TaskListEntity("other","另一清单")),nodes,occurrences)
    private fun rows(workspace:TaskWorkspace,filter:Int=1,query:String="",list:String?=null,collapsed:Set<String> = emptySet())=
        TaskTreePresentation.rows(workspace,filter,query,list,collapsed,false,false,date)

    @Test fun fiveLevelsAndSiblingLeafKeepTheirActualDepth() {
        val ws=workspace(listOf(node("数学"),node("章二","数学"),node("节3","章二"),node("例题","节3"),node("验证","例题"),node("节4","章二")))
        val projection=rows(ws).associateBy { it.node.id }
        assertEquals(listOf(1,2,3,4,5),listOf("数学","章二","节3","例题","验证").map { projection.getValue(it).depth })
        assertEquals(3,projection.getValue("节4").depth)
        assertFalse(projection.getValue("验证").isParent)
        assertEquals(20,TaskTreePresentation.indentStepDp(360f,1.49f))
        assertEquals(12,TaskTreePresentation.indentStepDp(359f,1f))
        assertEquals(12,TaskTreePresentation.indentStepDp(800f,1.5f))
    }

    @Test fun todayFilterKeepsOnlyNecessaryAncestorsAndRespectsCollapsedGroups() {
        val ws=workspace(listOf(node("数学"),node("章二","数学"),node("今天练习","章二",date.toString()),node("以后练习","章二","2026-09-20"),node("无关")),listOf(occurrence("今天练习"),occurrence("以后练习")))
        assertEquals(listOf("数学","章二","今天练习"),rows(ws,filter=0).map { it.node.id })
        assertEquals(listOf("数学","章二"),rows(ws,filter=0,collapsed=setOf("章二")).map { it.node.id })
        assertEquals(listOf("数学"),rows(ws,filter=0,collapsed=setOf("数学")).map { it.node.id })
        assertTrue(ws.occurrences.all { it.status == "OPEN" })
    }

    @Test fun completedFilterRetainsIncompleteAncestorsWithoutUnrelatedSiblings() {
        val ws=workspace(listOf(node("数学"),node("已做","数学"),node("未做","数学")),listOf(occurrence("已做",true),occurrence("未做")))
        val projection=rows(ws,filter=2)
        assertEquals(listOf("数学","已做"),projection.map { it.node.id })
        assertFalse(projection.first().completed)
        assertEquals(TaskChildProgress(1,2),projection.first().childProgress)
    }

    @Test fun searchIsFlatAndKeepsFullPathEvenIfAncestorsAreCollapsed() {
        val ws=workspace(listOf(node("数学"),node("章二","数学"),node("节3","章二"),node("节3异清单",list="other")))
        val projection=rows(ws,query="节3",list="list",collapsed=setOf("数学","章二"))
        assertEquals(1,projection.size)
        assertEquals("节3",projection.single().title)
        assertEquals(1,projection.single().depth)
        assertEquals("学习收件箱 / 数学 / 章二",projection.single().breadcrumb)
        assertTrue(projection.single().continuingAncestorLevels.isEmpty())
        assertNull(rows(ws).first().breadcrumb)
    }

    @Test fun parentProgressAndConfirmationCountOnlyActualStateChanges() {
        val ws=workspace(listOf(node("数学"),node("章二","数学"),node("已做","章二"),node("未做","章二")),listOf(occurrence("已做",true),occurrence("未做")))
        val projection=rows(ws).associateBy { it.node.id }
        assertEquals(TaskChildProgress(1,2),projection.getValue("章二").childProgress)
        assertEquals(TaskChildProgress(0,1),projection.getValue("数学").childProgress)
        assertEquals(TaskCompletionImpact(1,1),TaskTreePresentation.completionImpact(ws,"数学",true,date))
        assertEquals(TaskCompletionImpact(1,1),TaskTreePresentation.completionImpact(ws,"数学",false,date))
    }

    @Test fun connectorsContinueToRemainingSiblingAndSeparateRootGroups() {
        val ws=workspace(listOf(node("A"),node("B","A"),node("C","B"),node("D","A"),node("E")))
        val projection=rows(ws).associateBy { it.node.id }
        assertEquals(listOf(0),projection.getValue("C").continuingAncestorLevels)
        assertFalse(projection.getValue("B").lastSibling)
        assertTrue(projection.getValue("D").lastSibling)
        assertFalse(projection.getValue("A").rootGroupStart)
        assertTrue(projection.getValue("E").rootGroupStart)
    }

    @Test fun preparedProjectionPagesAndCollapsesWithoutLosingAncestorContext() {
        val nodes = listOf(node("数学"), node("章节", "数学")) +
            (0 until 120).map { node("练习-${it.toString().padStart(3, '0')}", "章节") } + node("独立任务")
        val ws = workspace(nodes)
        val prepared = TaskTreePresentation.prepare(ws, 1, "", null, false, false, date)
        val first = prepared.visible(emptySet(), 50)
        val second = prepared.visible(emptySet(), 100)
        assertEquals(50, first.size)
        assertEquals(first.map { it.node.id }, second.take(50).map { it.node.id })
        assertEquals(3, first.last().depth)
        val collapsed = prepared.visible(setOf("章节"), 50)
        assertEquals(setOf("数学", "章节", "独立任务"), collapsed.map { it.node.id }.toSet())
        assertFalse(collapsed.single { it.node.id == "章节" }.expanded)
        assertEquals(123, prepared.visible(emptySet()).size)
        assertEquals(rows(ws), prepared.visible(emptySet()))
    }

    @Test fun indexedCompletionMatchesLeafSemanticsWithMissingAndHistoricOccurrences() {
        val ws = workspace(listOf(node("组"), node("有记录", "组"), node("无记录", "组"), node("明日", "组")),
            listOf(occurrence("有记录", true), occurrence("明日").copy(scheduledDate = "2026-09-13")))
        val actual = ws.completionStates(date)
        ws.activeNodes.forEach { assertEquals(ws.isCompleted(it.id, date), actual[it.id]) }
        assertTrue(actual.getValue("组"))
        assertFalse(actual.getValue("无记录"))
    }

    @Test fun overduePlannedTaskStaysInTodayUntilCompleted() {
        val ws = workspace(listOf(node("昨天没做", plan = "2026-09-11")), listOf(occurrence("昨天没做")))
        assertEquals(listOf("昨天没做"), rows(ws, filter = 0).map { it.node.id })
    }
}
