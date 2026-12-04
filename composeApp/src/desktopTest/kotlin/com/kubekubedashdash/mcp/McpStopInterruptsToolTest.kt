package com.kubekubedashdash.mcp

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A tool call that is still blocking in [McpServerManager.blockingCall] when the
 * server stops must have its worker interrupted, over the real CIO + Streamable HTTP
 * transport ([mcpModule]). A tool handler is a job in the SDK's per-session handler
 * scope, not a child of any Ktor call, and no request lives as long as a session, so
 * stopping Ktor alone does not reach it: [shutdownMcp] gets there by closing the SDK
 * Server, which closes every session's transport and cancels that scope. Binds an
 * ephemeral loopback port only; no real user state.
 */
class McpStopInterruptsToolTest {

    @Test
    fun `stopping the server interrupts a tool call that is still blocking`() {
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
        } finally {
            shutdownMcp(ktor, mcpServer)
            client.close()
        }
        assertTrue(interrupted.await(5, TimeUnit.SECONDS), "stop() did not interrupt the blocking tool call")
    }

    @Test
    fun `stopping Ktor alone leaves the tool running, which is why shutdownMcp closes the Server`() {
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
            ktor.stop(gracePeriodMillis = 1000, timeoutMillis = 3000)
            assertFalse(
                interrupted.await(2, TimeUnit.SECONDS),
                "Ktor's stop now interrupts tool calls by itself: the SDK changed; shutdownMcp's Server.close() may be redundant; delete this test rather than the close",
            )
        } finally {
            // No-op after the stop above; stops the server when setup failed before reaching it.
            runCatching { ktor.stop(gracePeriodMillis = 0, timeoutMillis = 500) }
            runBlocking { mcpServer.close() }
            client.close()
        }
        assertTrue(interrupted.await(5, TimeUnit.SECONDS), "closing the Server did not interrupt the blocking tool call")
    }
}
