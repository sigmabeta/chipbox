package net.sigmabeta.chipbox.server

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.sigmabeta.sage.server.isLoopbackHost

/**
 * The server has no authentication in v1, so binding beyond loopback turns it into an open library
 * for the whole network. [ServerConfig] still allows it (trusted-LAN deployments need it) but the
 * startup path warns; SAGE's [isLoopbackHost] is what decides whether to warn.
 */
class ServerConfigTest {

    @Test
    fun `loopback hosts are recognised`() {
        assertTrue(isLoopbackHost("localhost"))
        assertTrue(isLoopbackHost("127.0.0.1"))
        assertTrue(isLoopbackHost("127.1.2.3"))
        assertTrue(isLoopbackHost("::1"))
        assertTrue(isLoopbackHost("[::1]"))
    }

    @Test
    fun `wildcard, LAN and hostnames are treated as non-loopback`() {
        assertFalse(isLoopbackHost("0.0.0.0"))
        assertFalse(isLoopbackHost("::"))
        assertFalse(isLoopbackHost("192.168.1.20"))
        assertFalse(isLoopbackHost("chipbox.lan"))
    }

    @Test
    fun `a host name that only starts like a loopback address is not loopback`() {
        // The old prefix check (`startsWith("127.")`) silenced the warning for these.
        assertFalse(isLoopbackHost("127.0.0.1.example.com"))
        assertFalse(isLoopbackHost("127.evil.lan"))
    }
}
