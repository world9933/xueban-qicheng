package com.example.studyrpg.v3

import com.example.studyrpg.core.protocol.DeviceCapabilities
import com.example.studyrpg.core.protocol.DeviceHello
import com.example.studyrpg.core.protocol.StudyPalProtocol
import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Test

class WorldModeCompatibilityTest {
    private val home = DeviceHello(firmwareVersion = "test", rulesVersion = 1, contentVersion = 1,
        assetVersion = 1, deviceId = "device", worldId = "world", worldEpoch = 1,
        worldRevision = 0, lastEventSeq = 0,
        capabilities = DeviceCapabilities(timer = true, worldEngine = true))
    private val expedition = home.copy(worldMode = "EXPEDITION", rulesVersion = 2, protocolMinor = 1,
        capabilities = home.capabilities.copy(expedition = true))

    @Test fun oldHelloWithoutModeOrExpeditionCapabilityStillSupportsOnlyHome() {
        val decoded = StudyPalProtocol.json.decodeFromString<DeviceHello>("""{"firmwareVersion":"1.0","rulesVersion":1,"contentVersion":1,"assetVersion":1,"deviceId":"device","worldId":"world","worldEpoch":1,"worldRevision":0,"lastEventSeq":0,"capabilities":{"timer":true,"worldEngine":true}}""")
        assertTrue(decoded.canWriteWorld)
        assertFalse(decoded.supportsMode("EXPEDITION", 2))
    }

    @Test fun expeditionCannotEnterLegacyWorldWritePath() {
        assertTrue(expedition.supportsMode("EXPEDITION", 2))
        assertFalse(expedition.canWriteWorld)
        assertFalse(expedition.supportsMode("HOME_V1", 1))
        assertFalse(home.copy(rulesVersion = 2).canWriteWorld)
    }

    @Test fun modeRuleProtocolAndCapabilityAreAllRequired() {
        listOf(expedition.copy(protocolMajor = 2), expedition.copy(protocolMinor = 0),
            expedition.copy(rulesVersion = 3), expedition.copy(worldMode = "UNKNOWN"),
            expedition.copy(capabilities = expedition.capabilities.copy(expedition = false)),
            expedition.copy(capabilities = expedition.capabilities.copy(timer = false)),
            expedition.copy(capabilities = expedition.capabilities.copy(worldEngine = false)))
            .forEach { assertFalse(it.toString(), it.supportsMode("EXPEDITION", 2)) }
        assertFalse(expedition.supportsMode("EXPEDITION", 3))
        assertFalse(expedition.copy(worldMode = "FUTURE").supportsMode("FUTURE", 2))
    }

    @Test fun v4NegotiationRequiresExactRulesAndDoesNotGrantLegacyWriteAccess() {
        val v4 = expedition.copy(rulesVersion = 4, contentVersion = 2, assetVersion = 4)
        assertTrue(v4.supportsMode("EXPEDITION", 4))
        assertFalse(v4.supportsMode("EXPEDITION", 2))
        assertFalse(expedition.supportsMode("EXPEDITION", 4))
        assertFalse(v4.canWriteWorld)
        assertFalse(v4.copy(protocolMinor = 0).supportsMode("EXPEDITION", 4))
        assertFalse(v4.copy(capabilities = v4.capabilities.copy(expedition = false)).supportsMode("EXPEDITION", 4))
        assertFalse(v4.copy(rulesVersion = 5).supportsMode("EXPEDITION", 5))
    }
    @Test fun v5RequiresCompleteQueueTransactionsButNeverAssumesSensorCapability() {
        val v5 = expedition.copy(rulesVersion = 5, contentVersion = 3, assetVersion = 5,
            capabilities = expedition.capabilities.copy(transactionalTaskQueue = true))
        assertTrue(v5.supportsMode("EXPEDITION", 5))
        assertFalse(v5.canWriteWorld); assertFalse(v5.supportsMode("EXPEDITION", 4))
        assertFalse(v5.capabilities.slotOccupancySensor); assertFalse(v5.capabilities.lockFeedback)
        assertEquals("UNKNOWN", v5.capabilities.sensorSource)
        assertFalse(v5.copy(capabilities = v5.capabilities.copy(transactionalTaskQueue = false)).supportsMode("EXPEDITION", 5))
        assertFalse(v5.copy(rulesVersion = 7).supportsMode("EXPEDITION", 7))
    }
    @Test fun v6RequiresTransactionsAndStillCannotClaimRealHardware() {
        val v6 = expedition.copy(rulesVersion=6,contentVersion=4,assetVersion=6,
            capabilities=expedition.capabilities.copy(transactionalTaskQueue=true))
        assertTrue(v6.supportsMode("EXPEDITION",6))
        assertFalse(v6.supportsMode("EXPEDITION",5));assertFalse(v6.canWriteWorld)
        assertFalse(v6.capabilities.slotOccupancySensor);assertFalse(v6.capabilities.lockFeedback)
        assertEquals("UNKNOWN",v6.capabilities.sensorSource)
        assertFalse(v6.copy(capabilities=v6.capabilities.copy(transactionalTaskQueue=false)).supportsMode("EXPEDITION",6))
        assertFalse(v6.copy(protocolMinor=0).supportsMode("EXPEDITION",6))
    }
}
