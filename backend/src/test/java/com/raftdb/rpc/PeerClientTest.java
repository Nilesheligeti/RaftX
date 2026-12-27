package com.raftdb.rpc;

import com.raftdb.config.NodeProperties;
import com.raftdb.raft.Command;
import com.raftdb.raft.LogEntry;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests PeerClient against a real local HTTP server (JDK HttpServer).
 */
class PeerClientTest {

    private HttpServer server;
    private String address;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        address = "127.0.0.1:" + server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private static PeerClient clientWithTimeout(long timeoutMs) {
        NodeProperties properties = new NodeProperties();
        properties.getRaft().setRpcTimeoutMs(timeoutMs);
        return new PeerClient(properties);
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Test
    void requestVotePostsJsonAndParsesReply() throws IOException {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        server.createContext("/raft/request-vote", exchange -> {
            method.set(exchange.getRequestMethod());
            path.set(exchange.getRequestURI().getPath());
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(exchange, "{\"term\":4,\"voteGranted\":true}");
        });

        RequestVoteResponse response = clientWithTimeout(1000)
                .requestVote(address, new RequestVoteRequest(3, 2, 7, 1));

        assertEquals(new RequestVoteResponse(4, true), response);
        assertEquals("POST", method.get());
        assertEquals("/raft/request-vote", path.get());
        assertTrue(contentType.get().startsWith("application/json"), contentType.get());
        assertEquals("{\"term\":3,\"candidateId\":2,\"lastLogIndex\":7,\"lastLogTerm\":1}", body.get());
    }

    @Test
    void appendEntriesPostsJsonAndParsesRejection() throws IOException {
        AtomicReference<String> body = new AtomicReference<>();
        server.createContext("/raft/append-entries", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(exchange, "{\"term\":4,\"success\":false,\"conflictIndex\":5}");
        });
        AppendEntriesRequest request = new AppendEntriesRequest(
                4, 1, 6, 2,
                List.of(new LogEntry(7, 4, Command.put("a", "1"))),
                6);

        AppendEntriesResponse response = clientWithTimeout(1000).appendEntries(address, request);

        assertEquals(new AppendEntriesResponse(4, false, 5), response);
        String sent = body.get();
        assertTrue(sent.contains("\"leaderId\":1"), sent);
        assertTrue(sent.contains("\"prevLogIndex\":6"), sent);
        assertTrue(sent.contains("\"index\":7"), sent);
        assertTrue(sent.contains("\"type\":\"PUT\""), sent);
        assertTrue(sent.contains("\"key\":\"a\""), sent);
    }

    @Test
    void appendEntriesParsesSuccessfulHeartbeatReply() throws IOException {
        server.createContext("/raft/append-entries", exchange -> {
            exchange.getRequestBody().readAllBytes();
            reply(exchange, "{\"term\":2,\"success\":true,\"conflictIndex\":-1}");
        });

        AppendEntriesResponse response = clientWithTimeout(1000)
                .appendEntries(address, AppendEntriesRequest.heartbeat(2, 1, 5, 1, 5));

        assertEquals(new AppendEntriesResponse(2, true, -1), response);
    }

    @Test
    void installSnapshotPostsJsonAndParsesReply() throws IOException {
        AtomicReference<String> body = new AtomicReference<>();
        server.createContext("/raft/install-snapshot", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(exchange, "{\"term\":5,\"success\":true}");
        });
        InstallSnapshotRequest request = new InstallSnapshotRequest(5, 1, 10, 3, Map.of("a", "1"));

        InstallSnapshotResponse response = clientWithTimeout(1000).installSnapshot(address, request);

        assertEquals(new InstallSnapshotResponse(5, true), response);
        String sent = body.get();
        assertTrue(sent.contains("\"lastIncludedIndex\":10"), sent);
        assertTrue(sent.contains("\"lastIncludedTerm\":3"), sent);
        assertTrue(sent.contains("\"a\":\"1\""), sent);
    }

    @Test
    void slowPeerTimesOutAtReadTimeout() throws IOException {
        server.createContext("/raft/append-entries", exchange -> {
            exchange.getRequestBody().readAllBytes();
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            reply(exchange, "{\"term\":1,\"success\":true,\"conflictIndex\":-1}");
        });

        long start = System.nanoTime();
        assertThrows(RestClientException.class, () -> clientWithTimeout(200)
                .appendEntries(address, AppendEntriesRequest.heartbeat(1, 1, 0, 0, 0)));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertTrue(elapsedMs < 1200, "Call should time out near 200 ms, took " + elapsedMs + " ms");
    }

    @Test
    void unreachablePeerThrowsRestClientException() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        assertThrows(RestClientException.class, () -> clientWithTimeout(1000)
                .requestVote("127.0.0.1:" + closedPort,
                        new RequestVoteRequest(1, 2, 0, 0)));
    }

    @Test
    void errorStatusFromPeerThrowsRestClientException() {
        server.createContext("/raft/request-vote", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });

        assertThrows(RestClientException.class, () -> clientWithTimeout(1000)
                .requestVote(address, new RequestVoteRequest(1, 2, 0, 0)));
    }
}
