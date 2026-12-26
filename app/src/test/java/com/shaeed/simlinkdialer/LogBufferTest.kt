package com.shaeed.simlinkdialer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LogBufferTest {

    @Before
    fun reset() = LogBuffer.clear()

    @Test
    fun `an ordinary line has no raw form`() {
        LogBuffer.append("Starting gateway service")
        val line = LogBuffer.logs.value.single()
        assertTrue(line.text.endsWith("Starting gateway service"))
        assertNull(line.raw)
    }

    @Test
    fun `a frame is stored as both a summary and the frame itself`() {
        // Both, rather than one or the other, so the raw-frames switch can be turned off again
        // and the lines captured while it was on stop showing whole numbers.
        LogBuffer.appendFrame("SENT: ", """{"event":"sms","number":"+919812345210","text":"hi"}""")
        val line = LogBuffer.logs.value.single()
        assertTrue(line.text.contains("SENT: event=sms"))
        assertFalse(line.text.contains("9812345210"))
        assertNotNull(line.raw)
        assertTrue(line.raw!!.contains("9812345210"))
    }

    @Test
    fun `both forms carry the same timestamp`() {
        LogBuffer.appendFrame("RECV: ", """{"id":1,"cmd":"hangup"}""")
        val line = LogBuffer.logs.value.single()
        val stamp = line.text.substringBefore(']')
        assertTrue(line.raw!!.startsWith("$stamp]"))
    }

    @Test
    fun `ids stay unique so the list can key on them`() {
        repeat(5) { LogBuffer.append("line $it") }
        assertEquals(5, LogBuffer.logs.value.map { it.id }.toSet().size)
    }

    @Test
    fun `the buffer is capped`() {
        repeat(250) { LogBuffer.append("line $it") }
        assertEquals(200, LogBuffer.logs.value.size)
        assertTrue(LogBuffer.logs.value.last().text.endsWith("line 249"))
    }
}
