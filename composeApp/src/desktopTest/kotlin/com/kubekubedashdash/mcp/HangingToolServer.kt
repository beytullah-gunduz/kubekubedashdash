package com.kubekubedashdash.mcp

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue

/**
 * The production [mcpModule] on real CIO, on an ephemeral loopback port (localhost-only, no
 * auth), with one tool, `hang`, that blocks in [McpServerManager.blockingCall] until its
 * worker is interrupted, and a [client] for it. No real user state.
 */
internal class HangingToolServer {

    val started = CountDownLatch(1)
    val interrupted = CountDownLatch(1)

    val mcpServer = Server(
        serverInfo = Implementation(name = "test", version = "0"),
        options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
    ).apply {
        addTool(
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
    }

    val port = freeLoopbackPort()

    val ktor = embeddedServer(CIO, host = "127.0.0.1", port = port) {
        mcpModule(localhostOnly = true, requireAuth = false, port = port, expectedToken = null, mcpServer = mcpServer)
    }.start(wait = false)

    /** What [McpServerManager] holds for this server; its `stop()` is the production shutdown. */
    val running = RunningMcp(ktor, mcpServer)

    val client = McpStreamableTestClient(port)

    /** Opens a session and starts a `hang` call, returning once the tool is blocking. */
    fun startHangingCall() {
        client.initialize()
        client.postAsync("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"hang","arguments":{}}}""")
        assertTrue(started.await(10, TimeUnit.SECONDS), "the tool never started")
    }

    fun wasInterruptedWithin(seconds: Long): Boolean = interrupted.await(seconds, TimeUnit.SECONDS)

    /** The production shutdown, then the client; each runs even if the other throws. */
    fun close() {
        runCatching { running.stop() }
        runCatching { client.close() }
    }
}
