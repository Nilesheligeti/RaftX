package com.raftx.gateway;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Small public reverse proxy for a single-container RaftX deployment.
 *
 * The three RaftDB nodes bind to internal ports 8081, 8082 and 8083. This
 * gateway listens on the platform's single public port ($PORT) and exposes:
 *
 *   GET  /healthz
 *   GET  /nodes/{1|2|3}/health
 *   GET  /nodes/{1|2|3}/status
 *   GET|PUT|DELETE /nodes/{1|2|3}/kv/{key}
 *   POST /nodes/{1|2|3}/bank/{create-account|deposit|withdraw|transfer}
 *   GET  /nodes/{1|2|3}/bank/balance
 *   POST /nodes/{1|2|3}/cache/entries
 *   GET|PUT|DELETE /nodes/{1|2|3}/cache/entries/{key}
 *   POST /nodes/{1|2|3}/ecommerce/{products|stock/update|purchase}
 *   GET  /nodes/{1|2|3}/ecommerce/products/{productId}[/availability]
 *   POST /nodes/{1|2|3}/sessions
 *   GET|PUT|DELETE /nodes/{1|2|3}/sessions/{sessionId}
 *   POST /nodes/{1|2|3}/sessions/{sessionId}/expire
 *
 * When node lifecycle management is enabled (RAFTX_MANAGE_NODES=true), the
 * gateway also owns the three child node processes and exposes:
 *
 *   GET  /control/status
 *   POST /nodes/{1|2|3}/stop
 *   POST /nodes/{1|2|3}/restart
 *   POST /control/leader-failure
 *
 * Internal Raft RPCs under /raft/* are never exposed. The gateway also handles
 * CORS for the public console, applies a best-effort per-client rate limit and
 * caps request bodies. It uses only the JDK, so the container image does not
 * need Node.js or Python.
 */
public final class PublicGateway {

    private static final int[] DEFAULT_NODE_PORTS = {8081, 8082, 8083};
    private static final Set<String> GET_ONLY = Set.of("GET");
    private static final Set<String> POST_ONLY = Set.of("POST");
    private static final Set<String> GET_PUT_DELETE = Set.of("GET", "PUT", "DELETE");
    private static final Set<String> PROXY_METHODS = Set.of("GET", "POST", "PUT", "DELETE", "OPTIONS");
    private static final Set<String> BANK_POST_PATHS = Set.of(
            "/bank/create-account", "/bank/deposit", "/bank/withdraw", "/bank/transfer");
    private static final Set<String> ECOMMERCE_POST_PATHS = Set.of(
            "/ecommerce/products", "/ecommerce/stock/update", "/ecommerce/purchase");
    private static final Set<String> FORWARDED_RESPONSE_HEADERS = Set.of(
            "content-type", "cache-control", "retry-after");
    private static final Pattern NODE_PATH = Pattern.compile("^/nodes/([123])(/.*)?$");
    private static final Pattern NODE_CONTROL_PATH =
            Pattern.compile("^/nodes/([123])/(stop|restart)$");

    private final int[] nodePorts;
    private final int maxBodyBytes;
    private final long proxyTimeoutMs;
    private final OriginMatcher originMatcher;
    private final SlidingWindowLimiter rateLimiter;
    private final HttpClient httpClient;
    /** Null when RAFTX_MANAGE_NODES is not enabled. */
    private final NodeSupervisor supervisor;

