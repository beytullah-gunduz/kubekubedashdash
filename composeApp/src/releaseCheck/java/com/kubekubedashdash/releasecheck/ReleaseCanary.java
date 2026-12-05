package com.kubekubedashdash.releasecheck;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.status.Status;
import com.kubekubedashdash.logging.AppLogEntry;
import com.kubekubedashdash.logging.AppLogStore;
import com.kubekubedashdash.logging.InMemoryAppender;
import com.kubekubedashdash.mcp.McpServerManager;
import com.kubekubedashdash.services.metricshistory.GmpMetricsSource;
import com.kubekubedashdash.services.metricshistory.GmpTarget;
import com.kubekubedashdash.services.metricshistory.PrometheusHttp;
import com.kubekubedashdash.services.metricshistory.ReleaseCheckSupport;
import com.kubekubedashdash.ui.yamledit.KkddYamlTokenMaker;
import com.kubekubedashdash.util.CrdJsonPath;
import com.kubekubedashdash.util.MockClusterHandle;
import com.kubekubedashdash.util.MockClusterProvider;
import com.kubekubedashdash.util.SecretYamlMasking;
import com.kubekubedashdash.yamledit.DiffOp;
import com.kubekubedashdash.yamledit.EditorYaml;
import com.kubekubedashdash.yamledit.LineDiff;
import com.kubekubedashdash.yamledit.MaskTokenGuard;
import com.kubekubedashdash.yamledit.YamlParse;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.swing.text.Segment;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenTypes;
import org.slf4j.LoggerFactory;

/**
 * Headless smoke test of the ProGuard-shrunk release jars, run by the
 * {@code releaseCanary} and {@code releaseCanaryLimitedModules} Gradle tasks with those
 * jars FIRST on the classpath. Each check drives a code path that a shrinker can break
 * while every unit test (which runs unshrunk) stays green: logging configuration loaded
 * by class name, reflective JSONPath and enum lookups, the YAML editor's dump/parse
 * engine and its RSyntaxTextArea highlighter, the demo cluster's mock server
 * (signed BouncyCastle jars) with its fake Prometheus, and the MCP server's Ktor/Streamable HTTP stack (where a dropped
 * direct interface made the first coroutine Job fail verification).
 *
 * <p>Prints PASS/FAIL per check and exits with the number of failures. Never prints log
 * contents. Refuses to start unless every state location points into a scratch sandbox,
 * so it can never read or write the developer's kubeconfig, preferences or logs.
 */
public final class ReleaseCanary {
    private static final long WATCHDOG_MINUTES = 3;
    private static final String LOGGER = "com.kubekubedashdash.releasecheck";

    private static int failures;
    private static volatile String running = "startup";

    private ReleaseCanary() {
    }

    private interface Check {
        void run() throws Exception;
    }

    private static void check(String name, Check body) {
        running = name;
        try {
            body.run();
            System.out.println("PASS " + name);
        } catch (Throwable t) {
            failures++;
            // A leading line break: a broken log pattern can leave the console mid-line.
            System.out.println(System.lineSeparator() + "FAIL " + name + ": " + t);
            t.printStackTrace(System.out);
        }
    }

