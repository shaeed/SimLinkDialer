package com.shaeed.simlinkdialer.messaging

import android.app.Activity
import android.telephony.SmsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A long SMS is several PDUs, any of which can fail on its own (PROTOCOL.md §7). */
class SmsOutcomeTest {

    @Test
    fun `nothing is reported until every part has answered`() {
        val tracker = SmsOutcome.Tracker(requestId = 7, to = "+911", parts = 3)
        assertNull(tracker.record(Activity.RESULT_OK))
        assertNull(tracker.record(Activity.RESULT_OK))
        val outcome = tracker.record(Activity.RESULT_OK)!!
        assertEquals(SmsOutcome.STATUS_SENT, outcome.status)
        assertEquals(3, outcome.partsOk)
        assertNull(outcome.error)
    }

    @Test
    fun `a partial failure is reported as failed with the part counts`() {
        val tracker = SmsOutcome.Tracker(requestId = 8, to = "+911", parts = 2)
        tracker.record(Activity.RESULT_OK)
        val outcome = tracker.record(SmsManager.RESULT_ERROR_NO_SERVICE)!!
        assertEquals(SmsOutcome.STATUS_FAILED, outcome.status)
        assertEquals(1, outcome.partsOk)
        assertEquals(2, outcome.parts)
        assertEquals("no_service", outcome.error)
    }

    @Test
    fun `single-part messages resolve on the first result`() {
        val tracker = SmsOutcome.Tracker(requestId = null, to = "+911", parts = 1)
        assertEquals(SmsOutcome.STATUS_SENT, tracker.record(Activity.RESULT_OK)!!.status)
    }

    @Test
    fun `a multipart delivery reports once, not once per pdu`() {
        val tracker = SmsOutcome.DeliveryTracker(requestId = 9, to = "+911", parts = 3)
        assertEquals(false, tracker.record())
        assertEquals(false, tracker.record())
        assertEquals(true, tracker.record())
    }

    @Test
    fun `a single-part delivery reports on the first report`() {
        assertEquals(
            true,
            SmsOutcome.DeliveryTracker(requestId = null, to = "+911", parts = 1).record(),
        )
    }

    @Test
    fun `result codes map to stable error names`() {
        assertEquals("generic_failure", SmsOutcome.errorName(SmsManager.RESULT_ERROR_GENERIC_FAILURE))
        assertEquals("radio_off", SmsOutcome.errorName(SmsManager.RESULT_ERROR_RADIO_OFF))
        assertEquals("null_pdu", SmsOutcome.errorName(SmsManager.RESULT_ERROR_NULL_PDU))
        assertEquals("unknown", SmsOutcome.errorName(12345))
    }
}
