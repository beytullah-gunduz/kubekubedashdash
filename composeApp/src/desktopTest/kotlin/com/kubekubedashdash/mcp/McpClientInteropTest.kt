package com.kubekubedashdash.mcp

import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The SDK's own Kotlin MCP client against [mcpModule] (bearer on, in `testApplication`):
 * initialize, `tools/list` and a `tools/call` round-trip over Streamable HTTP, including
 * the `Mcp-Session-Id` header and the session DELETE. No cluster is open (the resolver's
 * source is stubbed), so no real user state is read.
 */
class McpClientInteropTest {

    private val token = "TOKEN123"

    @Test
    fun `the SDK client lists tools and calls list_clusters through the production module`() = testApplication {
        val previous = McpClusterResolver.clusterSource
        McpClusterResolver.clusterSource = { emptyList() }
        try {
            // localhostOnly = false: the test host's Host header is "localhost" (no port), which the
            // app's 127.0.0.1:<port> check would refuse; the bearer check still runs.
            application { mcpModule(localhostOnly = false, requireAuth = true, port = 80, expectedToken = token, mcpServer = McpServerManager.createMcpServer()) }
            val http = createClient { install(SSE) }
            val transport = StreamableHttpClientTransport(http, MCP_PATH, requestBuilder = { header(HttpHeaders.Authorization, "Bearer $token") })
            val client = Client(Implementation(name = "interop-test", version = "0"))
            try {
                client.connect(transport)
                val tools = client.listTools().tools.map { it.name }
                for (expected in listOf("list_clusters", "list_resources", "get_resource_yaml", "get_pod_logs")) {
                    assertTrue(expected in tools, "tool $expected missing from $tools")
                }
                val result = client.callTool("list_clusters", emptyMap())
                assertNotEquals(true, result.isError, "list_clusters failed: ${result.content}")
                val text = (result.content.first() as TextContent).text
                assertTrue(text.replace(" ", "").replace("\n", "").contains("\"clusters\":[]"), "unexpected list_clusters result: $text")
                assertEquals(true, transport.sessionId != null, "the transport never received an Mcp-Session-Id")
            } finally {
                runCatching { transport.terminateSession() }
                runCatching { client.close() }
            }
        } finally {
            McpClusterResolver.clusterSource = previous
        }
    }
}
