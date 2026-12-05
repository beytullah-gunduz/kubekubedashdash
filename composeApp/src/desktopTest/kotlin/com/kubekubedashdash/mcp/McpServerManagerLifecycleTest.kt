package com.kubekubedashdash.mcp

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [McpServerManager]'s own lifecycle on loopback ports: a start on a port in use fails
 * cleanly and the next start works, and the server follows the desired (enabled, port) state.
 * Preferences are the sandboxed test defaults (localhost-only, authentication on).
 */
class McpServerManagerLifecycleTest {

    @AfterTest
    fun stopServer() {
        McpServerManager.stop()
    }

    private fun bindable(port: Int) = runCatching { ServerSocket(port, 1, InetAddress.getLoopbackAddress()).close() }.isSuccess

    private fun awaitStatus(timeoutMs: Long = 15_000, predicate: (McpStatus) -> Boolean): McpStatus {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val status = McpServerManager.status.value
            if (predicate(status)) return status
            Thread.sleep(20)
        }
        error("status never matched; last ${McpServerManager.status.value}")
    }

    @Test
    fun `a start on a port in use fails without leaving a server, and the next start works`() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { busy ->
            McpServerManager.start(busy.localPort)
            assertEquals(McpStatus.Failed(busy.localPort), McpServerManager.status.value)
            assertFalse(McpServerManager.isRunning)
            assertNull(McpServerManager.bearerToken)
        }
        val port = freeLoopbackPort()
        McpServerManager.start(port)
        val running = assertIs<McpStatus.Running>(McpServerManager.status.value)
        assertEquals(McpEndpoint(port, localhostOnly = true), running.endpoint)
        assertNotNull(running.bearerToken)
        assertEquals(running.bearerToken, McpServerManager.bearerToken)
        McpServerManager.stop()
        assertEquals(McpStatus.Stopped, McpServerManager.status.value)
        assertTrue(bindable(port), "port $port still bound after stop()")
    }

    @Test
    fun `a failed bind is not reported again as an uncaught coroutine exception`() {
        // runTest fails with UncaughtExceptionsBeforeTest when an exception escaped a coroutine
        // since the previous runTest: the first call arms that check, the second reads it.
        runTest { }
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { busy ->
            McpServerManager.start(busy.localPort)
            assertIs<McpStatus.Failed>(McpServerManager.status.value)
        }
        // CIO reports the bind failure from its accept coroutine, asynchronously. Best effort:
        // a report later than this would pass unseen (it failed without the engine handler).
        Thread.sleep(500)
        runTest { }
    }

    @Test
    fun `the server follows the desired state, ending on its last value`() {
        val first = freeLoopbackPort()
        val second = freeLoopbackPort()
        val desired = MutableStateFlow(true to first)
        val job = McpServerManager.follow(desired)
        try {
            awaitStatus { it is McpStatus.Running && it.endpoint.port == first }
            desired.value = true to second
            awaitStatus { it is McpStatus.Running && it.endpoint.port == second }
            assertTrue(bindable(first), "the first port is still bound after the restart on the second")

            desired.value = true to first
            desired.value = false to first
            awaitStatus { it == McpStatus.Stopped }
            Thread.sleep(300) // a late start would show up here
            assertEquals(McpStatus.Stopped, McpServerManager.status.value)
            assertTrue(bindable(first) && bindable(second))
        } finally {
            runBlocking { job.cancelAndJoin() }
        }
    }
}
