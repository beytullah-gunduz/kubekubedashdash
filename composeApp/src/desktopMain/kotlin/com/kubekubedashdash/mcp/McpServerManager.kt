package com.kubekubedashdash.mcp

import com.kubekubedashdash.data.repository.PreferenceRepository
import com.kubekubedashdash.util.describeFailureShape
import com.kubekubedashdash.util.isInterruption
import io.fabric8.kubernetes.client.KubernetesClientException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceResult
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.slf4j.LoggerFactory
import java.net.BindException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

object McpServerManager {

    private val log = LoggerFactory.getLogger(McpServerManager::class.java)
    private val json = Json { prettyPrint = true }

    const val DEFAULT_PORT = 3001

    /** How long the port field must stay unchanged before the server moves to it. */
    private val PORT_TYPING_PAUSE = 400.milliseconds

    /**
     * `get_pod_logs` bounds. Without a cap, `tailLines: 2147483647` reaches
     * the API server as-is and a chatty pod's whole log lands in one String.
     */
    internal const val DEFAULT_TAIL_LINES = 100
    internal const val MAX_TAIL_LINES = 5_000

    /** Upper bound on concurrent blocking fabric8 calls made for MCP clients; see [blockingCall]. */
    internal const val MCP_WORKERS = 8

    private const val CONTEXT_ARG_DESC =
        "Target cluster kube-context. Optional when exactly one cluster is open; " +
            "when several are open, call the list_clusters tool and pass one of its contexts."

    internal val MCP_YAML_ALLOWLIST = setOf(
        "pod", "deployment", "service", "namespace",
        "statefulset", "daemonset", "replicaset",
        "job", "cronjob", "ingress",
        "persistentvolume", "persistentvolumeclaim", "storageclass",
        // Excluded: "secret" (data field is base64'd credentials),
        //           "configmap" (frequently misused for credentials),
        //           "node"      (kubelet bootstrap details).
    )

    private fun isYamlAllowed(kind: String): Boolean = kind.lowercase() in MCP_YAML_ALLOWLIST

    /** An all-digit request as a Long, `Long.MAX_VALUE` when it overflows one; anything else is null. */
    private fun requestedTail(raw: String?): Long? = raw?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.let { it.toLongOrNull() ?: Long.MAX_VALUE }

    /** Missing, non-numeric, zero or negative → the default; larger than [MAX_TAIL_LINES] (however large) → the cap. */
    internal fun clampTailLines(raw: String?): Int = requestedTail(raw)?.takeIf { it > 0 }?.coerceAtMost(MAX_TAIL_LINES.toLong())?.toInt() ?: DEFAULT_TAIL_LINES

    /** True when [raw] asked for more than [MAX_TAIL_LINES]: the result then carries [tailCapNotice] first. */
    internal fun tailLinesCapped(raw: String?): Boolean = (requestedTail(raw) ?: 0L) > MAX_TAIL_LINES

    internal fun tailCapNotice(raw: String): String = "Output limited to the last $MAX_TAIL_LINES lines (${raw.take(32)} requested)."

