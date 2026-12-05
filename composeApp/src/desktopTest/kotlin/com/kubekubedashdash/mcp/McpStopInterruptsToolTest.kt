package com.kubekubedashdash.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * A tool call that is still blocking in [McpServerManager.blockingCall] when the server
 * stops must have its worker interrupted, over the real CIO + Streamable HTTP transport
 * ([mcpModule]). A tool handler is a job in the SDK's per-session handler scope, not a
 * child of any Ktor call, and no request lives as long as a session, so stopping Ktor
 * alone does not reach it: [RunningMcp.stop] gets there by closing the SDK Server, which
 * closes every session's transport and cancels that scope.
 */
class McpStopInterruptsToolTest {

    @Test
    fun `stopping the server interrupts a tool call that is still blocking`() {
        val s = HangingToolServer()
        try {
            s.startHangingCall()
        } finally {
            s.close() // RunningMcp.stop(), the path under test
        }
        assertTrue(s.wasInterruptedWithin(5), "stop() did not interrupt the blocking tool call")
    }

    @Test
    fun `stopping Ktor alone leaves the tool running, which is why RunningMcp stop closes the Server`() {
        val s = HangingToolServer()
        try {
            s.startHangingCall()
            s.ktor.stop(gracePeriodMillis = 1000, timeoutMillis = 3000)
            assertFalse(
                s.wasInterruptedWithin(2),
                "Ktor's stop now interrupts tool calls by itself: the SDK changed; RunningMcp.stop's Server.close() may be redundant; delete this test rather than the close",
            )
        } finally {
            // No-op after the stop above; stops the server when setup failed before reaching it.
            runCatching { s.ktor.stop(gracePeriodMillis = 0, timeoutMillis = 500) }
            runCatching { runBlocking { withTimeoutOrNull(3.seconds) { s.mcpServer.close() } } }
            runCatching { s.client.close() }
        }
        assertTrue(s.wasInterruptedWithin(5), "closing the Server did not interrupt the blocking tool call")
    }
}
