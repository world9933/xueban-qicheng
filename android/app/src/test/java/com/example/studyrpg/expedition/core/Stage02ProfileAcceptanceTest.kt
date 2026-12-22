package com.example.studyrpg.expedition.core

import com.example.studyrpg.expedition.runtime.ExpeditionDevice
import com.example.studyrpg.expedition.runtime.ManualExpeditionClock
import com.example.studyrpg.expedition.runtime.MemoryExpeditionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class Stage02ProfileAcceptanceTest {
    private val content = ExpeditionContent.parse(javaClass.classLoader!!.getResource(ExpeditionContent.ASSET_PATH)!!.readText())

    @Test fun reducerAcceptsExpeditionFirstForNewWorldAndStateValidation() {
        val snapshot = ExpeditionReducer(content).newWorld("stage02-world", "stage02-device", "controller", "expedition-first")
        assertEquals("expedition-first", snapshot.profile)
        assertNotNull(ExpeditionReducer(content).newWorldV5("stage02-world", "stage02-device", "controller", "expedition-first"))
    }

    @Test fun deviceAcceptsExpeditionFirstWithoutSimulationCapabilities() {
        val device = ExpeditionDevice(content, MemoryExpeditionStore(), ManualExpeditionClock(), "expedition-first", "controller", deferBootRecovery = true)
        assertEquals("expedition-first", device.state.snapshot.profile)
        assertEquals(false, device.lockCapabilities.simulated)
    }
}