    // Since MCP SDK 0.15 each tool and resource handler is a job in the SDK's
    // per-connection handler scope (at most 64 running per connection), not a
    // child of a Ktor call: it starts inside the POST that delivered it and
    // moves to Dispatchers.Default at its first suspension. A blocking fabric8
    // call made there directly would hold that POST's Ktor thread (an IO
    // permit) or, after a suspension, pin a Default thread, for as long as
    // fabric8 kept retrying (10 s request timeout × 11 attempts on its default
    // budget; the app now caps it at 5 retries, see withBoundedRetries); enough
    // held IO permits starved the app's own informers and polls, which share
    // IO's 64. Two guards. The calls run on a limitedParallelism view of IO:
    // such a view delegates to the UNLIMITED scheduler, so its MCP_WORKERS
    // permits are granted in addition to IO's cap and MCP load can neither
    // take the informers' permits nor pin Default threads; beyond MCP_WORKERS,
    // calls queue (suspended, holding no thread) until a permit frees — the
    // cost is latency on a burst against a dead cluster, which the cap on
    // fabric8's retry budget (F10) now bounds at about a minute. And
    // runInterruptible rather than withContext, so a cancelled call frees its
    // worker at once instead of parking for the fabric8 timeout. Four things
    // cancel one. A client ending its session with `DELETE /mcp` closes the transport,
    // whereupon the SDK cancels that session's handlers (McpSessionDeleteInterruptsToolTest).
    // stop() closes the SDK Server after stopping Ktor, which closes every session the same way
    // (on an enable/disable toggle or the shutdown hook; McpStopInterruptsToolTest). A session idle
    // for MCP_SESSION_IDLE_TIMEOUT expires and closes likewise. And a client's notifications/cancelled cancels
    // that one call. A client that only drops the connection of a pending tools/call POST cancels
    // nothing once it has sent notifications/initialized (before that, the handler runs inside the
    // POST and is cancelled with it): the POST ends but the handler, which runs in the session's
    // scope, keeps its worker until fabric8 gives up. The workers are shared by every session, so a
    // client killed with MCP_WORKERS calls in flight against a dead cluster makes the other clients'
    // calls queue for up to that bound too: accepted, the cap protects the app, not each client.
    // (The HTTP request itself is not aborted:
    // fabric8's OperationSupport.waitForResult never cancels the future; the
    // response arrives and is discarded.)
    private val mcpWorkers = Dispatchers.IO.limitedParallelism(MCP_WORKERS, "mcp-workers")

    internal suspend fun <T> blockingCall(block: () -> T): T = runInterruptible(mcpWorkers, block)

    /** `{"error": message}` with `isError`, the shape [toolResolutionError] uses. */
    private fun toolError(message: String) = CallToolResult(content = listOf(TextContent(text = buildJsonObject { put("error", message) }.toString())), isError = true)

    /** The API server's own sentence when fabric8 carried a `Status`; fabric8's own message, which embeds the request URL, only when it did not. */
    internal fun errorText(e: Throwable): String = (e as? KubernetesClientException)?.status?.message?.takeIf { it.isNotBlank() } ?: e.message?.takeIf { it.isNotBlank() } ?: (e::class.simpleName ?: "Unknown error")

