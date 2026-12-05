package com.kubekubedashdash.mcp

import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A client ending its session with `DELETE /mcp` while a tool call is still blocking in
 * [McpServerManager.blockingCall] must have that worker interrupted within seconds, over
 * the real CIO + Streamable HTTP transport ([mcpModule]), with the server left running.
 * DELETE closes the session's transport, whereupon the SDK cancels the session's handler
 * scope, which interrupts the worker. A client that merely drops the connection of the
 * pending POST interrupts nothing, by contrast (see the mcpWorkers comment in
 * McpServerManager).
 */
class McpSessionDeleteInterruptsToolTest {

    @Test
    fun `ending the session with DELETE interrupts a tool call that is still blocking`() {
        val s = HangingToolServer()
        try {
            s.startHangingCall()
            assertEquals(1, s.mcpServer.sessions.size)

            val d = s.client.delete()
            assertEquals(2, d.statusCode() / 100, "DELETE answered ${d.statusCode()}: ${d.body()}")

            assertTrue(s.wasInterruptedWithin(5), "ending the session did not interrupt the blocking tool call")
            // The SDK drops the session right after cancelling its handlers; poll rather than race it.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (s.mcpServer.sessions.isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
            assertEquals(0, s.mcpServer.sessions.size, "the ended session was never released")
        } finally {
            s.client.close()
            s.running.stop()
        }
    }
}