    private static void require(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        requireSandbox();
        startWatchdog();

        check("slf4j-bound-to-logback", () -> {
            String factory = LoggerFactory.getILoggerFactory().getClass().getName();
            require(factory.equals("ch.qos.logback.classic.LoggerContext"), "ILoggerFactory is " + factory);
        });

        check("in-memory-appender", () -> {
            InMemoryAppender appender = InMemoryAppender.Companion.getInstance();
            require(appender != null, "logback.xml created no InMemoryAppender");
            require(appender.isStarted(), "InMemoryAppender is not started");
            String marker = "canary-in-memory-" + System.nanoTime();
            LoggerFactory.getLogger(LOGGER).info(marker);
            boolean received = false;
            for (AppLogEntry entry : AppLogStore.INSTANCE.getEntries().getValue()) {
                received |= entry.getMessage().contains(marker);
            }
            require(received, "the log drawer's store did not receive the canary entry");
        });

        check("crd-jsonpath", () -> {
            String json = "{\"apiVersion\":\"example.com/v1\",\"kind\":\"Widget\","
                + "\"metadata\":{\"name\":\"w1\",\"namespace\":\"default\"},"
                + "\"spec\":{\"replicas\":3},"
                + "\"status\":{\"phase\":\"Running\",\"conditions\":["
                + "{\"type\":\"Ready\",\"status\":\"True\"},{\"type\":\"Synced\",\"status\":\"False\"}]}}";
            GenericKubernetesResource resource = Serialization.unmarshal(json, GenericKubernetesResource.class);
            Instant now = Instant.now();
            CrdJsonPath path = CrdJsonPath.INSTANCE;
            String phase = path.evaluate(resource, ".status.phase", "string", now);
            require(phase.equals("Running"), "phase=" + phase);
            String ready = path.evaluate(resource, ".status.conditions[?(@.type==\"Ready\")].status", "string", now);
            require(ready.equals("True"), "ready=" + ready);
            String replicas = path.evaluate(resource, ".spec.replicas", "integer", now);
            require(replicas.equals("3"), "replicas=" + replicas);
            String missing = path.evaluate(resource, ".status.nope", "string", now);
            require(missing.equals("<none>"), "missing=" + missing);
        });

        check("yaml-edit-engine", () -> {
            // The editor's YAML dump and parse (snakeyaml-engine, reflective in places), its mask-token
            // guard and its line diff: a shrinker that strips any of them leaves every unit test green.
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("name", "demo-cm");
            source.put("script", "line one\nline two\nline three\n");
            source.put("count", 3);
            source.put("flag", true);
            String yaml = EditorYaml.INSTANCE.dump(source);
            require(yaml.contains("|"), "a multi-line string is not dumped as a literal block");
            YamlParse parsed = EditorYaml.INSTANCE.parseSingle(yaml);
            require(parsed instanceof YamlParse.Ok, "the dump does not parse back: " + parsed);
            Object value = ((YamlParse.Ok) parsed).getValue();
            require(source.equals(value), "the dump did not round-trip: " + value);

            String token = MaskTokenGuard.INSTANCE.firstToken("x: " + SecretYamlMasking.PLACEHOLDER);
            require(token != null, "the guard missed a mask token");
            require(MaskTokenGuard.INSTANCE.firstToken("x: plain") == null, "the guard flagged plain text");

            List<DiffOp> ops = LineDiff.INSTANCE.diff(List.of("a", "b"), List.of("a", "c"), 4000);
            long deletes = ops.stream().filter(op -> op instanceof DiffOp.Delete).count();
            long inserts = ops.stream().filter(op -> op instanceof DiffOp.Insert).count();
            require(deletes == 1 && inserts == 1, "the diff of a one-line change was " + ops);
        });

        check("jediterm", () -> {
            ClassLoader loader = ReleaseCanary.class.getClassLoader();
            for (String name : new String[] {
                "com.jediterm.terminal.ui.JediTermWidget", "com.jediterm.terminal.TtyConnector",
                "com.jediterm.terminal.ui.settings.DefaultSettingsProvider",
                "com.kubekubedashdash.terminal.KubectlExecTtyConnector",
            }) {
                // Reflection links the class, which runs the bytecode verifier on it; loading
                // alone would not. None of these can be initialised headless.
                Class.forName(name, false, loader).getDeclaredMethods();
            }
            // Initialised, not just loaded: TextStyle.<clinit> reads TextStyle$Option's enum
            // constants reflectively, which fails if the shrinker strips values()/$VALUES.
            Class.forName("com.jediterm.terminal.TextStyle", true, loader);
        });

        check("rsyntaxtextarea", () -> {
            ClassLoader loader = ReleaseCanary.class.getClassLoader();
            for (String name : new String[] {
                "org.fife.ui.rsyntaxtextarea.RSyntaxTextArea", "org.fife.ui.rtextarea.RTextScrollPane",
                "org.fife.ui.rsyntaxtextarea.RSyntaxDocument", "com.kubekubedashdash.ui.yamledit.KkddYamlTokenMaker",
            }) {
                // Linked, not initialised: reflection runs the verifier, and no component can be built headless.
                Class.forName(name, false, loader).getDeclaredMethods();
            }
            // The library's message bundle is a resource read by name when the first editor is built.
            require(loader.getResource("org/fife/ui/rsyntaxtextarea/RSyntaxTextArea.properties") != null,
                "the shrunk jars lack RSyntaxTextArea's message bundle");
            // The highlighter itself, with no component: `key` is a key, so the first token is a RESERVED_WORD.
            char[] line = "key: \"v\"".toCharArray();
            Token first = new KkddYamlTokenMaker().getTokenList(new Segment(line, 0, line.length), TokenTypes.NULL, 0);
            require(first != null && first.getType() == TokenTypes.RESERVED_WORD,
                "the first token of a key line has type " + (first == null ? "null" : first.getType()));
        });

        check("demo-cluster", () -> {
            MockClusterHandle handle = MockClusterProvider.INSTANCE.acquire("canary");
            try {
                int pods = handle.getClient().pods().inAnyNamespace().list().getItems().size();
                require(pods > 0, "the demo cluster listed " + pods + " pods");
                // The raw path the YAML editor reads and writes through.
                String configMap = handle.getClient().raw("/api/v1/namespaces/default/configmaps/app-config");
                require(configMap != null && configMap.contains("app-config"), "a raw GET of a demo ConfigMap returned " + configMap);
                // The demo's fake Prometheus, through detection and one CPU query: the derived HTTP client, the
                // mock server's Dispatcher subclass and the coroutine bridge all have to survive the shrinker.
                int points = ReleaseCheckSupport.demoCpuHistoryPoints(handle.getClient());
                require(points > 0, "the demo Prometheus answered " + points + " CPU points");
            } finally {
                handle.close();
            }
        });

        // java.net.http is only in the packaged runtime because of the jlink module list; this
        // builds the shared client under that list, on the shrunk jars.
        check("metrics-history-http", () -> {
            require(PrometheusHttp.Companion.getShared() != null, "the shared Prometheus HTTP client");
            GmpMetricsSource.Companion.forTarget(new GmpTarget("example-project", "us-central1", "example-cluster"));
        });

        check("mcp-http-session", ReleaseCanary::mcpSession);

        check("logback-file-and-fold", () -> {
            String home = System.getProperty("user.home");
            // Written through at once (immediateFlush), so app.log can be read while open. The
            // context is deliberately never stopped: a log event from a lingering thread after
            // stop() makes logback report a "No appenders" WARN, failing logback-status.
            LoggerFactory.getLogger(LOGGER).info("canary-fold " + home + "/x");
            Path log = Path.of(System.getProperty("LOG_DIR"), "app.log");
            require(Files.exists(log), "app.log was not written");
            String text = Files.readString(log);
            require(!text.contains("PARSER_ERROR"), "app.log contains PARSER_ERROR (a pattern converter failed to load)");
            require(text.contains("canary-fold ~/x"), "the folded canary line is missing from app.log");
            require(!text.contains(home), "app.log contains the unfolded home path");
        });

        // Last, so it also sees anything the checks above made logback report.
        check("logback-status", () -> {
            LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
            List<String> problems = context.getStatusManager().getCopyOfStatusList().stream()
                .filter(status -> status.getEffectiveLevel() >= Status.WARN)
                .map(Object::toString)
                .toList();
            require(problems.isEmpty(), "logback reported " + problems);
        });

        System.out.println(failures == 0 ? "CANARY OK" : "CANARY FAILED (" + failures + " checks)");
        System.exit(failures);
    }

