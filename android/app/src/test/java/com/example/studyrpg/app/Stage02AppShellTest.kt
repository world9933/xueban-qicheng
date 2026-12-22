package com.example.studyrpg.app

import org.junit.Assert.assertEquals
import org.junit.Test

class Stage02AppShellTest {
    @Test fun formalProfileIsTheOnlyProductionProfile() {
        assertEquals("expedition-first", EXPEDITION_FIRST_PROFILE)
    }

    @Test fun primaryNavigationHasExactlyFourEntriesInOrder() {
        assertEquals(listOf("基地", "星图", "任务", "设备"), EXPEDITION_PRIMARY_TABS)
    }
}
