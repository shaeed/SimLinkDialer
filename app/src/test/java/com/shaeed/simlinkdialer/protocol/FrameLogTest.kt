package com.shaeed.simlinkdialer.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the in-app log is allowed to show. Frames carry numbers, SMS bodies and contact names. */
class FrameLogTest {

    @Test
    fun `a command summary keeps structure and drops the number`() {
        val summary = FrameLog.summarize("""{"id":105,"cmd":"dial","number":"+919876543210"}""")
        assertTrue(summary.contains("cmd=dial"))
        assertTrue(summary.contains("id=105"))
        assertTrue(!summary.contains("9876543210"))
        assertTrue(summary.contains("hidden"))
    }

    @Test
    fun `an inbound sms never shows its text`() {
        val summary = FrameLog.summarize(
            """{"event":"sms","ts":1,"from":"+919876543210","text":"OTP is 123456"}""",
        )
        assertTrue(summary.contains("event=sms"))
        assertTrue(!summary.contains("123456"))
        assertTrue(!summary.contains("OTP"))
    }

    @Test
    fun `a reply summary keeps the fields the server correlates on`() {
        assertEquals(
            "id=106 status=ok",
            FrameLog.summarize("""{"id":106,"status":"ok"}"""),
        )
    }

    @Test
    fun `an error reply keeps its code`() {
        val summary = FrameLog.summarize("""{"id":7,"status":"error","error":"no_call"}""")
        assertTrue(summary.contains("error=no_call"))
    }

    @Test
    fun `unparsable text is reported by length, not echoed`() {
        assertEquals("unparsed frame (16 chars)", FrameLog.summarize("raw not json at "))
    }

    @Test
    fun `an empty object is named`() {
        assertEquals("empty frame", FrameLog.summarize("{}"))
    }

    @Test
    fun `a frame of nothing but private fields says so`() {
        assertEquals("frame (2 field(s) hidden)", FrameLog.summarize("""{"from":"+91","text":"hi"}"""))
    }

    @Test
    fun `redaction leaves enough to tell two calls apart`() {
        assertEquals("***210", FrameLog.redactNumber("+919876543210"))
        assertEquals("***", FrameLog.redactNumber("911"))
        assertEquals("***", FrameLog.redactNumber(""))
    }
}
