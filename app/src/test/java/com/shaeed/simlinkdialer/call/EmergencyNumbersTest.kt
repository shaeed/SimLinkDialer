package com.shaeed.simlinkdialer.call

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyNumbersTest {

    @Test
    fun `the GSM numbers are matched`() {
        listOf("112", "911", "999", "000").forEach {
            assertTrue(it, EmergencyNumbers.isKnownShortCode(it))
        }
    }

    @Test
    fun `India's own numbers are matched`() {
        listOf("100", "101", "102", "108").forEach {
            assertTrue(it, EmergencyNumbers.isKnownShortCode(it))
        }
    }

    @Test
    fun `separators are ignored`() {
        assertTrue(EmergencyNumbers.isKnownShortCode("1 1 2"))
        assertTrue(EmergencyNumbers.isKnownShortCode("(112)"))
        assertTrue(EmergencyNumbers.isKnownShortCode("1-1-2"))
    }

    @Test
    fun `an ordinary number is not an emergency`() {
        listOf("+911234567890", "9876543210", "1121", "11", "", "   ").forEach {
            assertFalse(it, EmergencyNumbers.isKnownShortCode(it))
        }
    }

    @Test
    fun `a country code is not stripped to make a match`() {
        // +91112 must not become 112 — that would skip the guards on an ordinary dial.
        assertFalse(EmergencyNumbers.isKnownShortCode("+91112"))
        assertFalse(EmergencyNumbers.isKnownShortCode("+112"))
    }

    @Test
    fun `a DTMF or USSD string is never an emergency number`() {
        assertFalse(EmergencyNumbers.isKnownShortCode("*112#"))
        assertFalse(EmergencyNumbers.isKnownShortCode("#112"))
    }
}