    /** Refuses to run unless the Gradle task's scratch sandbox is in place. */
    private static void requireSandbox() {
        String root = System.getProperty("kkdd.canary.sandbox");
        boolean ok = root != null && !root.isBlank();
        if (ok) {
            Path sandbox = Path.of(root).toAbsolutePath().normalize();
            ok = isKubeconfigInSandbox(System.getenv("KUBECONFIG"), sandbox);
            // The app reads the `kubeconfig` property before $KUBECONFIG; unset is fine.
            String kubeconfigProperty = System.getProperty("kubeconfig");
            ok &= kubeconfigProperty == null || isKubeconfigInSandbox(kubeconfigProperty, sandbox);
            for (String location : new String[] {
                System.getProperty("user.home"), System.getenv("HOME"), System.getProperty("java.io.tmpdir"),
                System.getProperty("LOG_DIR"), System.getProperty("kkdd.dataDir"),
            }) {
                ok &= location != null && isInSandbox(location, sandbox);
            }
        }
        if (!ok) {
            System.out.println("FAIL sandbox: run this through the releaseCanary Gradle task, which points "
                + "KUBECONFIG, HOME, user.home, java.io.tmpdir, LOG_DIR and kkdd.dataDir into a scratch sandbox");
            System.exit(1);
        }
    }

    /** One existing file inside the sandbox: the app splits a kubeconfig spec on the path separator. */
    private static boolean isKubeconfigInSandbox(String spec, Path sandbox) {
        return spec != null && !spec.contains(File.pathSeparator) && isInSandbox(spec, sandbox) && Files.isRegularFile(Path.of(spec));
    }

    private static boolean isInSandbox(String location, Path sandbox) {
        return Path.of(location).toAbsolutePath().normalize().startsWith(sandbox);
    }

