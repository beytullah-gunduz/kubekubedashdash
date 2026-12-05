package com.kubekubedashdash.ui.screens.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpRunningLabelTest {

    @Test
    fun `localhost-only shows the loopback URL`() {
        assertEquals("Running on http://127.0.0.1:3001/mcp", mcpRunningLabel(3001, localhostOnly = true))
    }

    @Test
    fun `a LAN bind does not claim the server is on loopback only`() {
        val label = mcpRunningLabel(4000, localhostOnly = false)
        assertFalse("127.0.0.1" in label, label)
        assertTrue("all network interfaces" in label && ":4000/mcp" in label, label)
    }
}
