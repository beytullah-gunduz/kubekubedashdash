package com.kubekubedashdash.mcp

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The MCP server's real Ktor composition ([mcpModule]): the app's checks in front
 * of the SDK's routes and the SDK's own Host check. A GET to [MCP_PATH] without a
 * session that gets through every check reaches the SDK's Streamable HTTP endpoint,
 * which answers 400 "No valid session ID provided"; a check that rejects it answers
 * 401 (bearer) or 403 (Host/Origin) first.
 */
class McpModuleTest {

    private val token = "TOKEN123"

    @Test
    fun `lan mode accepts a client that connects by LAN address`() = testApplication {
        application { mcpModule(localhostOnly = false, requireAuth = true, port = 3001, expectedToken = token, mcpServer = McpServerManager.createMcpServer()) }
        val r = client.get(MCP_PATH) {
            header(HttpHeaders.Host, "attacker.example:3001")
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertTrue(r.bodyAsText().contains("No valid session ID"), "expected the SDK's Streamable HTTP endpoint, got: ${r.bodyAsText()}")
    }

    @Test
    fun `lan mode still requires the bearer token`() = testApplication {
        application { mcpModule(localhostOnly = false, requireAuth = true, port = 3001, expectedToken = token, mcpServer = McpServerManager.createMcpServer()) }
        val r = client.get(MCP_PATH) { header(HttpHeaders.Host, "attacker.example:3001") }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
    }

    @Test
    fun `localhost mode accepts the loopback authority`() = testApplication {
        application { mcpModule(localhostOnly = true, requireAuth = true, port = 3001, expectedToken = token, mcpServer = McpServerManager.createMcpServer()) }
        val r = client.get(MCP_PATH) {
            header(HttpHeaders.Host, "127.0.0.1:3001")
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertTrue(r.bodyAsText().contains("No valid session ID"), "expected the SDK's Streamable HTTP endpoint, got: ${r.bodyAsText()}")
    }

    @Test
    fun `localhost mode rejects a LAN address`() = testApplication {
        application { mcpModule(localhostOnly = true, requireAuth = true, port = 3001, expectedToken = token, mcpServer = McpServerManager.createMcpServer()) }
        val r = client.get(MCP_PATH) {
            header(HttpHeaders.Host, "attacker.example:3001")
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.Forbidden, r.status)
    }

    @Test
    fun `the SDK's own Host check would reject a LAN address, which is why LAN mode turns it off`() = testApplication {
        application {
            installMcpAuth(localhostOnly = false, requireAuth = true, port = 3001, expectedToken = token)
            mcpStreamableHttp(path = MCP_PATH, enableDnsRebindingProtection = true) { McpServerManager.createMcpServer() }
        }
        val r = client.get(MCP_PATH) {
            header(HttpHeaders.Host, "attacker.example:3001")
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertTrue(r.bodyAsText().contains("Invalid Host"), "expected the SDK's DNS-rebinding rejection, got: ${r.bodyAsText()}")
    }

    @Test
    fun `localhost mode accepts the loopback Origin through both Host checks`() = testApplication {
        application { mcpModule(localhostOnly = true, requireAuth = true, port = 3001, expectedToken = token, mcpServer = McpServerManager.createMcpServer()) }
        val r = client.get(MCP_PATH) {
            header(HttpHeaders.Host, "127.0.0.1:3001")
            header(HttpHeaders.Origin, "http://127.0.0.1:3001")
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertTrue(r.bodyAsText().contains("No valid session ID"), "expected the SDK's Streamable HTTP endpoint, got: ${r.bodyAsText()}")
    }

    @Test
    fun `localhost mode without a token is refused by the bearer check first`() = testApplication {
        application { mcpModule(localhostOnly = true, requireAuth = true, port = 3001, expectedToken = token, mcpServer = McpServerManager.createMcpServer()) }
        val r = client.get(MCP_PATH) { header(HttpHeaders.Host, "attacker.example:3001") }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
    }

    @Test
    fun `the SDK answers a POST that is not an initialize with no session`() = testApplication {
        application { mcpModule(localhostOnly = true, requireAuth = true, port = 3001, expectedToken = token, mcpServer = McpServerManager.createMcpServer()) }
        val r = client.post(MCP_PATH) {
            header(HttpHeaders.Host, "127.0.0.1:3001")
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.ContentType, "application/json")
            header(HttpHeaders.Accept, "application/json, text/event-stream")
            setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertTrue(r.bodyAsText().contains("Server not initialized"), "expected the SDK's refusal, got: ${r.bodyAsText()}")
    }

    @Test
    fun `an old SSE client opening GET slash is told the transport moved`() = testApplication {
        application { mcpModule(localhostOnly = true, requireAuth = true, port = 3001, expectedToken = token, mcpServer = McpServerManager.createMcpServer()) }
        val gone = client.get("/") {
            header(HttpHeaders.Host, "127.0.0.1:3001")
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.Gone, gone.status)
        assertEquals(SSE_REMOVED_MESSAGE, gone.bodyAsText())
        val noToken = client.get("/") { header(HttpHeaders.Host, "127.0.0.1:3001") }
        assertEquals(HttpStatusCode.Unauthorized, noToken.status)
    }
}
