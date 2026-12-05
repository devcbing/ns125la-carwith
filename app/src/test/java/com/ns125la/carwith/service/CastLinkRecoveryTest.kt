package com.ns125la.carwith.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastLinkRecoveryTest {

    @Test
    fun bindAddress_ignoresWildcardAndLoopback() {
        assertFalse(CastLinkRecovery.isBindAddressWatchable(null))
        assertFalse(CastLinkRecovery.isBindAddressWatchable(""))
        assertFalse(CastLinkRecovery.isBindAddressWatchable("0.0.0.0"))
        assertFalse(CastLinkRecovery.isBindAddressWatchable("127.0.0.1"))
        assertTrue(CastLinkRecovery.isBindAddressWatchable("192.168.13.20"))
    }

    @Test
    fun missStreak_requiresTwoGonePollsAndResetsWhenAddressReturns() {
        assertEquals(1, CastLinkRecovery.nextMissStreak(0, addressUp = false))
        assertFalse(CastLinkRecovery.shouldReconnect(1))
        assertEquals(2, CastLinkRecovery.nextMissStreak(1, addressUp = false))
        assertTrue(CastLinkRecovery.shouldReconnect(2))
        assertEquals(0, CastLinkRecovery.nextMissStreak(2, addressUp = true))
    }

    @Test
    fun retryDelay_backsOffAfterTheSecondFailure() {
        assertEquals(3_000L, CastLinkRecovery.retryDelayMs(1))
        assertEquals(3_000L, CastLinkRecovery.retryDelayMs(2))
        assertEquals(8_000L, CastLinkRecovery.retryDelayMs(3))
    }

    @Test
    fun callAudioMode_holdsOnlyForCellularRingAndOffHook() {
        assertFalse(CastLinkRecovery.isCallAudioMode(0))
        assertTrue(CastLinkRecovery.isCallAudioMode(CastLinkRecovery.AUDIO_MODE_RINGTONE))
        assertTrue(CastLinkRecovery.isCallAudioMode(CastLinkRecovery.AUDIO_MODE_IN_CALL))
        assertFalse(CastLinkRecovery.isCallAudioMode(3))
    }
}
