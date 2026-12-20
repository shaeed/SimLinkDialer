package com.shaeed.simlinkdialer.data

import android.provider.CallLog
import org.junit.Assert.assertEquals
import org.junit.Test

class CallLogTypesTest {

    @Test
    fun `call log types map to protocol names`() {
        assertEquals("incoming", CallLogTypes.name(CallLog.Calls.INCOMING_TYPE))
        assertEquals("outgoing", CallLogTypes.name(CallLog.Calls.OUTGOING_TYPE))
        assertEquals("missed", CallLogTypes.name(CallLog.Calls.MISSED_TYPE))
        assertEquals("rejected", CallLogTypes.name(CallLog.Calls.REJECTED_TYPE))
        assertEquals("blocked", CallLogTypes.name(CallLog.Calls.BLOCKED_TYPE))
        assertEquals("voicemail", CallLogTypes.name(CallLog.Calls.VOICEMAIL_TYPE))
        assertEquals("unknown", CallLogTypes.name(0))
    }
}