    PublicGateway(int[] nodePorts, int maxBodyBytes, long proxyTimeoutMs,
                  OriginMatcher originMatcher, SlidingWindowLimiter rateLimiter,
                  NodeSupervisor supervisor) {
        this.nodePorts = nodePorts;
        this.maxBodyBytes = maxBodyBytes;
        this.proxyTimeoutMs = proxyTimeoutMs;
        this.originMatcher = originMatcher;
        this.rateLimiter = rateLimiter;
        this.supervisor = supervisor;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public static void main(String[] args) throws Exception {
        int port = envInt("PORT", 10000, 1, 65535);
        int[] nodePorts = parseNodePorts(env("RAFTX_NODE_PORTS", "8081,8082,8083"));
        int maxBodyBytes = envInt("RAFTX_MAX_BODY_BYTES", 65_536, 1, 1_048_576);
        int rateLimitPer10s = envInt("RAFTX_RATE_LIMIT_PER_10S", 600, 1, 100_000);
        long proxyTimeoutMs = envInt("RAFTX_GATEWAY_TIMEOUT_MS", 8_000, 500, 60_000);
        String origins = env("CORS_ALLOWED_ORIGINS",
                "http://localhost:*,http://127.0.0.1:*");
        NodeSupervisor supervisor = createSupervisor(nodePorts);

        PublicGateway gateway = new PublicGateway(
                nodePorts,
                maxBodyBytes,
                proxyTimeoutMs,
                new OriginMatcher(origins),
                new SlidingWindowLimiter(rateLimitPer10s, 10_000L),
                supervisor);

        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/", gateway::handle);
        ExecutorService executor = Executors.newFixedThreadPool(32);
        server.setExecutor(executor);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            executor.shutdownNow();
            if (supervisor != null) {
                supervisor.close();
            }
        }));
        server.start();
        log("RaftX public gateway listening on 0.0.0.0:" + port
                + " -> nodes " + Arrays.toString(nodePorts));
        if (supervisor != null) {
            supervisor.launchAll();
        } else {
            log("Node lifecycle management disabled (set RAFTX_MANAGE_NODES=true to manage child nodes)");
        }
    }

    private static NodeSupervisor createSupervisor(int[] nodePorts) throws IOException {
        String manage = env("RAFTX_MANAGE_NODES", "false").toLowerCase(Locale.ROOT);
        if (!Set.of("true", "1", "yes", "on").contains(manage)) {
            return null;
        }
        Path jar = Path.of(env("RAFT_JAR", "backend/target/raftdb-0.1.0.jar"))
                .toAbsolutePath()
                .normalize();
        if (!Files.isRegularFile(jar)) {
            throw new IllegalArgumentException("RAFT_JAR does not point to an existing file: " + jar);
        }
        Path dataRoot = Path.of(env("RAFT_DATA_DIR", "data")).toAbsolutePath().normalize();
        Path logRoot = Path.of(env("RAFT_LOG_DIR", "logs")).toAbsolutePath().normalize();
        String defaultPeers = buildPeers(nodePorts);
        String peers = env("RAFTX_NODE_PEERS", defaultPeers);
        List<String> nodeJvmArgs = splitArguments(env("NODE_JAVA_OPTS", ""));
        long startTimeoutMs = envLong("RAFTX_NODE_START_TIMEOUT_MS", 20_000, 1_000, 120_000);
        long stopTimeoutMs = envLong("RAFTX_NODE_STOP_TIMEOUT_MS", 5_000, 500, 60_000);
        NodeSupervisor supervisor = new NodeSupervisor(
                nodePorts,
                jar,
                dataRoot,
                logRoot,
                peers,
                nodeJvmArgs,
                startTimeoutMs,
                stopTimeoutMs);
        log("Node lifecycle management enabled (jar " + jar + ", data " + dataRoot
                + ", logs " + logRoot + ")");
        return supervisor;
    }

    private static String buildPeers(int[] nodePorts) {
        StringBuilder peers = new StringBuilder();
        for (int index = 0; index < nodePorts.length; index++) {
            if (index > 0) {
                peers.append(',');
            }
            peers.append(index + 1).append("@localhost:").append(nodePorts[index]);
        }
        return peers.toString();
    }

    private static List<String> splitArguments(String raw) {
        List<String> result = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return result;
        }
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        char quoteChar = 0;
        for (int index = 0; index < raw.length(); index++) {
            char ch = raw.charAt(index);
            if (quoted) {
                if (ch == quoteChar) {
                    quoted = false;
                } else {
                    current.append(ch);
                }
            } else if (ch == '"' || ch == '\'') {
                quoted = true;
                quoteChar = ch;
            } else if (Character.isWhitespace(ch)) {
                if (current.length() > 0) {
                    result.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(ch);
            }
        }
        if (current.length() > 0) {
            result.add(current.toString());
        }
        return result;
    }

    private void handle(HttpExchange exchange) throws IOException {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        boolean originAllowed = originMatcher.allows(origin);
        boolean sendCors = origin != null && !origin.isEmpty() && originAllowed;
        try {
            if (!originAllowed) {
                sendJson(exchange, 403, "{\"error\":\"Origin is not allowed\"}", null, false);
                return;
            }

            String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
            String rawPath = exchange.getRequestURI().getRawPath();
            if (rawPath == null || rawPath.isEmpty()) {
                rawPath = "/";
            }

            if ("/healthz".equals(rawPath)) {
                if (!"GET".equals(method) && !"HEAD".equals(method)) {
                    exchange.getResponseHeaders().set("Allow", "GET, HEAD");
                    sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}",
                            sendCors ? origin : null, sendCors);
                    return;
                }
                sendJson(exchange, 200,
                        "{\"status\":\"UP\",\"service\":\"raftx-gateway\"}",
                        sendCors ? origin : null, sendCors);
                return;
            }

            ControlRoute controlRoute = ControlRoute.match(rawPath);
            if (controlRoute != null) {
                if ("OPTIONS".equals(method)) {
                    handlePreflight(exchange, origin, sendCors);
                    return;
                }
                if (!rateLimiter.allow(clientKey(exchange), System.currentTimeMillis())) {
                    exchange.getResponseHeaders().set("Retry-After", "10");
                    sendJson(exchange, 429,
                            "{\"error\":\"Rate limit exceeded. Try again in a few seconds.\"}",
                            sendCors ? origin : null, sendCors);
                    return;
                }
                handleControl(exchange, controlRoute, method,
                        sendCors ? origin : null, sendCors);
                return;
            }

            Route route = Route.parse(rawPath, nodePorts);
            if (route == null) {
                sendJson(exchange, 404, "{\"error\":\"Not found\"}",
                        sendCors ? origin : null, sendCors);
                return;
            }
            if (!route.isPublicPath()) {
                sendJson(exchange, 403,
                        "{\"error\":\"This endpoint is not exposed by the public gateway\"}",
                        sendCors ? origin : null, sendCors);
                return;
            }

            if ("OPTIONS".equals(method)) {
                handlePreflight(exchange, origin, sendCors);
                return;
            }
            if (!route.allowsMethod(method)) {
                exchange.getResponseHeaders().set("Allow", route.allowHeader());
                sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}",
                        sendCors ? origin : null, sendCors);
                return;
            }

            if (!rateLimiter.allow(clientKey(exchange), System.currentTimeMillis())) {
                exchange.getResponseHeaders().set("Retry-After", "10");
                sendJson(exchange, 429,
                        "{\"error\":\"Rate limit exceeded. Try again in a few seconds.\"}",
                        sendCors ? origin : null, sendCors);
                return;
            }

            byte[] body = readBody(exchange, method);
            if (body == null) {
                sendJson(exchange, 413,
                        "{\"error\":\"Request body is too large\"}",
                        sendCors ? origin : null, sendCors);
                return;
            }

            proxy(exchange, route, method, body, sendCors ? origin : null, sendCors);
        } catch (Exception error) {
            log("Request failed: " + error);
            try {
                sendJson(exchange, 500, "{\"error\":\"Gateway error\"}",
                        sendCors ? origin : null, sendCors);
            } catch (IOException ignored) {
                // The connection may already be closed.
            }
        } finally {
            exchange.close();
        }
    }

    private void handlePreflight(HttpExchange exchange, String origin, boolean sendCors)
            throws IOException {
        Headers headers = exchange.getResponseHeaders();
        headers.set("Allow", "GET, POST, PUT, DELETE, OPTIONS");
        headers.set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
        String requestedHeaders = exchange.getRequestHeaders()
                .getFirst("Access-Control-Request-Headers");
        headers.set("Access-Control-Allow-Headers",
                requestedHeaders != null && !requestedHeaders.isBlank()
                        ? requestedHeaders
                        : "Content-Type, Accept, Cache-Control");
        headers.set("Access-Control-Max-Age", "600");
        if (sendCors) {
            headers.set("Access-Control-Allow-Origin", origin);
            headers.set("Vary", "Origin, Access-Control-Request-Method, Access-Control-Request-Headers");
        }
        exchange.sendResponseHeaders(204, -1);
    }

    private void handleControl(HttpExchange exchange, ControlRoute route, String method,
                               String corsOrigin, boolean sendCors) throws IOException {
        String allowed = route.method();
        if (!allowed.equals(method)) {
            exchange.getResponseHeaders().set("Allow", allowed + ", OPTIONS");
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}", corsOrigin, sendCors);
            return;
        }
        if (route.kind == ControlRoute.Kind.STATUS) {
            if (supervisor == null) {
                sendJson(exchange, 200,
                        "{\"enabled\":false,\"busy\":false,\"activeOperation\":null,"
                                + "\"nodes\":[],\"message\":\"Node lifecycle control is not "
                                + "enabled on this gateway. Start it with RAFTX_MANAGE_NODES=true "
                                + "or run scripts/start-supervised-cluster.sh.\"}",
                        corsOrigin, sendCors);
                return;
            }
            sendJson(exchange, 200, serializeSnapshot(supervisor.snapshot()), corsOrigin, sendCors);
            return;
        }
        if (supervisor == null) {
            sendJson(exchange, 503,
                    errorJson("Node lifecycle control is not enabled on this gateway."),
                    corsOrigin, sendCors);
            return;
        }

        try {
            NodeSupervisor.ActionResult result;
            if (route.kind == ControlRoute.Kind.STOP) {
                result = supervisor.stopNode(route.nodeId);
            } else if (route.kind == ControlRoute.Kind.RESTART) {
                result = supervisor.restartNode(route.nodeId);
            } else {
                result = supervisor.failLeader();
            }
            sendJson(exchange, 200, serializeActionResult(result), corsOrigin, sendCors);
        } catch (NodeSupervisor.ControlException error) {
            sendJson(exchange, error.status(), errorJson(error.getMessage()),
                    corsOrigin, sendCors);
        } catch (RuntimeException error) {
            log("Control action failed: " + error);
            sendJson(exchange, 500, errorJson("Node lifecycle operation failed"),
                    corsOrigin, sendCors);
        }
    }

    private static String serializeSnapshot(NodeSupervisor.Snapshot snapshot) {
        StringBuilder json = new StringBuilder();
        json.append("{\"enabled\":true,\"busy\":").append(snapshot.busy());
        json.append(",\"activeOperation\":");
        if (snapshot.activeOperation() == null) {
            json.append("null");
        } else {
            json.append('"').append(jsonEscape(snapshot.activeOperation())).append('"');
        }
        json.append(",\"nodes\":[");
        boolean first = true;
        for (NodeSupervisor.NodeSnapshot node : snapshot.nodes()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"nodeId\":").append(node.nodeId())
                    .append(",\"port\":").append(node.port())
                    .append(",\"state\":\"").append(node.state().name()).append("\"}");
        }
        json.append("]}");
        return json.toString();
    }

    private static String serializeActionResult(NodeSupervisor.ActionResult result) {
        StringBuilder json = new StringBuilder();
        json.append("{\"ok\":true,\"action\":\"").append(jsonEscape(result.action()))
                .append("\",\"nodeId\":").append(result.nodeId())
                .append(",\"state\":\"").append(result.state().name())
                .append("\",\"message\":\"").append(jsonEscape(result.message())).append("\"");
        if (result.leaderId() != null) {
            json.append(",\"leaderId\":").append(result.leaderId());
        }
        if (result.term() != null) {
            json.append(",\"term\":").append(result.term());
        }
        json.append('}');
        return json.toString();
    }

    private static String errorJson(String message) {
        return "{\"error\":\"" + jsonEscape(message) + "\"}";
    }

    private static String jsonEscape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder escaped = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            switch (ch) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) ch));
                    } else {
                        escaped.append(ch);
                    }
                }
            }
        }
        return escaped.toString();
    }

    /**
     * Read the request body up to the configured limit.
     * Returns null when the body is larger than the limit.
     */
    private byte[] readBody(HttpExchange exchange, String method) throws IOException {
        if (!"PUT".equals(method) && !"POST".equals(method) && !"PATCH".equals(method)) {
            return new byte[0];
        }
        String contentLength = exchange.getRequestHeaders().getFirst("Content-Length");
        if (contentLength != null) {
            try {
                if (Long.parseLong(contentLength) > maxBodyBytes) {
                    return null;
                }
            } catch (NumberFormatException ignored) {
                // Chunked or malformed length: enforce the limit while reading below.
            }
        }
        try (InputStream input = exchange.getRequestBody()) {
            byte[] bytes = input.readNBytes(maxBodyBytes + 1);
            return bytes.length > maxBodyBytes ? null : bytes;
        }
    }

    private void proxy(HttpExchange exchange, Route route, String method, byte[] body,
                       String corsOrigin, boolean sendCors) throws IOException {
        String rawQuery = exchange.getRequestURI().getRawQuery();
        String target = "http://127.0.0.1:" + route.nodePort + route.backendPath
                + (rawQuery == null || rawQuery.isEmpty() ? "" : "?" + rawQuery);

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(target))
                .timeout(Duration.ofMillis(proxyTimeoutMs));
        if ("GET".equals(method)) {
            builder.GET();
        } else if ("DELETE".equals(method)) {
            builder.DELETE();
        } else if ("PUT".equals(method)) {
            builder.PUT(HttpRequest.BodyPublishers.ofByteArray(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        }
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType != null && !contentType.isBlank()) {
            builder.header("Content-Type", contentType);
        }
        builder.header("Accept", "application/json");

        HttpResponse<byte[]> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            sendUnavailable(exchange, route, corsOrigin, sendCors, "Request was interrupted");
            return;
        } catch (IOException error) {
            sendUnavailable(exchange, route, corsOrigin, sendCors,
                    "Node " + route.nodeId + " is starting or unavailable");
            return;
        }

        Headers responseHeaders = exchange.getResponseHeaders();
        response.headers().map().forEach((name, values) -> {
            if (FORWARDED_RESPONSE_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                responseHeaders.remove(name);
                for (String value : values) {
                    responseHeaders.add(name, value);
                }
            }
        });
        if (sendCors) {
            responseHeaders.set("Access-Control-Allow-Origin", corsOrigin);
            responseHeaders.set("Vary", "Origin");
        }
        if (responseHeaders.getFirst("Content-Type") == null) {
            responseHeaders.set("Content-Type", "application/json; charset=utf-8");
        }

        byte[] responseBody = response.body() == null ? new byte[0] : response.body();
        exchange.sendResponseHeaders(response.statusCode(),
                responseBody.length == 0 ? -1 : responseBody.length);
        if (responseBody.length > 0) {
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(responseBody);
            }
        }
    }

    private static void sendUnavailable(HttpExchange exchange, Route route,
                                        String corsOrigin, boolean sendCors,
                                        String message) throws IOException {
        String json = "{\"error\":\"" + message.replace("\"", "\\\"")
                + "\",\"nodeId\":" + route.nodeId + "}";
        sendJson(exchange, 503, json, corsOrigin, sendCors);
    }

    private static void sendJson(HttpExchange exchange, int status, String json,
                                 String corsOrigin, boolean sendCors) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "application/json; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        if (sendCors) {
            headers.set("Access-Control-Allow-Origin", corsOrigin);
            headers.set("Vary", "Origin");
        }
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        }
    }

    private static String clientKey(HttpExchange exchange) {
        String forwardedFor = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            return forwardedFor.split(",")[0].trim();
        }
        return exchange.getRemoteAddress().getAddress().getHostAddress();
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static int envInt(String name, int fallback, int min, int max) {
        long value = envLong(name, fallback, min, max);
        return (int) value;
    }

    private static long envLong(String name, long fallback, long min, long max) {
        String raw = System.getenv(name);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            long value = Long.parseLong(raw.trim());
            if (value >= min && value <= max) {
                return value;
            }
        } catch (NumberFormatException ignored) {
            // Fall through to the warning below.
        }
        log("Ignoring invalid " + name + "=" + raw + "; using " + fallback);
        return fallback;
    }

    private static int[] parseNodePorts(String raw) {
        String[] parts = raw.split(",");
        List<Integer> ports = new ArrayList<>();
        for (String part : parts) {
            try {
                int port = Integer.parseInt(part.trim());
                if (port > 0 && port <= 65535) {
                    ports.add(port);
                }
            } catch (NumberFormatException ignored) {
                // Handled below.
            }
        }
        if (ports.size() != 3) {
            log("RAFTX_NODE_PORTS must list 3 ports; using 8081,8082,8083");
            return DEFAULT_NODE_PORTS;
        }
        return new int[]{ports.get(0), ports.get(1), ports.get(2)};
    }

    private static void log(String message) {
        System.out.println(Instant.now() + " [gateway] " + message);
    }

    /** One control endpoint routed to the gateway's NodeSupervisor. */
    private static final class ControlRoute {
        enum Kind {
            STATUS,
            STOP,
            RESTART,
            FAIL_LEADER
        }

        final Kind kind;
        final int nodeId;

        private ControlRoute(Kind kind, int nodeId) {
            this.kind = kind;
            this.nodeId = nodeId;
        }

        static ControlRoute match(String rawPath) {
            if ("/control/status".equals(rawPath)) {
                return new ControlRoute(Kind.STATUS, 0);
            }
            if ("/control/leader-failure".equals(rawPath)) {
                return new ControlRoute(Kind.FAIL_LEADER, 0);
            }
            Matcher matcher = NODE_CONTROL_PATH.matcher(rawPath);
            if (matcher.matches()) {
                int nodeId = Integer.parseInt(matcher.group(1));
                Kind kind = "stop".equals(matcher.group(2)) ? Kind.STOP : Kind.RESTART;
                return new ControlRoute(kind, nodeId);
            }
            return null;
        }

        String method() {
            return kind == Kind.STATUS ? "GET" : "POST";
        }
    }

    /** One public /nodes/{id}/... URL mapped to one internal node port. */
    private record Route(int nodeId, int nodePort, String backendPath,
                         Set<String> allowedMethods, boolean publicPath) {
        static Route parse(String rawPath, int[] nodePorts) {
            Matcher matcher = NODE_PATH.matcher(rawPath);
            if (!matcher.matches()) {
                return null;
            }
            int nodeId = Integer.parseInt(matcher.group(1));
            String rest = matcher.group(2);
            if (rest == null || rest.isEmpty()) {
                rest = "/";
            }
            Set<String> methods = resolveAllowedMethods(rest);
            boolean allowed = methods != null;
            return new Route(nodeId, nodePorts[nodeId - 1], allowed ? rest : null,
                    allowed ? methods : Set.of(), allowed);
        }

        boolean isPublicPath() {
            return publicPath;
        }

        boolean allowsMethod(String method) {
            return PROXY_METHODS.contains(method) && allowedMethods.contains(method);
        }

        String allowHeader() {
            List<String> list = new ArrayList<>();
            for (String candidate : List.of("GET", "POST", "PUT", "DELETE")) {
                if (allowedMethods.contains(candidate)) {
                    list.add(candidate);
                }
            }
            list.add("OPTIONS");
            return String.join(", ", list);
        }

        private static Set<String> resolveAllowedMethods(String rest) {
            if ("/status".equals(rest) || "/health".equals(rest) || "/bank/balance".equals(rest)) {
                return GET_ONLY;
            }
            if (rest.startsWith("/kv/") && isValidKeySegment(rest.substring(4))) {
                return GET_PUT_DELETE;
            }
            if (BANK_POST_PATHS.contains(rest) || ECOMMERCE_POST_PATHS.contains(rest)) {
                return POST_ONLY;
            }
            if ("/cache/entries".equals(rest) || "/sessions".equals(rest)) {
                return POST_ONLY;
            }
            if (rest.startsWith("/cache/entries/")
                    && isValidKeySegment(rest.substring("/cache/entries/".length()))) {
                return GET_PUT_DELETE;
            }
            if (rest.startsWith("/ecommerce/products/")) {
                String tail = rest.substring("/ecommerce/products/".length());
                if (isValidKeySegment(tail)) {
                    return GET_ONLY;
                }
                if (tail.endsWith("/availability")) {
                    String productId = tail.substring(0, tail.length() - "/availability".length());
                    if (isValidKeySegment(productId)) {
                        return GET_ONLY;
                    }
                }
                return null;
            }
            if (rest.startsWith("/sessions/")) {
                String tail = rest.substring("/sessions/".length());
                if (isValidKeySegment(tail)) {
                    return GET_PUT_DELETE;
                }
                if (tail.endsWith("/expire")) {
                    String sessionId = tail.substring(0, tail.length() - "/expire".length());
                    if (isValidKeySegment(sessionId)) {
                        return POST_ONLY;
                    }
                }
                return null;
            }
            return null;
        }

        /**
         * A public path parameter must be exactly one path segment. Reject dot
         * segments and encoded slash/backslash sequences so the proxied path
         * cannot be normalized into a different backend route such as /raft/*.
         */
        private static boolean isValidKeySegment(String key) {
            if (key.isEmpty() || ".".equals(key) || "..".equals(key)) {
                return false;
            }
            String lower = key.toLowerCase(Locale.ROOT);
            return key.indexOf('/') < 0
                    && key.indexOf('\\') < 0
                    && !lower.contains("%2f")
                    && !lower.contains("%5c")
                    && !lower.contains("%2e");
        }
    }

    /** Matches Origin values against comma-separated wildcard patterns. */
    private static final class OriginMatcher {
        private final List<Pattern> patterns = new ArrayList<>();

        OriginMatcher(String rawPatterns) {
            for (String rawPattern : rawPatterns.split(",")) {
                String pattern = rawPattern.trim();
                if (!pattern.isEmpty()) {
                    patterns.add(globToRegex(pattern));
                }
            }
        }

        boolean allows(String origin) {
            if (origin == null || origin.isEmpty()) {
                // curl and other non-browser clients do not send Origin.
                return true;
            }
            for (Pattern pattern : patterns) {
                if (pattern.matcher(origin).matches()) {
                    return true;
                }
            }
            return false;
        }

        private static Pattern globToRegex(String glob) {
            StringBuilder regex = new StringBuilder("^");
            int start = 0;
            int star;
            while ((star = glob.indexOf('*', start)) >= 0) {
                if (star > start) {
                    regex.append(Pattern.quote(glob.substring(start, star)));
                }
                regex.append(".*");
                start = star + 1;
            }
            if (start < glob.length()) {
                regex.append(Pattern.quote(glob.substring(start)));
            }
            regex.append("$");
            return Pattern.compile(regex.toString());
        }
    }

    /** Best-effort per-client sliding-window request limiter. */
    private static final class SlidingWindowLimiter {
        private final int limit;
        private final long windowMs;
        private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();
        private final AtomicLong requestCount = new AtomicLong();

        SlidingWindowLimiter(int limit, long windowMs) {
            this.limit = limit;
            this.windowMs = windowMs;
        }

        boolean allow(String key, long now) {
            Deque<Long> timestamps = hits.computeIfAbsent(key, ignored -> new ArrayDeque<>());
            boolean allowed;
            synchronized (timestamps) {
                long cutoff = now - windowMs;
                while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                    timestamps.removeFirst();
                }
                if (timestamps.size() >= limit) {
                    allowed = false;
                } else {
                    timestamps.addLast(now);
                    allowed = true;
                }
            }
            if (requestCount.incrementAndGet() % 1_000 == 0) {
                cleanup(now);
            }
            return allowed;
        }

        private void cleanup(long now) {
            long cutoff = now - windowMs * 2;
            hits.entrySet().removeIf(entry -> {
                Deque<Long> timestamps = entry.getValue();
                synchronized (timestamps) {
                    return timestamps.isEmpty()
                            || (timestamps.peekLast() != null && timestamps.peekLast() < cutoff);
                }
            });
        }
    }
}
