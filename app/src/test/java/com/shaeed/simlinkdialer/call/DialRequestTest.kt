package com.shaeed.simlinkdialer.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The number MainActivity used to drop on the floor. */
class DialRequestTest {

    @Test
    fun `a plain tel uri yields the number`() {
        assertEquals("+919876543210", DialRequest.fromUri("tel:+919876543210"))
    }

    @Test
    fun `a percent-encoded plus is decoded, not turned into a space`() {
        assertEquals("+919876543210", DialRequest.fromUri("tel:%2B919876543210"))
    }

    @Test
    fun `formatting is stripped`() {
        assertEquals("+914412345678", DialRequest.fromUri("tel:+91 (44) 1234-5678"))
        assertEquals("02012345678", DialRequest.fromUri("tel:020-1234%205678"))
    }

    @Test
    fun `gsm codes and dtmf pauses survive`() {
        assertEquals("*123#", DialRequest.fromUri("tel:*123%23"))
        assertEquals("18005551234,,99", DialRequest.fromUri("tel:18005551234,,99"))
    }

    @Test
    fun `the scheme is checked`() {
        assertNull(DialRequest.fromUri("sms:+919876543210"))
        assertNull(DialRequest.fromUri("https://example.com"))
        assertNull(DialRequest.fromUri("+919876543210"))
    }

    @Test
    fun `an absent or empty number is null, not an empty dial`() {
        assertNull(DialRequest.fromUri(null))
        assertNull(DialRequest.fromUri("tel:"))
        assertNull(DialRequest.fromUri("tel:abc"))
    }

    @Test
    fun `a query string is not part of the number`() {
        assertEquals("+4915112345678", DialRequest.fromUri("tel:+4915112345678?x=1"))
    }

    @Test
    fun `a truncated escape does not crash the parser`() {
        // Garbage in, garbage out: a half-written escape is not a real tel: URI. What matters is
        // that it parses to something harmless rather than throwing in onCreate.
        assertEquals("100", DialRequest.fromUri("tel:100%"))
        assertEquals("1002", DialRequest.fromUri("tel:100%2"))
    }

    @Test
    fun `uppercase scheme is accepted`() {
        assertEquals("123456", DialRequest.fromUri("TEL:123456"))
    }
}
