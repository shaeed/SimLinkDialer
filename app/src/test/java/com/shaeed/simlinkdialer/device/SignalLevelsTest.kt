package com.shaeed.simlinkdialer.device

import android.telephony.TelephonyManager
import org.junit.Assert.assertEquals
import org.junit.Test

class SignalLevelsTest {

    @Test
    fun `dbm maps onto the familiar four bars`() {
        assertEquals(4, SignalLevels.level(-70))
        assertEquals(3, SignalLevels.level(-90))
        assertEquals(2, SignalLevels.level(-100))
        assertEquals(1, SignalLevels.level(-110))
        assertEquals(0, SignalLevels.level(-130))
    }

    @Test
    fun `boundaries fall on the stronger side`() {
        assertEquals(4, SignalLevels.level(-85))
        assertEquals(3, SignalLevels.level(-86))
        assertEquals(3, SignalLevels.level(-95))
        assertEquals(2, SignalLevels.level(-96))
    }

    @Test
    fun `unknown and nonsense readings report no signal`() {
        assertEquals(0, SignalLevels.level(null))
        assertEquals(0, SignalLevels.level(SignalLevels.UNKNOWN_DBM))
        assertEquals(0, SignalLevels.level(0))
    }

    @Test
    fun `network types collapse to a generation label`() {
        assertEquals("2G", NetworkTypes.name(TelephonyManager.NETWORK_TYPE_EDGE))
        assertEquals("3G", NetworkTypes.name(TelephonyManager.NETWORK_TYPE_HSPA))
        assertEquals("4G", NetworkTypes.name(TelephonyManager.NETWORK_TYPE_LTE))
        assertEquals("5G", NetworkTypes.name(TelephonyManager.NETWORK_TYPE_NR))
        assertEquals("unknown", NetworkTypes.name(TelephonyManager.NETWORK_TYPE_UNKNOWN))
    }
}
