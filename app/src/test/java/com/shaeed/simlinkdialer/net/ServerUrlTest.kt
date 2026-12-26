package com.shaeed.simlinkdialer.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The URL the dashboard used to persist unchecked, which then threw inside OkHttp and took the
 * service down with it — repeatedly, because START_STICKY read the same value back.
 */
class ServerUrlTest {

    @Test
    fun `plain ws url is accepted`() {
        assertEquals(
            ServerUrl.Result.Valid("ws://192.168.1.50:8080/ws"),
            ServerUrl.validate("ws://192.168.1.50:8080/ws"),
        )
    }

    @Test
    fun `wss and hostnames are accepted`() {
        assertTrue(ServerUrl.isValid("wss://gateway.example.net/ws"))
        assertTrue(ServerUrl.isValid("ws://asterisk.local:9000/socket?x=1"))
    }

    @Test
    fun `surrounding whitespace is trimmed, not rejected`() {
        assertEquals(ServerUrl.Result.Valid("ws://10.0.0.2/ws"), ServerUrl.validate("  ws://10.0.0.2/ws\n"))
    }

    @Test
    fun `scheme is required`() {
        assertEquals("Start with ws:// or wss://", ServerUrl.reason("192.168.1.50:8080"))
    }

    @Test
    fun `http is not a websocket scheme`() {
        assertNotNull(ServerUrl.reason("http://192.168.1.50:8080/ws"))
        assertNotNull(ServerUrl.reason("tel://123"))
    }

    @Test
    fun `blank is rejected rather than connected to`() {
        assertNotNull(ServerUrl.reason(""))
        assertNotNull(ServerUrl.reason("   "))
    }

    @Test
    fun `host is required`() {
        assertNotNull(ServerUrl.reason("ws://"))
        assertNotNull(ServerUrl.reason("ws:///ws"))
    }

    @Test
    fun `embedded spaces are rejected`() {
        assertNotNull(ServerUrl.reason("ws://192.168.1.50 :8080/ws"))
    }

    @Test
    fun `valid url has no reason`() {
        assertNull(ServerUrl.reason("ws://192.168.1.50:8080/ws"))
    }
}

class AuthTokenTest {

    @Test
    fun `an empty token is allowed — the header is simply omitted`() {
        assertNull(AuthToken.reason(""))
    }

    @Test
    fun `printable ascii is allowed`() {
        assertNull(AuthToken.reason("s3cret-token_ABC.123~!"))
    }

    @Test
    fun `a pasted newline is caught before OkHttp throws on it`() {
        assertNotNull(AuthToken.reason("token\n"))
        assertNotNull(AuthToken.reason("tok\ten"))
    }

    @Test
    fun `non-ascii is caught`() {
        assertNotNull(AuthToken.reason("tökén"))
        assertNotNull(AuthToken.reason("token😀"))
    }
}
