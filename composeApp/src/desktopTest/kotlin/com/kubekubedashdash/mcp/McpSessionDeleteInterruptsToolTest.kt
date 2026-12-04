package com.kubekubedashdash.mcp

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.buildJsonObject
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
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
 * McpServerManager). Binds an ephemeral loopback port only; no real user state.
 */
class McpSessionDeleteInterruptsToolTest {

    @Test
    fun `ending the session with DELETE interrupts a tool call that is still blocking`() {
        val started = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val mcpServer = Server(
            serverInfo = Implementation(name = "test", version = "0"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
        )
        mcpServer.addTool(
            name = "hang",
            description = "Blocks until interrupted",
            inputSchema = ToolSchema(properties = buildJsonObject {}, required = emptyList()),
        ) { _ ->
            McpServerManager.toolCall("hang") {
                McpServerManager.blockingCall {
                    started.countDown()
                    try {
                        Thread.sleep(60_000)
                    } catch (e: InterruptedException) {
                        interrupted.countDown()
                        throw e
                    }
                    error("the blocking call was never interrupted")
                }
            }
        }
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val ktor = embeddedServer(CIO, host = "127.0.0.1", port = port) {
            mcpModule(localhostOnly = true, requireAuth = false, port = port, expectedToken = null, mcpServer = mcpServer)
        }.start(wait = false)
        val client = McpStreamableTestClient(port)
        try {
            client.initialize()
            client.postAsync("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"hang","arguments":{}}}""")
            assertTrue(started.await(10, TimeUnit.SECONDS), "the tool never started")
            assertEquals(1, mcpServer.sessions.size)

            val d = client.delete()
            assertEquals(2, d.statusCode() / 100, "DELETE answered ${d.statusCode()}: ${d.body()}")

            assertTrue(interrupted.await(5, TimeUnit.SECONDS), "ending the session did not interrupt the blocking tool call")
            // The SDK drops the session right after cancelling its handlers; poll rather than race it.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (mcpServer.sessions.isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
            assertEquals(0, mcpServer.sessions.size, "the ended session was never released")
        } finally {
            client.close()
            ktor.stop(gracePeriodMillis = 1000, timeoutMillis = 3000)
        }
    }
}
