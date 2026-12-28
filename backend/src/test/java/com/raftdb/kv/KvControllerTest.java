package com.raftdb.kv;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.config.NodeProperties;
import com.raftdb.raft.Command;
import com.raftdb.raft.RaftLog;
import com.raftdb.raft.RaftNode;
import com.raftdb.raft.RaftRole;
import com.raftdb.raft.RaftState;
import com.raftdb.raft.Snapshot;
import com.raftdb.raft.StateMachine;
import com.raftdb.rpc.PeerClient;
import com.raftdb.storage.LogStore;
import com.raftdb.storage.MetadataStore;
import com.raftdb.storage.SnapshotStore;
import com.raftdb.storage.StateMachineStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Tests for the key-value endpoints. Each test builds a real RaftNode (without
 * Spring) and calls the controller methods directly.
 */
class KvControllerTest {

    private static final long LONG_TIMEOUT_MS = 600_000;

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<RaftNode> startedNodes = new ArrayList<>();
    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (RaftNode node : startedNodes) {
            node.stop();
        }
        for (HttpServer server : servers) {
            server.stop(0);
        }
        startedNodes.clear();
        servers.clear();
    }

    private NodeProperties properties(int id, int port, String peers, long electionTimeoutMs) {
        NodeProperties properties = new NodeProperties();
        properties.setId(id);
        properties.setHost("localhost");
        properties.setPort(port);
        properties.setPeers(peers);
        Path dataDir = tempDir.resolve("node-" + id);
        properties.setDataDir(dataDir.toString());
        properties.getRaft().setElectionTimeoutMinMs(electionTimeoutMs);
        properties.getRaft().setElectionTimeoutMaxMs(electionTimeoutMs);
        properties.getRaft().setRpcTimeoutMs(150);
        properties.getRaft().setWriteTimeoutMs(1000);
        return properties;
    }

    private RaftNode startNode(NodeProperties properties) {
        Path dataDir = Path.of(properties.getDataDir());
        LogStore logStore = new LogStore(dataDir, mapper);
        SnapshotStore snapshotStore = new SnapshotStore(dataDir, mapper);
        Snapshot snapshot = snapshotStore.load();
        long snapshotIndex = snapshot == null ? 0 : snapshot.lastIncludedIndex();
        long snapshotTerm = snapshot == null ? 0 : snapshot.lastIncludedTerm();
        RaftNode node = new RaftNode(
                properties,
                new RaftState(properties.getId()),
                new RaftLog(snapshotIndex, snapshotTerm, logStore.load(), logStore),
                new StateMachine(new StateMachineStore(dataDir, mapper)),
                new MetadataStore(dataDir),
                snapshotStore,
                new PeerClient(properties));
        node.start();
        startedNodes.add(node);
        return node;
    }

    private static int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void waitUntil(String what, BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        fail("Timed out after " + timeoutMs + " ms waiting for: " + what);
    }

    private static Map<?, ?> body(ResponseEntity<?> response) {
        return (Map<?, ?>) response.getBody();
    }

    @Test
    void singleNodeLeaderCommitsPutDeleteAndServesGet() throws Exception {
        // One-node cluster: the node wins its own election and commits at once.
        NodeProperties properties = properties(1, 18081, "1@localhost:18081", 100);
        RaftNode node = startNode(properties);
        waitUntil("single node becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long term = node.state().getCurrentTerm();
        KvController controller = new KvController(node, node.stateMachine(), properties, new KvClient(properties));

        // The new leader added a no-op entry at index 1. A one-node cluster commits it at once.
        waitUntil("no-op committed", () -> node.state().getCommitIndex() == 1, 2000);
        assertEquals(Command.noop(), node.log().get(1).command());
        assertEquals(0, node.stateMachine().size());

        // The client write goes into index 2.
        ResponseEntity<?> put = controller.put("name", new PutRequest("raft"));
        assertEquals(200, put.getStatusCode().value());
        KvWriteResponse putBody = assertInstanceOf(KvWriteResponse.class, put.getBody());
        assertEquals(2, putBody.index());
        assertEquals(term, putBody.term());
        assertEquals(2, node.state().getCommitIndex());
        assertEquals("raft", node.stateMachine().get("name"));

        ResponseEntity<?> get = controller.get("name", false);
        assertEquals(200, get.getStatusCode().value());
        assertEquals(new KvValueResponse("name", "raft"), get.getBody());

        ResponseEntity<?> missing = controller.get("nope", false);
        assertEquals(404, missing.getStatusCode().value());
        assertEquals("Key not found", body(missing).get("error"));

        ResponseEntity<?> delete = controller.delete("name");
        assertEquals(200, delete.getStatusCode().value());
        assertEquals(3, assertInstanceOf(KvWriteResponse.class, delete.getBody()).index());
        assertEquals(null, node.stateMachine().get("name"));
        assertEquals(404, controller.get("name", false).getStatusCode().value());
        assertEquals(3, node.state().getCommitIndex());

        // Bad PUT bodies and blank keys are rejected before they touch the log.
        assertEquals(400, controller.put("name", new PutRequest(null)).getStatusCode().value());
        assertEquals(400, controller.put("name", null).getStatusCode().value());
        assertEquals(400, controller.put(" ", new PutRequest("x")).getStatusCode().value());
        assertEquals(400, controller.delete(" ").getStatusCode().value());

        // Oversized keys and values are rejected before they touch the log.
        String longKey = "k".repeat(KvController.MAX_KEY_LENGTH + 1);
        String longValue = "v".repeat(KvController.MAX_VALUE_LENGTH + 1);
        assertEquals(400, controller.put(longKey, new PutRequest("x")).getStatusCode().value());
        assertEquals(400, controller.put("name", new PutRequest(longValue)).getStatusCode().value());
        assertEquals(400, controller.get(longKey, false).getStatusCode().value());
        assertEquals(400, controller.delete(longKey).getStatusCode().value());
        assertEquals(3, node.log().lastIndex());
    }

    @Test
    void followerForwardsPutAndDeleteToLeader() throws Exception {
        List<String> received = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        HttpServer leader = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        leader.createContext("/kv/", exchange -> {
            received.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int status = 200;
            String json = received.size() == 1
                    ? "{\"index\":5,\"term\":2}"
                    : "{\"index\":6,\"term\":2}";
            if (exchange.getRequestMethod().equals("DELETE")) {
                json = "{\"index\":6,\"term\":2}";
            }
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        leader.start();
        servers.add(leader);
        String leaderAddress = "127.0.0.1:" + leader.getAddress().getPort();

        NodeProperties properties = properties(2, 18082,
                "1@" + leaderAddress + ",2@localhost:18082,3@127.0.0.1:" + closedPort(),
                LONG_TIMEOUT_MS);
        RaftNode follower = startNode(properties);
        follower.state().setLeaderId(1);
        KvController controller = new KvController(follower, follower.stateMachine(), properties, new KvClient(properties));

        ResponseEntity<?> put = controller.put("name", new PutRequest("raft"));
        assertEquals(200, put.getStatusCode().value());
        assertEquals(new KvWriteResponse(5, 2), put.getBody());

        ResponseEntity<?> delete = controller.delete("name");
        assertEquals(200, delete.getStatusCode().value());
        assertEquals(new KvWriteResponse(6, 2), delete.getBody());

        assertEquals(List.of("PUT /kv/name", "DELETE /kv/name"), received);
        assertTrue(bodies.get(0).contains("\"value\":\"raft\""),
                "Expected the PUT body to carry the value, got: " + bodies.get(0));
        // The follower did not add anything to its own log.
        assertEquals(0, follower.log().lastIndex());
    }

    @Test
    void followerWithoutKnownLeaderReturns503() throws Exception {
        NodeProperties properties = properties(2, 18082,
                "1@127.0.0.1:" + closedPort() + ",2@localhost:18082,3@127.0.0.1:" + closedPort(),
                LONG_TIMEOUT_MS);
        RaftNode follower = startNode(properties);
        KvController controller = new KvController(follower, follower.stateMachine(), properties, new KvClient(properties));

        ResponseEntity<?> put = controller.put("name", new PutRequest("raft"));
        assertEquals(503, put.getStatusCode().value());
        assertEquals(-1, body(put).get("leaderId"));

        ResponseEntity<?> delete = controller.delete("name");
        assertEquals(503, delete.getStatusCode().value());
        assertEquals(0, follower.log().lastIndex());

        ResponseEntity<?> read = controller.get("name", true);
        assertEquals(503, read.getStatusCode().value());
        assertEquals(-1, body(read).get("leaderId"));
    }

    @Test
    void failedForwardReturns503() throws Exception {
        HttpServer leader = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        leader.createContext("/kv/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = "{\"error\":\"Write timed out before commit\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(503, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        leader.start();
        servers.add(leader);
        String leaderAddress = "127.0.0.1:" + leader.getAddress().getPort();

        NodeProperties properties = properties(2, 18082,
                "1@" + leaderAddress + ",2@localhost:18082,3@127.0.0.1:" + closedPort(),
                LONG_TIMEOUT_MS);
        RaftNode follower = startNode(properties);
        follower.state().setLeaderId(1);
        KvController controller = new KvController(follower, follower.stateMachine(), properties, new KvClient(properties));

        ResponseEntity<?> put = controller.put("name", new PutRequest("raft"));
        assertEquals(503, put.getStatusCode().value());
        assertEquals(1, body(put).get("leaderId"));
        assertTrue(String.valueOf(body(put).get("error")).contains("forward"),
                "Expected a forward error, got: " + body(put).get("error"));
    }

    @Test
    void singleNodeLeaderServesConsistentRead() throws Exception {
        NodeProperties properties = properties(1, 18081, "1@localhost:18081", 100);
        RaftNode node = startNode(properties);
        waitUntil("single node becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        waitUntil("no-op committed", () -> node.state().getCommitIndex() == 1, 2000);
        KvController controller = new KvController(node, node.stateMachine(), properties, new KvClient(properties));

        assertEquals(404, controller.get("name", true).getStatusCode().value());
        assertEquals(200, controller.put("name", new PutRequest("raft")).getStatusCode().value());

        // The node is its own majority and the no-op is applied, so the read confirms at once.
        ResponseEntity<?> read = controller.get("name", true);
        assertEquals(200, read.getStatusCode().value());
        assertEquals(new KvValueResponse("name", "raft"), read.getBody());

        assertEquals(200, controller.delete("name").getStatusCode().value());
        assertEquals(404, controller.get("name", true).getStatusCode().value());
    }

    @Test
    void followerForwardsConsistentReadToLeader() throws Exception {
        List<String> received = new ArrayList<>();
        HttpServer leader = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        leader.createContext("/kv/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getQuery();
            received.add(exchange.getRequestMethod() + " " + path + (query == null ? "" : "?" + query));
            int status;
            String json;
            if (path.endsWith("/missing")) {
                status = 404;
                json = "{\"error\":\"Key not found\",\"key\":\"missing\"}";
            } else {
                status = 200;
                json = "{\"key\":\"name\",\"value\":\"raft\"}";
            }
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        leader.start();
        servers.add(leader);
        String leaderAddress = "127.0.0.1:" + leader.getAddress().getPort();

        NodeProperties properties = properties(2, 18082,
                "1@" + leaderAddress + ",2@localhost:18082,3@127.0.0.1:" + closedPort(),
                LONG_TIMEOUT_MS);
        RaftNode follower = startNode(properties);
        follower.state().setLeaderId(1);
        KvController controller = new KvController(follower, follower.stateMachine(), properties, new KvClient(properties));

        ResponseEntity<?> read = controller.get("name", true);
        assertEquals(200, read.getStatusCode().value());
        assertEquals(new KvValueResponse("name", "raft"), read.getBody());

        // The leader's 404 is passed back with the same error text.
        ResponseEntity<?> missing = controller.get("missing", true);
        assertEquals(404, missing.getStatusCode().value());
        String missingBody = assertInstanceOf(String.class, missing.getBody());
        assertTrue(missingBody.contains("Key not found"), "Got: " + missingBody);

        assertEquals(List.of("GET /kv/name?consistent=true", "GET /kv/missing?consistent=true"), received);
        assertEquals(0, follower.log().lastIndex());
    }
}