    /**
     * Every tool body runs in here (F9). A failure becomes an `isError` result
     * carrying the API's message, logged once at WARN without a trace — a 403
     * is not an app bug. An interrupted fabric8 call is a cancellation, not an
     * error: `blockingCall` interrupts the worker when the request is cancelled
     * (a session closed by DELETE, expiry or stop()), fabric8 launders the
     * InterruptedException into a KubernetesClientException, and
     * runInterruptible passes that through unchanged even though the job is
     * cancelled — so the cancelled job is checked first, then the cause chain.
     */
    internal suspend fun toolCall(tool: String, block: suspend () -> CallToolResult): CallToolResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        if (isInterruption(e)) throw CancellationException("MCP tool $tool interrupted", e)
        log.warn("MCP tool {} failed: {}", tool, describeFailureShape(e))
        log.debug("MCP tool {} failed ({}): {}", tool, e::class.simpleName, e.message)
        toolError(errorText(e))
    }

    // start() and stop() are @Synchronized because three callers reach them: the preference
    // follower below (on [control]), the JVM shutdown hook, and the release canary and tests,
    // which call them directly. [handle] is only touched under that lock; [status] is what
    // everyone else reads.
    private var handle: RunningMcp? = null

    private val _status = MutableStateFlow<McpStatus>(McpStatus.Stopped)

    /**
     * The server's state, the only one callers read. One flow for the whole process, so every
     * window and tab shows the same thing; written only inside start()/stop().
     */
    val status: StateFlow<McpStatus> = _status.asStateFlow()

    val bearerToken: String? get() = (status.value as? McpStatus.Running)?.bearerToken

    val isRunning: Boolean get() = status.value is McpStatus.Running

    // A failed bind surfaces twice: start() throws (handled there) and CIO's accept coroutine
    // reports the same BindException as uncaught. Only that duplicate is quiet; any other
    // engine coroutine failure still reaches the log as a warning.
    private val engineFailures = CoroutineExceptionHandler { _, e ->
        if (generateSequence(e) { it.cause }.any { it is BindException }) {
            log.debug("MCP server bind failure reported again by the engine: {}", describeFailureShape(e))
        } else {
            log.warn("MCP server coroutine failed: {}", describeFailureShape(e))
        }
    }

    // A single worker, so blocking start/stop calls stay off the UI thread and never overlap.
    private val control = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1, "mcp-control"))

    private val following = AtomicBoolean(false)

    /**
     * Keeps the server in step with the "MCP enabled" and port preferences, from launch on,
     * once they have loaded. Called from main(); Settings only writes the preferences. A second
     * call does nothing.
     */
    @OptIn(FlowPreview::class)
    fun followPreferences() {
        if (!following.compareAndSet(false, true)) return
        control.launch {
            PreferenceRepository.preferencesLoaded.first { it }
            // The port field applies every valid prefix as it is typed (8, 80, 808, 8080): wait
            // for the typing to pause before binding, so the server and its token are not
            // restarted once per keystroke. The switch is not delayed.
            val port = PreferenceRepository.mcpServerPort.debounce(PORT_TYPING_PAUSE)
            follow(combine(PreferenceRepository.mcpServerEnabled, port, ::Pair))
        }
    }

    /**
     * Starts, restarts or stops the server as [desired] (enabled, port) changes; an unchanged
     * value does nothing. Conflated: values that arrive while a start or stop runs collapse into
     * the latest one.
     */
    internal fun follow(desired: Flow<Pair<Boolean, Int>>): Job = control.launch {
        desired.conflate().distinctUntilChanged().collect { (enabled, port) ->
            if (enabled) start(port) else stop()
        }
    }

    @Synchronized
    fun start(port: Int = DEFAULT_PORT) {
        if (handle != null) {
            log.info("MCP server already running, stopping first")
            stop()
        }

        val localhostOnly = PreferenceRepository.mcpLocalhostOnly.value
        val requestedAuth = PreferenceRepository.mcpRequireAuth.value
        // Security hardening (audit S2): a non-localhost bind exposes the
        // connected cluster to the LAN. Authentication is then NOT optional —
        // force it on even if the user turned it off, so the "0.0.0.0 + no
        // token" combination is unreachable at runtime. localhost-only + no
        // auth is still permitted (loopback, low risk). The Settings UI still
        // shows its inline warning; this is the non-bypassable backstop.
        val requireAuth = requestedAuth || !localhostOnly
        val endpoint = McpEndpoint(port, localhostOnly)
        val bindHost = endpoint.bindHost

        if (!localhostOnly && !requestedAuth) {
            log.warn(
                "MCP server bound to {} (LAN-exposed); authentication was force-enabled " +
                    "despite the 'require auth' preference being off (audit S2).",
                bindHost,
            ) // log-safe: bindHost is the wildcard address 0.0.0.0 here, never a user host
        }

        log.info("Starting MCP server host={} port={} auth={} localhostOnly={}", bindHost, port, requireAuth, localhostOnly) // log-safe: bindHost is 127.0.0.1 or 0.0.0.0, never a user host

        var sdkServer: Server? = null
        var candidate: RunningMcp? = null
        try {
            val bearerToken = if (requireAuth) newBearerToken() else null
            val mcpServer = createMcpServer().also { sdkServer = it }
            // The supervisor lets one failing child coroutine not cancel the server.
            val engineScope = CoroutineScope(SupervisorJob() + engineFailures)
            val ktorServer = engineScope.embeddedServer(CIO, host = bindHost, port = port) {
                mcpModule(localhostOnly, requireAuth, port, bearerToken, mcpServer)
            }
            candidate = RunningMcp(ktorServer, mcpServer)
            ktorServer.start(wait = false)
            handle = candidate
            _status.value = McpStatus.Running(endpoint, bearerToken)
            log.info("MCP server started on http://{}:{}{} (Streamable HTTP)", bindHost, port, MCP_PATH) // log-safe: bindHost is 127.0.0.1 or 0.0.0.0, never a user host
        } catch (e: Exception) {
            // Ktor reports a port in use as a cancelled job, so the shape says little; the
            // trace (debug) carries the cause.
            log.error("Failed to start MCP server on port {}: {}", port, describeFailureShape(e))
            log.debug("Failed to start MCP server: {}", e.message, e)
            // An engine that failed to bind still holds its Application scope, and the SDK
            // Server its session-expiry loop: stop both, or every failed attempt leaks them.
            // Before the engine exists only the SDK Server needs closing.
            val halfBuilt = candidate
            if (halfBuilt != null) {
                runCatching { halfBuilt.stop() }
            } else {
                sdkServer?.let { sdk -> runCatching { runBlocking { withTimeoutOrNull(3.seconds) { sdk.close() } } } }
            }
            _status.value = McpStatus.Failed(port)
        }
    }

    private fun newBearerToken(): String = java.security.SecureRandom.getInstanceStrong().let { sr ->
        ByteArray(32).also { sr.nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }

    @Synchronized
    fun stop() {
        handle?.let {
            log.info("Stopping MCP server")
            try {
                it.stop()
            } catch (e: Exception) {
                log.warn("Error stopping MCP server: {}", describeFailureShape(e))
                log.debug("Error stopping MCP server: {}", e.message)
            }
            handle = null
            log.info("MCP server stopped")
        }
        _status.value = McpStatus.Stopped
    }

    // Audit A3: MCP is a single endpoint but the app is multi-window, so it
    // cannot infer which open cluster a call means. Callers discover clusters
    // via `list_clusters` and pass `context`; resolution is explicit.
    private fun resolutionErrorJson(r: McpClusterResolver.ClusterResolution<*>): String = when (r) {
        McpClusterResolver.ClusterResolution.NoneConnected ->
            """{"error":"No cluster connected. Open a cluster tab first."}"""

        is McpClusterResolver.ClusterResolution.Ambiguous ->
            buildJsonObject {
                put("error", "Multiple clusters are open — pass a 'context' argument (call the list_clusters tool to discover them).")
                putJsonArray("availableContexts") { r.available.forEach { add(it) } }
            }.toString()

        is McpClusterResolver.ClusterResolution.UnknownContext ->
            buildJsonObject {
                put("error", "No open cluster matches context '${r.requested}'. Pass one of availableContexts (call list_clusters).")
                putJsonArray("availableContexts") { r.available.forEach { add(it) } }
            }.toString()

        is McpClusterResolver.ClusterResolution.Resolved<*> -> "" // not an error; unused
    }

    private fun toolResolutionError(r: McpClusterResolver.ClusterResolution<*>) = CallToolResult(content = listOf(TextContent(text = resolutionErrorJson(r))), isError = true)

    internal fun createMcpServer(): Server {
        val mcpServer = Server(
            serverInfo = Implementation(
                name = "kubedash",
                version = "1.0.0",
            ),
            options = ServerOptions(
                capabilities = ServerCapabilities(
                    resources = ServerCapabilities.Resources(subscribe = false, listChanged = false),
                    tools = ServerCapabilities.Tools(listChanged = false),
                ),
            ),
        )

        // ── Resources ───────────────────────────────────────────────────────────

        registerResource(mcpServer, "kubedash://cluster/overview", "Cluster Overview", "Cluster overview information including node/pod counts and status") {
            // Resources take no arguments, so they can only serve the single
            // open cluster. With several open the caller must use the
            // context-addressable tools instead (audit A3).
            val kubeClient = when (val r = McpClusterResolver.resolve(null)) {
                is McpClusterResolver.ClusterResolution.Resolved -> r.client
                else -> return@registerResource resolutionErrorJson(r)
            }
            blockingCall { json.encodeToString(kubeClient.getClusterInfo(namespace = null)) }
        }

        registerResource(mcpServer, "kubedash://resource-usage", "Resource Usage", "Cluster CPU and memory usage summary") {
            val kubeClient = when (val r = McpClusterResolver.resolve(null)) {
                is McpClusterResolver.ClusterResolution.Resolved -> r.client
                else -> return@registerResource resolutionErrorJson(r)
            }
            blockingCall { json.encodeToString(kubeClient.getResourceUsage(namespace = null)) }
        }

        // ── Tools ───────────────────────────────────────────────────────────────

        mcpServer.addTool(
            name = "get_resource_yaml",
            description = "Get the raw YAML definition of a specific Kubernetes resource",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    put(
                        "kind",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Resource kind. Allowed: " + MCP_YAML_ALLOWLIST.sorted().joinToString(", "))
                        },
                    )
                    put(
                        "name",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Resource name")
                        },
                    )
                    put(
                        "namespace",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Resource namespace (optional for cluster-scoped resources)")
                        },
                    )
                    put(
                        "context",
                        buildJsonObject {
                            put("type", "string")
                            put("description", CONTEXT_ARG_DESC)
                        },
                    )
                },
                required = listOf("kind", "name"),
            ),
        ) { request ->
            toolCall("get_resource_yaml") {
                val ctx = request.arguments?.get("context")?.jsonPrimitive?.content
                val kubeClient = when (val r = McpClusterResolver.resolve(ctx)) {
                    is McpClusterResolver.ClusterResolution.Resolved -> r.client
                    else -> return@toolCall toolResolutionError(r)
                }
                val kind = request.arguments?.get("kind")?.jsonPrimitive?.content ?: ""
                if (!isYamlAllowed(kind)) {
                    return@toolCall toolError("Kind '$kind' is not exposed via MCP. Allowed kinds: ${MCP_YAML_ALLOWLIST.sorted().joinToString(", ")}")
                }
                val name = request.arguments?.get("name")?.jsonPrimitive?.content ?: ""
                val namespace = request.arguments?.get("namespace")?.jsonPrimitive?.content
                val yaml = blockingCall { kubeClient.fetchResourceYaml(kind, name, namespace) }
                    ?: return@toolCall toolError("Resource not found: $kind '$name'" + (namespace?.let { " in namespace '$it'" } ?: ""))
                CallToolResult(content = listOf(TextContent(text = yaml)))
            }
        }

        mcpServer.addTool(
            name = "get_pod_logs",
            description = "Get recent logs from a specific pod",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    put(
                        "name",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Pod name")
                        },
                    )
                    put(
                        "namespace",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Pod namespace")
                        },
                    )
                    put(
                        "container",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Container name (optional, defaults to first container)")
                        },
                    )
                    put(
                        "tailLines",
                        buildJsonObject {
                            put("type", "integer")
                            put("description", "Number of lines to fetch from the end (default $DEFAULT_TAIL_LINES, at most $MAX_TAIL_LINES; a notice precedes the logs when the request was capped)")
                        },
                    )
                    put(
                        "context",
                        buildJsonObject {
                            put("type", "string")
                            put("description", CONTEXT_ARG_DESC)
                        },
                    )
                },
                required = listOf("name", "namespace"),
            ),
        ) { request ->
            toolCall("get_pod_logs") {
                val ctx = request.arguments?.get("context")?.jsonPrimitive?.content
                val kubeClient = when (val r = McpClusterResolver.resolve(ctx)) {
                    is McpClusterResolver.ClusterResolution.Resolved -> r.client
                    else -> return@toolCall toolResolutionError(r)
                }
                val name = request.arguments?.get("name")?.jsonPrimitive?.content ?: ""
                val namespace = request.arguments?.get("namespace")?.jsonPrimitive?.content ?: ""
                val container = request.arguments?.get("container")?.jsonPrimitive?.content
                val rawTail = request.arguments?.get("tailLines")?.jsonPrimitive?.content
                val tailLines = clampTailLines(rawTail)
                val logs = blockingCall { kubeClient.fetchPodLogs(name, namespace, container, tailLines) }
                // The notice is its own block, first: the log text is raw pod output.
                val content = buildList {
                    if (tailLinesCapped(rawTail)) add(TextContent(text = tailCapNotice(rawTail ?: "")))
                    add(TextContent(text = logs))
                }
                CallToolResult(content = content)
            }
        }

        mcpServer.addTool(
            name = "list_resources",
            description = "List Kubernetes resources of a given kind, optionally filtered by namespace",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    put(
                        "kind",
                        buildJsonObject {
                            put("type", "string")
                            put(
                                "description",
                                "Resource kind: Pod, Deployment, Service, Event, Namespace, " +
                                    "StatefulSet, DaemonSet, ReplicaSet, Job, CronJob, " +
                                    "Ingress, Endpoint, NetworkPolicy, PersistentVolume, PersistentVolumeClaim, StorageClass",
                            )
                        },
                    )
                    put(
                        "namespace",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Namespace to filter by (optional, omit for all namespaces or cluster-scoped resources)")
                        },
                    )
                    put(
                        "context",
                        buildJsonObject {
                            put("type", "string")
                            put("description", CONTEXT_ARG_DESC)
                        },
                    )
                },
                required = listOf("kind"),
            ),
        ) { request ->
            toolCall("list_resources") {
                val ctx = request.arguments?.get("context")?.jsonPrimitive?.content
                val kubeClient = when (val r = McpClusterResolver.resolve(ctx)) {
                    is McpClusterResolver.ClusterResolution.Resolved -> r.client
                    else -> return@toolCall toolResolutionError(r)
                }
                val kind = request.arguments?.get("kind")?.jsonPrimitive?.content ?: ""
                val ns = request.arguments?.get("namespace")?.jsonPrimitive?.content
                val result = blockingCall {
                    when (kind.lowercase()) {
                        "pod" -> json.encodeToString(kubeClient.getPods(ns))
                        "deployment" -> json.encodeToString(kubeClient.getDeployments(ns))
                        "service" -> json.encodeToString(kubeClient.getServices(ns))
                        "event" -> json.encodeToString(kubeClient.getEvents(ns))
                        "namespace" -> json.encodeToString(kubeClient.getNamespacesGeneric())
                        "statefulset" -> json.encodeToString(kubeClient.getStatefulSets(ns))
                        "daemonset" -> json.encodeToString(kubeClient.getDaemonSets(ns))
                        "replicaset" -> json.encodeToString(kubeClient.getReplicaSets(ns))
                        "job" -> json.encodeToString(kubeClient.getJobs(ns))
                        "cronjob" -> json.encodeToString(kubeClient.getCronJobs(ns))
                        "ingress" -> json.encodeToString(kubeClient.getIngresses(ns))
                        "endpoint" -> json.encodeToString(kubeClient.getEndpoints(ns))
                        "networkpolicy" -> json.encodeToString(kubeClient.getNetworkPolicies(ns))
                        "persistentvolume" -> json.encodeToString(kubeClient.getPersistentVolumes())
                        "persistentvolumeclaim" -> json.encodeToString(kubeClient.getPersistentVolumeClaims(ns))
                        "storageclass" -> json.encodeToString(kubeClient.getStorageClasses())
                        else -> null
                    }
                } ?: return@toolCall toolError("Unknown resource kind: $kind")
                CallToolResult(content = listOf(TextContent(text = result)))
            }
        }

        mcpServer.addTool(
            name = "list_clusters",
            description = "List the Kubernetes clusters (kube contexts) currently open in KubeKubeDashDash. " +
                "When more than one is open, pass one of these as the 'context' argument to the other tools/resources.",
            inputSchema = ToolSchema(properties = buildJsonObject {}, required = emptyList()),
        ) { _ ->
            toolCall("list_clusters") {
                val ctxs = McpClusterResolver.listContexts()
                val payload = buildJsonObject {
                    putJsonArray("clusters") { ctxs.forEach { add(it) } }
                    // true ⇒ a 'context' arg is required by the other tools.
                    put("ambiguous", ctxs.size > 1)
                }
                CallToolResult(content = listOf(TextContent(text = payload.toString())))
            }
        }

        return mcpServer
    }

    private fun registerResource(
        mcpServer: Server,
        uri: String,
        name: String,
        description: String,
        fetchContent: suspend () -> String,
    ) {
        mcpServer.addResource(
            uri = uri,
            name = name,
            description = description,
            mimeType = "application/json",
        ) { request ->
            ReadResourceResult(
                contents = listOf(
                    TextResourceContents(
                        text = fetchContent(),
                        uri = request.uri,
                        mimeType = "application/json",
                    ),
                ),
            )
        }
    }
}

