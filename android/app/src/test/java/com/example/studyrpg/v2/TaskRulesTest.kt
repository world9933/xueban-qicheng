package com.example.studyrpg.v2

import com.example.studyrpg.core.database.RecurrenceTemplateEntity
import com.example.studyrpg.core.database.TaskNodeEntity
import com.example.studyrpg.feature.tasks.TaskEdit
import com.example.studyrpg.feature.tasks.TaskRules
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class TaskRulesTest {
    private fun node(id: String,parent: String?=null,list: String="list") = TaskNodeEntity(id,list,parent,title=id)
    @Test fun stableOccurrencesAreDateSpecific() {
        assertEquals(TaskRules.occurrenceId("template","2026-09-12"),TaskRules.occurrenceId("template","2026-09-12"))
        assertNotEquals(TaskRules.occurrenceId("template","2026-09-12"),TaskRules.occurrenceId("template","2026-09-13"))
        assertNotEquals(TaskRules.occurrenceId("template"),TaskRules.occurrenceId("template","2026-09-12"))
    }
    @Test fun supportsFiveLevelsAndRejectsSix() {
        val five=listOf(node("1"),node("2","1"),node("3","2"),node("4","3"),node("5","4"))
        TaskRules.validateTree(five)
        assertThrows(IllegalArgumentException::class.java) { TaskRules.validateTree(five+node("6","5")) }
    }
    @Test fun rejectCyclesMissingParentsAndCrossListSubtrees() {
        assertThrows(IllegalArgumentException::class.java) { TaskRules.validateTree(listOf(node("a","b"),node("b","a"))) }
        assertThrows(IllegalArgumentException::class.java) { TaskRules.validateTree(listOf(node("a","missing"))) }
        assertThrows(IllegalArgumentException::class.java) { TaskRules.validateTree(listOf(node("a"),node("b","a","other"))) }
    }
    @Test fun weeklyRulesUseWorldDatesAndEffectiveVersionBoundaries() {
        val old=RecurrenceTemplateEntity("rule","node",1,"WEEKLY","1,6","2026-09-01",effectiveFrom="2026-09-01",effectiveUntil="2026-09-14")
        assertTrue(TaskRules.due(old,LocalDate.parse("2026-09-12")))
        assertFalse(TaskRules.due(old,LocalDate.parse("2026-09-13")))
        assertFalse(TaskRules.due(old,LocalDate.parse("2026-09-14")))
    }
    @Test fun titleLimitCountsUnicodeCodePoints() {
        TaskRules.validateEdit(TaskEdit(listId="a",title="🌱".repeat(120)))
        assertThrows(IllegalArgumentException::class.java) { TaskRules.validateEdit(TaskEdit(listId="a",title="🌱".repeat(121))) }
        assertThrows(IllegalArgumentException::class.java) { TaskRules.validateEdit(TaskEdit(listId="a",title="   ")) }
    }
    @Test fun traversalCountsEveryDescendantOnce() {
        val nodes=listOf(node("a"),node("b","a"),node("c","a"),node("d","b"))
        assertEquals(setOf("a","b","c","d"),TaskRules.subtree(nodes,"a").map { it.id }.toSet())
        assertEquals(listOf("a","b"),TaskRules.ancestors(nodes,"d").map { it.id })
    }
}