    /** A hung check must fail the build, not stall it. */
    private static void startWatchdog() {
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(TimeUnit.MINUTES.toMillis(WATCHDOG_MINUTES));
            } catch (InterruptedException e) {
                return;
            }
            System.out.println("FAIL " + running + ": still running after " + WATCHDOG_MINUTES + " minutes");
            Runtime.getRuntime().halt(1);
        }, "canary-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /** One HTTP exchange's outcome; [sessionId] is the {@code Mcp-Session-Id} response header. */
    private record Reply(int status, String sessionId, String body) {}

    private static final String MCP_INIT = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
        + "\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
        + "\"clientInfo\":{\"name\":\"release-canary\",\"version\":\"0\"}}}";

    private static void mcpSession() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        McpServerManager manager = McpServerManager.INSTANCE;
        // Fresh preferences: localhost-only with a generated bearer token.
        manager.start(port);
        try {
            require(manager.isRunning(), "the MCP server did not start");
            String token = manager.getBearerToken();
            require(token != null, "the MCP server generated no bearer token");
            URI endpoint = URI.create("http://127.0.0.1:" + port + "/mcp");

            // HttpURLConnection, not java.net.http: the canary must need no module the
            // app's jlink runtime could legitimately drop.
            Reply anonymous = exchange("POST", endpoint, null, null, MCP_INIT);
            require(anonymous.status() == 401, "a request without the token got " + anonymous.status());

            Reply init = exchange("POST", endpoint, token, null, MCP_INIT);
            require(init.status() == 200, "initialize answered " + init.status());
            String session = init.sessionId();
            require(session != null, "initialize answered without an Mcp-Session-Id header");
            require(init.body().contains("serverInfo"), "the initialize result has no serverInfo");

            Reply initialized = exchange("POST", endpoint, token, session, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            require(initialized.status() == 202, "notifications/initialized answered " + initialized.status());

            Reply list = exchange("POST", endpoint, token, session, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
            require(list.status() == 200, "tools/list answered " + list.status());
            for (String tool : new String[] {"get_resource_yaml", "get_pod_logs", "list_resources", "list_clusters"}) {
                require(list.body().contains("\"" + tool + "\""), "tools/list lacks " + tool);
            }

            Reply call = exchange("POST", endpoint, token, session, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{"
                + "\"name\":\"list_clusters\",\"arguments\":{}}}");
            require(call.status() == 200, "tools/call answered " + call.status());
            // The tool's JSON payload travels as an escaped string inside the JSON-RPC result.
            require(call.body().contains("\\\"clusters\\\":[") && !call.body().contains("\"isError\":true"),
                "list_clusters returned no cluster list");

            // The optional server-to-client stream (Ktor's SSE plugin, kept by ProGuard rules):
            // only the status line and headers are read, then the connection is dropped.
            String streamType = openStream(endpoint, token, session);
            require(streamType != null && streamType.startsWith("text/event-stream"),
                "GET /mcp opened no event stream (Content-Type " + streamType + ")");

            // The old SSE entry point answers with where the server went.
            Reply old = exchange("GET", URI.create("http://127.0.0.1:" + port + "/"), token, null, null);
            require(old.status() == 410, "GET / answered " + old.status() + " instead of 410");

            Reply end = exchange("DELETE", endpoint, token, session, null);
            require(end.status() / 100 == 2, "DELETE answered " + end.status());

            // A second session, left open: stop() has to close a live session on the shrunk jars.
            Reply second = exchange("POST", endpoint, token, null, MCP_INIT);
            require(second.status() == 200 && second.sessionId() != null, "the second initialize answered " + second.status());
        } finally {
            manager.stop();
        }
        require(!manager.isRunning(), "the MCP server is still running after stop()");
    }

    /** Opens {@code GET /mcp}'s event stream and returns its Content-Type once the headers arrive. */
    private static String openStream(URI endpoint, String token, String sessionId) throws IOException {
        HttpURLConnection connection = send("GET", endpoint, token, sessionId, null, "text/event-stream");
        try {
            int status = connection.getResponseCode();
            require(status == 200, "GET /mcp answered " + status);
            return connection.getContentType();
        } finally {
            connection.disconnect();
        }
    }

    private static Reply exchange(String method, URI uri, String token, String sessionId, String body) throws IOException {
        HttpURLConnection connection = send(method, uri, token, sessionId, body, "application/json, text/event-stream");
        try {
            int status = connection.getResponseCode();
            String text = "";
            try (InputStream in = status < 400 ? connection.getInputStream() : connection.getErrorStream()) {
                if (in != null) text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            return new Reply(status, connection.getHeaderField("Mcp-Session-Id"), text);
        } finally {
            connection.disconnect();
        }
    }

    /** Sends one request with the MCP headers (bearer, session, protocol version) and returns the open connection. */
    private static HttpURLConnection send(String method, URI uri, String token, String sessionId, String body, String accept) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(10_000);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Accept", accept);
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        if (sessionId != null) {
            connection.setRequestProperty("Mcp-Session-Id", sessionId);
            connection.setRequestProperty("MCP-Protocol-Version", "2025-06-18");
        }
        if (body != null) {
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setDoOutput(true);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                connection.disconnect();
                throw e;
            }
        }
        return connection;
    }
}