/** The MCP endpoint's path: `http://<host>:<port>/mcp`. */
internal const val MCP_PATH = "/mcp"

/**
 * How long a session may go without a POST or DELETE before the SDK closes it (its default is
 * 30 minutes). Long, because an assistant session can sit unused for hours and not every client
 * re-initializes on a 404; abandoned sessions cost little next to the SDK's 10 000-session cap.
 */
internal val MCP_SESSION_IDLE_TIMEOUT = 12.hours

internal const val SSE_REMOVED_MESSAGE = "The SSE transport was removed. Connect over Streamable HTTP at $MCP_PATH."

/**
 * The MCP server's Ktor application: the app's own bearer and Host/Origin checks
 * ([installMcpAuth], on every path) in front of the SDK's Streamable HTTP endpoint at
 * [MCP_PATH] (`POST` carries JSON-RPC messages and answers with JSON, `GET` opens the
 * optional server-to-client SSE stream, `DELETE` ends a session; the session travels in
 * the `Mcp-Session-Id` header). A session idle for [MCP_SESSION_IDLE_TIMEOUT] (no POST or DELETE; an open
 * GET stream does not count) is closed and its id then answers 404; the client must
 * initialize again. Extracted from [McpServerManager.start] so tests run exactly the
 * production wiring.
 */
