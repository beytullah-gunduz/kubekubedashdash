package com.kubekubedashdash.uismoke

import com.kubekubedashdash.mcp.MCP_PATH
import com.kubekubedashdash.mcp.MCP_SWITCH_DESCRIPTION
import com.kubekubedashdash.mcp.McpEndpoint
import com.kubekubedashdash.mcp.McpSwitchState
import com.kubekubedashdash.mcp.label
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import java.net.http.HttpClient as JdkHttpClient

// Steps of the s10 scenario: the app's own MCP server (Settings → Integrations), not the Compose
// Hot Reload MCP that drives the app. Every port is a free loopback port (freeLoopbackPort), so a
// copy of the app already serving MCP on the default port is never touched.

/** True when something accepts a connection on 127.0.0.1:[port]. */
internal fun listening(port: Int): Boolean = runCatching {
    Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 500) }
}.isSuccess

/** Open Settings on its Integrations section, where the MCP server's switch and port are. */
internal fun openMcpSettings(win: String) {
    clickDesc(win, "Settings")
    must("the Settings dialog") { find(win, text = "Integrations", timeout = 0.seconds) != null }
    clickText(win, "Integrations")
    must("the MCP server's switch") { find(win, desc = MCP_SWITCH_DESCRIPTION, timeout = 0.seconds) != null }
}

/** The switch's state when the server runs on loopback [port]. */
internal fun runningOn(port: Int) = McpSwitchState.Running(McpEndpoint(port, localhostOnly = true))

/**
 * Wait until the text beside the switch reads [state]'s label. Settings merges its texts into one
 * node, so this is a substring match; "Disabled" alone also appears elsewhere, so that one is
 * matched after the end of the section's description ("… for AI tools").
 */
internal fun mustMcpSwitch(win: String, state: McpSwitchState) {
    val needle = if (state == McpSwitchState.Disabled) "for AI tools ${state.label}" else state.label
    must("the MCP switch to read \"${state.label}\"") {
        find(win, text = needle, match = Match.CONTAINS, clickable = false, timeout = 0.seconds) != null
    }
}

internal fun toggleMcpSwitch(win: String) = clickDesc(win, MCP_SWITCH_DESCRIPTION)

/** Replace the port field's text; the field is found by the port it shows now. */
internal fun typeMcpPort(win: String, current: Int, next: Int) = typeText(win, "the port field showing $current", next.toString()) { it.editableText == current.toString() }

/** The bearer token Settings shows while the server runs with authentication on, or null after 10 s. */
internal fun mcpToken(win: String): String? {
    var token: String? = null
    waitUntil(10.seconds) {
        token = nodes(win).firstNotNullOfOrNull { n ->
            n.editableText?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
        }
        token != null
    }
    return token
}

/** The preferences store in this scenario's data directory. */
internal fun preferencesFile() = File(SmokeRun.scenarioDir, "data/settings_preferences.preferences_pb")

/** The HTTP status of one MCP initialize POST to loopback [port], with [token] as bearer if given. */
internal fun initializeStatus(port: Int, token: String?): Int {
    val body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":""" +
        """{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"ui-smoke","version":"0"}}}"""
    val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$MCP_PATH"))
        .timeout(10.seconds.toJavaDuration())
        .header("Content-Type", "application/json")
        .header("Accept", "application/json, text/event-stream")
        .apply { if (token != null) header("Authorization", "Bearer $token") }
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build()
    return JdkHttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
}

/** A tool's answer: its first text, and whether the server flagged it as an error. */
internal data class ToolAnswer(val isError: Boolean, val text: String)

/** A session of the MCP SDK's own Kotlin client on loopback [port], over real HTTP. */
internal class McpSession(port: Int, token: String?) : AutoCloseable {
    private val http = HttpClient(CIO) { install(SSE) }
    private val transport = StreamableHttpClientTransport(http, "http://127.0.0.1:$port$MCP_PATH", requestBuilder = {
        if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
    })
    private val client = Client(Implementation(name = "ui-smoke", version = "0"))

    val sessionId: String? get() = transport.sessionId

    fun connect() = blocking { client.connect(transport) }

    fun toolNames(): List<String> = blocking { client.listTools().tools.map { it.name } }

    fun call(tool: String, arguments: Map<String, Any?> = emptyMap()): ToolAnswer = blocking {
        val result = client.callTool(tool, arguments)
        ToolAnswer(result.isError == true, (result.content.firstOrNull() as? TextContent)?.text.orEmpty())
    }

    override fun close() {
        runCatching { blocking { client.close() } }
        http.close()
    }

    private fun <T> blocking(block: suspend () -> T): T = runBlocking { withTimeout(20.seconds) { block() } }
}
