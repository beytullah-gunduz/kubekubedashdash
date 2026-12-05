package com.kubekubedashdash.mcp

import io.ktor.server.engine.EmbeddedServer
import io.modelcontextprotocol.kotlin.sdk.server.Server
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** Where a running MCP server listens, as the settings show it. */
data class McpEndpoint(val port: Int, val localhostOnly: Boolean) {

    /** The address the server binds: loopback, or every interface in LAN mode. */
    val bindHost: String get() = if (localhostOnly) "127.0.0.1" else "0.0.0.0"

    /**
     * A LAN bind listens on every interface: there is no single URL to show, so name the
     * port and the URL shape that works from another machine.
     */
    val label: String
        get() = if (localhostOnly) {
            "Running on http://$bindHost:$port$MCP_PATH"
        } else {
            "Running on all network interfaces, port $port · http://<this machine's address>:$port$MCP_PATH"
        }
}

/** The MCP server's state as the settings show it ([McpServerManager.status]). */
sealed interface McpStatus {
    data object Stopped : McpStatus

    data class Running(val endpoint: McpEndpoint, val bearerToken: String?) : McpStatus

    /** The last start on [port] failed, most often because another process holds the port. */
    data class Failed(val port: Int) : McpStatus
}

/** One started MCP server: the Ktor engine and the SDK [Server] behind it. Only [McpServerManager] holds one. */
internal class RunningMcp(private val ktor: EmbeddedServer<*, *>, private val sdk: Server) {
    /**
     * Stops Ktor, then closes the SDK Server. Closing the Server is what ends tool calls:
     * under Streamable HTTP no request lives as long as a session, so stopping Ktor cancels
     * only the POSTs in flight, and a tool handler runs in its session's scope, which the SDK
     * cancels only when that session's transport closes (McpStopInterruptsToolTest).
     * The 3 s timeout is a backstop only: session and Server closes run non-cancellable, so it
     * cannot cut one short. In practice this takes about 1 s per still-open GET stream at most.
     */
    fun stop() {
        try {
            ktor.stop(gracePeriodMillis = 1000, timeoutMillis = 3000)
        } finally {
            runBlocking {
                withTimeoutOrNull(3.seconds) {
                    // Sessions first, each on its own: Server.close() closes its notification
                    // service before any session, and stops at the first session that throws.
                    sdk.sessions.values.forEach { runCatching { it.close() } }
                    sdk.close()
                }
            }
        }
    }
}
