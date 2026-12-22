package com.example.studyrpg.v2

import com.example.studyrpg.core.database.FocusSegmentEntity
import com.example.studyrpg.core.model.FocusSession
import com.example.studyrpg.feature.journal.journalTotals
import com.example.studyrpg.feature.journal.journalListDistribution
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class JournalTotalsTest {
    @Test fun midnightSessionUsesEachFrozenDateExactlyOnce() {
        val session=FocusSession("s","d","w",plannedSeconds=1200,effectiveSeconds=1200)
        val segments=listOf(FocusSegmentEntity("a","s",0,600,"2026-09-11"),FocusSegmentEntity("b","s",1,600,"2026-09-12"))
        val today=LocalDate.parse("2026-09-12")
        val totals=journalTotals(segments,listOf(session),today,today)
        assertEquals(600L,totals.seconds);assertEquals(600L,totals.sessionSeconds["s"]);assertEquals(0L,totals.unknownSeconds)
        assertEquals(1200L,journalTotals(segments,listOf(session),null,today).seconds)
    }
    @Test fun undatedAndMissingSegmentsStayOutsideDatedTotals() {
        val sessions=listOf(FocusSession("a","d","w",plannedSeconds=600,effectiveSeconds=300),FocusSession("b","d","w",plannedSeconds=600,effectiveSeconds=200))
        val segments=listOf(FocusSegmentEntity("seg","a",0,300))
        val totals=journalTotals(segments,sessions,null,LocalDate.parse("2026-09-12"))
        assertEquals(0L,totals.seconds);assertEquals(500L,totals.unknownSeconds);assertEquals(emptyMap<String,Long>(),totals.days)
    }
    @Test fun listDistributionKeepsFrozenNamesAndSeparatesFreeFocus() {
        val sessions=listOf(FocusSession("old","d","w",taskId="same-task",listName="原清单",plannedSeconds=600,effectiveSeconds=600),FocusSession("new","d","w",taskId="same-task",listName="移动后清单",plannedSeconds=300,effectiveSeconds=300),FocusSession("free","d","w",plannedSeconds=60,effectiveSeconds=60))
        val segments=sessions.mapIndexed { index,s ->FocusSegmentEntity("segment-$index",s.sessionId,0,s.effectiveSeconds,"2026-09-12") }
        val totals=journalTotals(segments,sessions,null,LocalDate.parse("2026-09-12"))
        assertEquals(mapOf("原清单" to 600L,"移动后清单" to 300L,"自由专注" to 60L),journalListDistribution(sessions,totals))
        assertEquals(totals.seconds,journalListDistribution(sessions,totals).values.sum())
    }
}
