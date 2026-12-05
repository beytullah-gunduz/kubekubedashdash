package com.kubekubedashdash.mcp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpEndpointTest {

    @Test
    fun `localhost-only binds loopback and shows its URL`() {
        val endpoint = McpEndpoint(3001, localhostOnly = true)
        assertEquals("127.0.0.1", endpoint.bindHost)
        assertEquals("Running on http://127.0.0.1:3001/mcp", endpoint.label)
    }

    @Test
    fun `a LAN bind listens everywhere and does not claim loopback`() {
        val endpoint = McpEndpoint(4000, localhostOnly = false)
        assertEquals("0.0.0.0", endpoint.bindHost)
        assertFalse("127.0.0.1" in endpoint.label, endpoint.label)
        assertTrue("all network interfaces" in endpoint.label && ":4000/mcp" in endpoint.label, endpoint.label)
    }
}