internal fun Application.mcpModule(
    localhostOnly: Boolean,
    requireAuth: Boolean,
    port: Int,
    expectedToken: String?,
    mcpServer: Server,
) {
    installMcpAuth(localhostOnly, requireAuth, port, expectedToken)
    // The SDK (0.13+) adds its own Host/Origin check that accepts only
    // localhost/127.0.0.1/[::1]. Localhost-only: a second layer under
    // installMcpAuth's stricter 127.0.0.1:<port> check. LAN mode: it would 403
    // every client that connects by IP or hostname, and the forced bearer token
    // is the defence there, so it is off. mcpStreamableHttp also installs
    // HttpRequestLifecycle(cancelCallOnClose) on its route, so a dropped
    // connection ends its call (a GET stream, or a POST waiting for its answer).
    mcpStreamableHttp(
        path = MCP_PATH,
        enableDnsRebindingProtection = localhostOnly,
        sessionIdleTimeout = MCP_SESSION_IDLE_TIMEOUT,
    ) { mcpServer }
    // Clients still configured for the SSE transport (served at / up to v1.38.0, dropped when
    // the app moved to Streamable HTTP; the SDK only deprecated it) open GET /.
    // Tell them where the server went instead of a bare 404 (behind installMcpAuth like every route).
    routing {
        get("/") { call.respondText(SSE_REMOVED_MESSAGE, status = HttpStatusCode.Gone) }
    }
}
