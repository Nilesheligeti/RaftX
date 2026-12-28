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
 *   GET  /nodes/{1|2|3}/status
 *   GET|PUT|DELETE /nodes/{1|2|3}/kv/{key}
 *
 * Internal Raft RPCs under /raft/* are never exposed. The gateway also handles
 * CORS for the public console, applies a best-effort per-client rate limit and
 * caps request bodies. It uses only the JDK, so the container image does not
 * need Node.js or Python.
 */
public final class PublicGateway {

    private static final int[] DEFAULT_NODE_PORTS = {8081, 8082, 8083};
    private static final Set<String> ALLOWED_METHODS = Set.of("GET", "PUT", "DELETE", "OPTIONS");
    private static final Set<String> FORWARDED_RESPONSE_HEADERS = Set.of(
            "content-type", "cache-control", "retry-after");
    private static final Pattern NODE_PATH = Pattern.compile("^/nodes/([123])(/.*)?$");

    private final int[] nodePorts;
    private final int maxBodyBytes;
    private final long proxyTimeoutMs;
    private final OriginMatcher originMatcher;
    private final SlidingWindowLimiter rateLimiter;
    private final HttpClient httpClient;

    PublicGateway(int[] nodePorts, int maxBodyBytes, long proxyTimeoutMs,
                  OriginMatcher originMatcher, SlidingWindowLimiter rateLimiter) {
        this.nodePorts = nodePorts;
        this.maxBodyBytes = maxBodyBytes;
        this.proxyTimeoutMs = proxyTimeoutMs;
        this.originMatcher = originMatcher;
        this.rateLimiter = rateLimiter;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public static void main(String[] args) throws Exception {
        int port = envInt("PORT", 10000, 1, 65535);
        int[] nodePorts = parseNodePorts(env("RAFTX_NODE_PORTS", "8081,8082,8083"));
        int maxBodyBytes = envInt("RAFTX_MAX_BODY_BYTES", 65_536, 1, 1_048_576);
        int rateLimitPer10s = envInt("RAFTX_RATE_LIMIT_PER_10S", 240, 1, 100_000);
        long proxyTimeoutMs = envInt("RAFTX_GATEWAY_TIMEOUT_MS", 8_000, 500, 60_000);
        String origins = env("CORS_ALLOWED_ORIGINS",
                "http://localhost:*,http://127.0.0.1:*,https://raft-x.vercel.app");

        PublicGateway gateway = new PublicGateway(
                nodePorts,
                maxBodyBytes,
                proxyTimeoutMs,
                new OriginMatcher(origins),
                new SlidingWindowLimiter(rateLimitPer10s, 10_000L));

        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/", gateway::handle);
        ExecutorService executor = Executors.newFixedThreadPool(32);
        server.setExecutor(executor);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            executor.shutdownNow();
        }));
        server.start();
        log("RaftX public gateway listening on 0.0.0.0:" + port
                + " -> nodes " + Arrays.toString(nodePorts));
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
            if (!ALLOWED_METHODS.contains(method)) {
                exchange.getResponseHeaders().set("Allow", "GET, PUT, DELETE, OPTIONS");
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
        headers.set("Allow", "GET, PUT, DELETE, OPTIONS");
        headers.set("Access-Control-Allow-Methods", "GET, PUT, DELETE, OPTIONS");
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
        String raw = System.getenv(name);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(raw.trim());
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

    /** One public /nodes/{id}/... URL mapped to one internal node port. */
    private record Route(int nodeId, int nodePort, String backendPath, boolean publicPath) {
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
            String backendPath = null;
            if ("/status".equals(rest)) {
                backendPath = "/status";
            } else if (rest.startsWith("/kv/") && isValidKeySegment(rest.substring(4))) {
                backendPath = rest;
            }
            return new Route(nodeId, nodePorts[nodeId - 1], backendPath, backendPath != null);
        }

        boolean isPublicPath() {
            return publicPath;
        }

        /**
         * A public KV key must be exactly one path segment. Reject dot segments
         * and encoded slash/backslash sequences so the proxied path cannot be
         * normalized into a different backend route such as /raft/*.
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
