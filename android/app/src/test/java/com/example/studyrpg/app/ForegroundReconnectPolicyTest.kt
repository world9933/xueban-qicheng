package com.example.studyrpg.app

import org.junit.Assert.*
import org.junit.Test

class ForegroundReconnectPolicyTest {
    @Test fun retriesExactlyFiveTimesWithSpecifiedBackoff() {
        val policy = ForegroundReconnectPolicy()
        assertNull(policy.nextDelayMillis())
        policy.beginManualConnection()
        val observed = mutableListOf<Long>()
        repeat(5) { observed += requireNotNull(policy.nextDelayMillis()); policy.consumeAttempt() }
        assertEquals(listOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L), observed)
        assertNull(policy.nextDelayMillis())
        assertThrows(IllegalStateException::class.java) { policy.consumeAttempt() }
    }
    @Test fun backgroundSuspendsRetriesWithoutResettingAttemptBudget() {
        val policy = ForegroundReconnectPolicy(); policy.beginManualConnection(); policy.consumeAttempt()
        policy.foreground = false
        assertNull(policy.nextDelayMillis()); assertEquals(1, policy.attempts)
        policy.foreground = true
        assertEquals(2_000L, policy.nextDelayMillis())
    }
    @Test fun manualDisconnectStaysStoppedAcrossForegroundChanges() {
        val policy = ForegroundReconnectPolicy(); policy.beginManualConnection(); policy.consumeAttempt()
        policy.manualDisconnect(); policy.foreground = false; policy.foreground = true
        assertNull(policy.nextDelayMillis())
        policy.beginManualConnection()
        assertEquals(1_000L, policy.nextDelayMillis())
    }
    @Test fun successfulReconnectResetsOnlyTheNextDisconnectionBudget() {
        val policy = ForegroundReconnectPolicy(); policy.beginManualConnection()
        repeat(4) { policy.consumeAttempt() }
        policy.connected()
        assertEquals(0, policy.attempts); assertEquals(1_000L, policy.nextDelayMillis())
    }
}
