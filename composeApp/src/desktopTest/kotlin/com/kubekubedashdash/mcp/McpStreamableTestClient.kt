package com.kubekubedashdash.mcp

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture

/**
 * A minimal Streamable HTTP MCP client over `java.net.http` (HTTP/1.1 forced), for tests
 * that need to drive the real CIO + SDK stack on an ephemeral loopback port.
 */
internal class McpStreamableTestClient(port: Int, private val token: String? = null) {

    private val http: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5))
        .build()

    val endpoint: URI = URI.create("http://127.0.0.1:$port/mcp")

    var sessionId: String? = null
        private set

    private fun request(builder: HttpRequest.Builder): HttpRequest.Builder {
        builder.header("Content-Type", "application/json")
        builder.header("Accept", "application/json, text/event-stream")
        if (token != null) builder.header("Authorization", "Bearer $token")
        val id = sessionId
        if (id != null) {
            builder.header("Mcp-Session-Id", id)
            builder.header("MCP-Protocol-Version", "2025-06-18")
        }
        return builder
    }

    fun post(body: String, timeout: Duration = Duration.ofSeconds(10)): HttpResponse<String> = http.send(
        request(HttpRequest.newBuilder(endpoint).timeout(timeout)).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    fun postAsync(body: String): CompletableFuture<HttpResponse<String>> = http.sendAsync(
        request(HttpRequest.newBuilder(endpoint)).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    fun initialize() {
        val r = post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"0"}}}""")
        check(r.statusCode() == 200) { "initialize answered ${r.statusCode()}: ${r.body()}" }
        check("serverInfo" in r.body()) { "initialize answered without serverInfo: ${r.body()}" }
        sessionId = r.headers().firstValue("Mcp-Session-Id").orElseThrow { IllegalStateException("initialize answered without Mcp-Session-Id") }
        val n = post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
        check(n.statusCode() == 202) { "notifications/initialized answered ${n.statusCode()}" }
    }

    fun delete(): HttpResponse<String> = http.send(
        request(HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(10))).DELETE().build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    fun close() {
        http.shutdownNow()
    }
}
