package com.example.studyrpg.expedition.ui

import com.example.studyrpg.expedition.core.*
import org.junit.Assert.*
import org.junit.Test

class V6ChartNavigationTest {
    private val empty = V6UniverseState()
    @Test fun zeroProgressShowsOnlySolarSystem() {
        assertEquals(listOf("太阳系"), V6ChartNavigation.appeared(empty).map { it.body.name })
        assertEquals("太阳系", V6ChartNavigation.current(empty).name)
    }
    @Test fun exactBoundaryDoesNotRevealAnUnearnedSystem() {
        val solar = V6Universe.system(empty, 0, 0, 0)
        val exact = empty.copy(surveyUnits = solar.endUnit)
        assertEquals(listOf(solar.id), V6ChartNavigation.appeared(exact).map { it.body.id })
        assertEquals(solar.id, V6ChartNavigation.current(exact).id)
        val next = exact.copy(surveyUnits = exact.surveyUnits + 1)
        assertEquals(2, V6ChartNavigation.appeared(next).size)
        assertEquals(V6Universe.system(empty, 0, 0, 1).id, V6ChartNavigation.current(next).id)
    }
    @Test fun crossingsUseEarnedSystemsWithoutExposingIntermediateGroups() {
        for (boundary in listOf(V6Universe.sector(empty, 0, 0).endUnit, V6Universe.galaxy(empty, 0).endUnit)) {
            val before = empty.copy(surveyUnits = boundary)
            val after = before.copy(surveyUnits = boundary + 1)
            val old = V6ChartNavigation.appeared(before)
            val added = V6ChartNavigation.appeared(after)
            assertEquals(old, added.dropLast(1))
            assertTrue(added.all { it.body.kind == V6BodyKind.SYSTEM })
            assertTrue(added.all { it.body.startUnit < after.surveyUnits })
            assertEquals(added.last().body.id, V6ChartNavigation.current(after).id)
            assertEquals(boundary, added.last().body.startUnit)
        }
    }
    @Test fun newSystemsNeverRepositionOrChangePreviousBodies() {
        val early = V6ChartNavigation.appeared(empty.copy(surveyUnits = 100_000))
        val later = V6ChartNavigation.appeared(empty.copy(surveyUnits = V6Universe.galaxy(empty, 0).endUnit + 1))
        assertEquals(early, later.take(early.size))
        for (entry in early) assertEquals(V6ChartNavigation.position(entry.ordinal), V6ChartNavigation.position(later.first { it.body.id == entry.body.id }.ordinal))
        assertEquals(V6ChartPoint(0f, 0f), V6ChartNavigation.position(0))
        assertTrue(later.map { V6ChartNavigation.position(it.ordinal) }.distinct().size == later.size)
    }
    @Test fun browsingDoesNotAlterLearningLedgerOrMigrationArchive() {
        val u = V6Universe.credit(empty, FocusSource("test", taskTitle = "数学"), 15000, 1790000000000)
        val before = u.copy(contributions = u.contributions.toList())
        val systems = V6ChartNavigation.appeared(u)
        systems.forEach { V6Universe.children(u, it.body); V6Universe.sources(u, it.body) }
        V6ChartNavigation.current(u)
        assertEquals(before, u)
        V6Universe.validate(u)
    }
}
