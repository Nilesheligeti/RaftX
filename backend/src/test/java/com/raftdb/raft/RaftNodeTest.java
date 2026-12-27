package com.raftdb.raft;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.config.NodeProperties;
import com.raftdb.kv.NotLeaderException;
import com.raftdb.rpc.AppendEntriesRequest;
import com.raftdb.rpc.AppendEntriesResponse;
import com.raftdb.rpc.InstallSnapshotRequest;
import com.raftdb.rpc.InstallSnapshotResponse;
import com.raftdb.rpc.PeerClient;
import com.raftdb.rpc.RequestVoteRequest;
import com.raftdb.rpc.RequestVoteResponse;
import com.raftdb.storage.LogStore;
import com.raftdb.storage.MetadataStore;
import com.raftdb.storage.SnapshotStore;
import com.raftdb.storage.StateMachineStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Tests for the Raft logic: elections, heartbeats and log replication.
 * Direct handler tests use a very long election timer, so only the test
 * itself decides when an election starts.
 * The election and replication tests use a short timer and small real HTTP
 * servers as peers.
 */
class RaftNodeTest {

    private static final long LONG_TIMEOUT_MS = 600_000;

    /** Snapshot interval used by buildNode. Tests lower it to trigger snapshots quickly. */
    private long snapshotInterval = 100;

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

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private RaftNode buildNode(int id, int port, String peers, long electionTimeoutMs, List<LogEntry> initialLog) {
        return buildNode(id, port, peers, electionTimeoutMs, 1200, initialLog);
    }

    private RaftNode buildNode(int id, int port, String peers, long electionTimeoutMs, long writeTimeoutMs,
                               List<LogEntry> initialLog) {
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
        properties.getRaft().setWriteTimeoutMs(writeTimeoutMs);
        properties.getRaft().setSnapshotInterval(snapshotInterval);

        LogStore logStore = new LogStore(dataDir, mapper);
        if (initialLog != null) {
            logStore.rewrite(initialLog);
        }
        SnapshotStore snapshotStore = new SnapshotStore(dataDir, mapper);
        Snapshot snapshot = snapshotStore.load();
        long snapshotIndex = snapshot == null ? 0 : snapshot.lastIncludedIndex();
        long snapshotTerm = snapshot == null ? 0 : snapshot.lastIncludedTerm();
        return new RaftNode(
                properties,
                new RaftState(id),
                new RaftLog(snapshotIndex, snapshotTerm, logStore.load(), logStore),
                new StateMachine(new StateMachineStore(dataDir, mapper)),
                new MetadataStore(dataDir),
                snapshotStore,
                new PeerClient(properties));
    }

    private SnapshotStore snapshotStore(int id) {
        return new SnapshotStore(tempDir.resolve("node-" + id), mapper);
    }

    private LogStore logStore(int id) {
        return new LogStore(tempDir.resolve("node-" + id), mapper);
    }

    private RaftNode start(RaftNode node) {
        node.start();
        startedNodes.add(node);
        return node;
    }

    private static String peersOf(int id1, String addr1, int id2, String addr2, int id3, String addr3) {
        return id1 + "@" + addr1 + "," + id2 + "@" + addr2 + "," + id3 + "@" + addr3;
    }

    private int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /** A tiny fake peer that answers every RequestVote with the same vote and accepts AppendEntries. */
    private HttpServer voteServer(boolean grant, AtomicInteger callCounter, long replyTerm) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/raft/request-vote", exchange -> {
            exchange.getRequestBody().readAllBytes();
            callCounter.incrementAndGet();
            byte[] body = ("{\"term\":" + replyTerm + ",\"voteGranted\":" + grant + "}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/raft/append-entries", exchange -> {
            exchange.getRequestBody().readAllBytes();
            replyJson(exchange, "{\"term\":1,\"success\":true,\"conflictIndex\":-1}");
        });
        server.start();
        servers.add(server);
        return server;
    }

    private static String addressOf(HttpServer server) {
        return "127.0.0.1:" + server.getAddress().getPort();
    }

    private static void replyJson(com.sun.net.httpserver.HttpExchange exchange, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    /**
     * A fake peer that grants every vote and accepts every heartbeat.
     * heartbeatCalls counts AppendEntries requests.
     * appendReplyTerm can be changed while the server runs.
     */
    private HttpServer voteAndHeartbeatServer(boolean grant, AtomicInteger heartbeatCalls, AtomicLong appendReplyTerm)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/raft/request-vote", exchange -> {
            exchange.getRequestBody().readAllBytes();
            replyJson(exchange, "{\"term\":1,\"voteGranted\":" + grant + "}");
        });
        server.createContext("/raft/append-entries", exchange -> {
            exchange.getRequestBody().readAllBytes();
            heartbeatCalls.incrementAndGet();
            replyJson(exchange, "{\"term\":" + appendReplyTerm.get()
                    + ",\"success\":true,\"conflictIndex\":-1}");
        });
        server.start();
        servers.add(server);
        return server;
    }

    /**
     * A fake peer that grants every vote and passes every AppendEntries to the
     * given handler. This lets a test play the follower side.
     */
    private HttpServer scriptedPeerServer(Function<AppendEntriesRequest, AppendEntriesResponse> appendHandler)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/raft/request-vote", exchange -> {
            byte[] raw = exchange.getRequestBody().readAllBytes();
            RequestVoteRequest request = mapper.readValue(raw, RequestVoteRequest.class);
            replyJson(exchange, "{\"term\":" + request.term() + ",\"voteGranted\":true}");
        });
        server.createContext("/raft/append-entries", exchange -> {
            byte[] raw = exchange.getRequestBody().readAllBytes();
            AppendEntriesRequest request = mapper.readValue(raw, AppendEntriesRequest.class);
            AppendEntriesResponse response = appendHandler.apply(request);
            replyJson(exchange, mapper.writeValueAsString(response));
        });
        server.start();
        servers.add(server);
        return server;
    }

    /** A handler for scriptedPeerServer that accepts every AppendEntries at once. */
    private static Function<AppendEntriesRequest, AppendEntriesResponse> acceptAll() {
        return request -> new AppendEntriesResponse(request.term(), true, -1);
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

    // ------------------------------------------------------------------
    // RequestVote rules
    // ------------------------------------------------------------------

    @Test
    void grantsVoteAndSavesTermAndVoteBeforeReply() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));

        RequestVoteResponse response = node.handleRequestVote(new RequestVoteRequest(1, 2, 0, 0));

        assertEquals(new RequestVoteResponse(1, true), response);
        assertEquals(1, node.state().getCurrentTerm());
        assertEquals(2, node.state().getVotedFor());
        MetadataStore.Metadata saved = new MetadataStore(tempDir.resolve("node-1")).load();
        assertEquals(1, saved.currentTerm());
        assertEquals(2, saved.votedFor());
    }

    @Test
    void rejectsVoteRequestWithOlderTerm() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));
        node.handleRequestVote(new RequestVoteRequest(3, 2, 0, 0));

        RequestVoteResponse response = node.handleRequestVote(new RequestVoteRequest(2, 3, 0, 0));

        assertEquals(new RequestVoteResponse(3, false), response);
        assertEquals(3, node.state().getCurrentTerm());
        assertEquals(2, node.state().getVotedFor());
    }

    @Test
    void grantsOnlyOneVotePerTermButRepeatsForTheSameCandidate() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));

        assertTrue(node.handleRequestVote(new RequestVoteRequest(1, 2, 0, 0)).voteGranted());
        assertFalse(node.handleRequestVote(new RequestVoteRequest(1, 3, 0, 0)).voteGranted());
        // Same candidate asks again (for example after a lost reply): vote again.
        assertTrue(node.handleRequestVote(new RequestVoteRequest(1, 2, 0, 0)).voteGranted());

        assertEquals(2, node.state().getVotedFor());
    }

    @Test
    void rejectsCandidateWhoseLogIsBehind() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        List<LogEntry> ownLog = List.of(
                new LogEntry(1, 1, Command.put("a", "1")),
                new LogEntry(2, 2, Command.put("b", "2")));
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, ownLog));

        // Same last term, shorter log: reject.
        assertFalse(node.handleRequestVote(new RequestVoteRequest(5, 2, 1, 2)).voteGranted());
        // Older last term, even with a longer log: reject.
        assertFalse(node.handleRequestVote(new RequestVoteRequest(5, 2, 5, 1)).voteGranted());
        // Still no vote given in term 5.
        assertEquals(-1, node.state().getVotedFor());
        assertEquals(5, node.state().getCurrentTerm());

        // Same last term and same length: accept.
        assertTrue(node.handleRequestVote(new RequestVoteRequest(5, 2, 2, 2)).voteGranted());
        assertEquals(2, node.state().getVotedFor());
        // Newer term and newer log: accept, clear old vote.
        RequestVoteResponse newer = node.handleRequestVote(new RequestVoteRequest(6, 3, 3, 2));
        assertEquals(new RequestVoteResponse(6, true), newer);
        assertEquals(3, node.state().getVotedFor());
    }

    @Test
    void higherTermRequestMakesCandidateStepDown() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));
        node.state().setRole(RaftRole.CANDIDATE);
        node.state().setCurrentTerm(1);
        node.state().setVotedFor(1);

        RequestVoteResponse response = node.handleRequestVote(new RequestVoteRequest(2, 2, 0, 0));

        assertEquals(new RequestVoteResponse(2, true), response);
        assertEquals(RaftRole.FOLLOWER, node.state().getRole());
        assertEquals(2, node.state().getCurrentTerm());
        assertEquals(2, node.state().getVotedFor());
    }

    @Test
    void voteSurvivesRestart() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode first = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));
        assertTrue(first.handleRequestVote(new RequestVoteRequest(1, 2, 0, 0)).voteGranted());
        first.stop();

        RaftNode restarted = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));

        assertEquals(1, restarted.state().getCurrentTerm());
        assertEquals(2, restarted.state().getVotedFor());
        assertEquals(RaftRole.FOLLOWER, restarted.state().getRole());
        // It must not vote for another candidate in the same term.
        assertFalse(restarted.handleRequestVote(new RequestVoteRequest(1, 3, 0, 0)).voteGranted());
    }

    // ------------------------------------------------------------------
    // Persistence and restart (Phase 7)
    // ------------------------------------------------------------------

    @Test
    void startupReplaysCommittedEntriesAndSkipsUncommittedOnes() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        Path dataDir = tempDir.resolve("node-1");
        List<LogEntry> savedLog = List.of(
                new LogEntry(1, 1, Command.put("a", "1")),
                new LogEntry(2, 1, Command.put("b", "2")),
                new LogEntry(3, 1, Command.put("c", "3")),
                new LogEntry(4, 2, Command.delete("a")));
        new LogStore(dataDir, mapper).rewrite(savedLog);
        // commitIndex was saved, but the state file was not written yet
        // (a crash between saving commitIndex and applying the entries).
        new MetadataStore(dataDir).save(new MetadataStore.Metadata(2, 1, 2));

        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));

        assertEquals(2, node.state().getCurrentTerm());
        assertEquals(1, node.state().getVotedFor());
        assertEquals(2, node.state().getCommitIndex());
        assertEquals(4, node.state().getLastLogIndex());
        assertEquals("1", node.stateMachine().get("a"));
        assertEquals("2", node.stateMachine().get("b"));
        assertNull(node.stateMachine().get("c"));
        assertEquals(Map.of("a", "1", "b", "2"),
                new StateMachineStore(dataDir, mapper).load());
    }

    @Test
    void restartRebuildsStateFromLogAndDropsStaleStateFile() throws Exception {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode first = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));
        first.handleAppendEntries(new AppendEntriesRequest(1, 2, 0, 0,
                List.of(new LogEntry(1, 1, Command.put("a", "1")),
                        new LogEntry(2, 1, Command.put("b", "2"))), 2));
        first.stop();

        // Replace the saved state with wrong old data. Startup replay must ignore it.
        Path dataDir = tempDir.resolve("node-1");
        StateMachineStore stateStore = new StateMachineStore(dataDir, mapper);
        stateStore.save(Map.of("stale", "old"));

        RaftNode restarted = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));

        assertEquals("1", restarted.stateMachine().get("a"));
        assertEquals("2", restarted.stateMachine().get("b"));
        assertNull(restarted.stateMachine().get("stale"));
        assertEquals(2, restarted.state().getCommitIndex());
        assertEquals(Map.of("a", "1", "b", "2"), stateStore.load());
    }

    @Test
    void startupFailsWhenCommitIndexIsAheadOfTheLog() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        new MetadataStore(tempDir.resolve("node-1")).save(new MetadataStore.Metadata(1, -1, 3));
        RaftNode node = buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null);

        assertThrows(IllegalStateException.class, node::start);
    }

    @Test
    void rejectedAppendEntriesStillSavesHigherTermBeforeReply() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        List<LogEntry> ownLog = List.of(new LogEntry(1, 1, Command.put("a", "1")));
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, ownLog));

        // The leader's prevLogIndex 5 is past our log, so the request is rejected.
        AppendEntriesResponse response = node.handleAppendEntries(
                AppendEntriesRequest.heartbeat(4, 2, 5, 4, 0));

        assertFalse(response.success());
        assertEquals(4, response.term());
        node.stop();

        RaftNode restarted = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));
        assertEquals(4, restarted.state().getCurrentTerm());
        assertEquals(-1, restarted.state().getVotedFor());
        assertEquals(1, restarted.log().lastIndex());
    }

    @Test
    void rejectedVoteRequestStillSavesHigherTermBeforeReply() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        List<LogEntry> ownLog = List.of(
                new LogEntry(1, 1, Command.put("a", "1")),
                new LogEntry(2, 2, Command.put("b", "2")));
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, ownLog));

        // Candidate term 5 has an older last log term, so the vote is rejected.
        RequestVoteResponse response = node.handleRequestVote(new RequestVoteRequest(5, 2, 1, 1));

        assertFalse(response.voteGranted());
        assertEquals(5, response.term());
        node.stop();

        RaftNode restarted = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));
        assertEquals(5, restarted.state().getCurrentTerm());
        assertEquals(-1, restarted.state().getVotedFor());
    }

    // ------------------------------------------------------------------
    // AppendEntries: term and leader rules (Phase 4 part only)
    // ------------------------------------------------------------------

    @Test
    void appendEntriesFromNewLeaderMakesNodeAFollower() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));
        node.state().setRole(RaftRole.CANDIDATE);
        node.state().setCurrentTerm(1);
        node.state().setVotedFor(1);

        AppendEntriesResponse response = node.handleAppendEntries(
                AppendEntriesRequest.heartbeat(4, 3, 0, 0, 0));

        assertEquals(RaftRole.FOLLOWER, node.state().getRole());
        assertEquals(4, node.state().getCurrentTerm());
        assertEquals(3, node.state().getLeaderId());
        assertEquals(-1, node.state().getVotedFor());
        assertTrue(node.state().getLastHeartbeatTime() > 0);
        // A matching heartbeat is accepted (Phase 5).
        assertEquals(new AppendEntriesResponse(4, true, -1), response);
    }

    @Test
    void appendEntriesWithOlderTermIsRejectedAndIgnored() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));
        node.state().setCurrentTerm(5);
        node.state().setLeaderId(2);

        AppendEntriesResponse response = node.handleAppendEntries(
                AppendEntriesRequest.heartbeat(3, 3, 0, 0, 0));

        assertEquals(5, response.term());
        assertFalse(response.success());
        assertEquals(RaftRole.FOLLOWER, node.state().getRole());
        assertEquals(5, node.state().getCurrentTerm());
        assertEquals(2, node.state().getLeaderId());
    }

    // ------------------------------------------------------------------
    // Elections with real timers and HTTP votes
    // ------------------------------------------------------------------

    @Test
    void candidateBecomesLeaderWithAllVotes() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer peer2 = voteServer(true, calls, 1);
        HttpServer peer3 = voteServer(true, calls, 1);
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));

        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);

        assertEquals(RaftRole.LEADER, node.state().getRole());
        assertEquals(1, node.state().getLeaderId());
        assertEquals(1, node.state().getVotedFor());
        // The first round may be slow on a busy machine, so the term can be 1 or higher.
        long leaderTerm = node.state().getCurrentTerm();
        assertTrue(leaderTerm >= 1, "Leader term must be 1 or more, got " + leaderTerm);
        // The node can win with the first vote, before it asks the second peer,
        // so one vote request is enough to prove the election ran.
        assertTrue(calls.get() >= 1, "Expected at least one vote request, got " + calls.get());
        // The new leader commits its no-op in the background, which saves the file.
        // Stop the node first so the read cannot overlap that save on Windows.
        node.stop();
        MetadataStore.Metadata saved = new MetadataStore(tempDir.resolve("node-1")).load();
        assertEquals(leaderTerm, saved.currentTerm());
        assertEquals(1, saved.votedFor());
    }

    @Test
    void candidateNeedsOnlyMajoritySoOneVoteIsEnough() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer grantPeer = voteServer(true, calls, 1);
        HttpServer rejectPeer = voteServer(false, calls, 1);
        String peers = peersOf(1, "localhost:18081", 2, addressOf(grantPeer), 3, addressOf(rejectPeer));
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));

        waitUntil("node 1 becomes leader with 2 of 3 votes", () -> node.state().getRole() == RaftRole.LEADER, 4000);

        assertEquals(RaftRole.LEADER, node.state().getRole());
        assertEquals(1, node.state().getLeaderId());
        assertEquals(1, node.state().getVotedFor());
        assertTrue(node.state().getCurrentTerm() >= 1);
        // The node can win with the first vote before it asks the second peer.
        assertTrue(calls.get() >= 1, "Expected at least one vote request, got " + calls.get());
    }

    // ------------------------------------------------------------------
    // Heartbeats (Phase 5)
    // ------------------------------------------------------------------

    @Test
    void leaderSendsPeriodicHeartbeatsAndUpdatesMatchIndex() throws Exception {
        AtomicInteger heartbeats = new AtomicInteger();
        HttpServer peer2 = voteAndHeartbeatServer(true, heartbeats, new AtomicLong(1));
        HttpServer peer3 = voteAndHeartbeatServer(true, heartbeats, new AtomicLong(1));
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));

        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long leaderTerm = node.state().getCurrentTerm();

        // Default heartbeat is 150 ms. Wait for at least 3 heartbeats to each peer.
        waitUntil("at least 3 heartbeats sent", () -> heartbeats.get() >= 6, 3000);

        // Stay leader for more than two election timeouts while heartbeats keep flowing.
        Thread.sleep(1800);

        assertEquals(RaftRole.LEADER, node.state().getRole());
        assertEquals(leaderTerm, node.state().getCurrentTerm());
        // The new leader added a no-op entry at index 1. Both peers stored it.
        assertEquals(Command.noop(), node.log().get(1).command());
        assertEquals(leaderTerm, node.log().get(1).term());
        assertEquals(1L, node.state().getLeaderMatchIndex().get(2));
        assertEquals(1L, node.state().getLeaderMatchIndex().get(3));
        assertEquals(2L, node.state().getLeaderNextIndex().get(2));
        MetadataStore.Metadata saved = new MetadataStore(tempDir.resolve("node-1")).load();
        assertEquals(leaderTerm, saved.currentTerm());
    }

    @Test
    void followerStaysFollowerWhileHeartbeatsArrive() throws Exception {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));
        long startTime = System.currentTimeMillis();

        // Send a heartbeat every 100 ms for about 1800 ms. The election timeout is 800 ms.
        long end = System.currentTimeMillis() + 1800;
        AppendEntriesResponse last = null;
        while (System.currentTimeMillis() < end) {
            last = node.handleAppendEntries(AppendEntriesRequest.heartbeat(1, 2, 0, 0, 0));
            Thread.sleep(100);
        }

        assertEquals(new AppendEntriesResponse(1, true, -1), last);
        assertEquals(RaftRole.FOLLOWER, node.state().getRole());
        assertEquals(1, node.state().getCurrentTerm());
        assertEquals(-1, node.state().getVotedFor());
        assertEquals(2, node.state().getLeaderId());
        assertTrue(node.state().getLastHeartbeatTime() >= startTime);
        assertEquals(0, node.state().getLastLogIndex());
    }

    @Test
    void heartbeatRejectionsGiveConflictHint() throws Exception {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        List<LogEntry> ownLog = List.of(
                new LogEntry(1, 1, Command.put("a", "1")),
                new LogEntry(2, 1, Command.put("b", "2")));
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, ownLog));

        // Leader's log is longer than ours: hint = our last index + 1.
        AppendEntriesResponse tooLong = node.handleAppendEntries(
                AppendEntriesRequest.heartbeat(3, 2, 5, 1, 0));
        assertEquals(new AppendEntriesResponse(3, false, 3), tooLong);

        // Same length but wrong term at prevLogIndex: hint = prevLogIndex.
        AppendEntriesResponse wrongTerm = node.handleAppendEntries(
                AppendEntriesRequest.heartbeat(3, 2, 1, 9, 0));
        assertEquals(new AppendEntriesResponse(3, false, 1), wrongTerm);

        // Matching heartbeat is accepted.
        AppendEntriesResponse ok = node.handleAppendEntries(
                AppendEntriesRequest.heartbeat(3, 2, 2, 1, 0));
        assertEquals(new AppendEntriesResponse(3, true, -1), ok);

        assertEquals(RaftRole.FOLLOWER, node.state().getRole());
        assertEquals(3, node.state().getCurrentTerm());
        assertEquals(2, node.state().getLeaderId());
    }

    // ------------------------------------------------------------------
    // Log replication: follower side (Phase 6)
    // ------------------------------------------------------------------

    @Test
    void followerAppendsEntriesAndAppliesCommittedOnes() throws Exception {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));

        AppendEntriesResponse first = node.handleAppendEntries(new AppendEntriesRequest(
                1, 2, 0, 0,
                List.of(new LogEntry(1, 1, Command.put("a", "1"))),
                0));

        assertEquals(new AppendEntriesResponse(1, true, -1), first);
        assertEquals(1, node.log().lastIndex());
        assertEquals(1, node.state().getLastLogIndex());
        assertEquals(0, node.state().getCommitIndex());
        assertEquals(null, node.stateMachine().get("a"));

        AppendEntriesResponse second = node.handleAppendEntries(new AppendEntriesRequest(
                1, 2, 1, 1,
                List.of(new LogEntry(2, 1, Command.put("b", "2"))),
                2));

        assertEquals(new AppendEntriesResponse(1, true, -1), second);
        assertEquals(2, node.log().lastIndex());
        assertEquals(2, node.state().getLastLogIndex());
        assertEquals(2, node.state().getCommitIndex());
        assertEquals("1", node.stateMachine().get("a"));
        assertEquals("2", node.stateMachine().get("b"));
        MetadataStore.Metadata saved = new MetadataStore(tempDir.resolve("node-1")).load();
        assertEquals(2, saved.commitIndex());
        List<LogEntry> onDisk = new LogStore(tempDir.resolve("node-1"), mapper).load();
        assertEquals(2, onDisk.size());
        assertEquals(Command.put("b", "2"), onDisk.get(1).command());
    }

    @Test
    void followerTruncatesConflictingEntriesAndSkipsDuplicates() throws Exception {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        List<LogEntry> ownLog = List.of(
                new LogEntry(1, 1, Command.put("a", "1")),
                new LogEntry(2, 1, Command.put("b", "2")),
                new LogEntry(3, 1, Command.put("c", "3")));
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, ownLog));

        // The leader has a different entry at index 2 in term 5. Entries 2 and 3
        // are uncommitted (commitIndex is 0), so they are replaced.
        List<LogEntry> fromLeader = List.of(
                new LogEntry(2, 5, Command.put("b", "new")),
                new LogEntry(3, 5, Command.delete("a")),
                new LogEntry(4, 5, Command.put("d", "4")));
        AppendEntriesResponse merged = node.handleAppendEntries(
                new AppendEntriesRequest(5, 2, 1, 1, fromLeader, 1));

        assertEquals(new AppendEntriesResponse(5, true, -1), merged);
        assertEquals(4, node.log().lastIndex());
        assertEquals(4, node.state().getLastLogIndex());
        assertEquals(1, node.state().getCommitIndex());
        assertEquals("1", node.stateMachine().get("a"));
        assertEquals(null, node.stateMachine().get("b"));

        assertEquals(1, node.log().get(1).term());
        assertEquals(5, node.log().get(2).term());
        assertEquals(Command.put("b", "new"), node.log().get(2).command());
        assertEquals(Command.delete("a"), node.log().get(3).command());
        assertEquals(Command.put("d", "4"), node.log().get(4).command());

        // The same entries again: all match, nothing changes.
        AppendEntriesResponse again = node.handleAppendEntries(
                new AppendEntriesRequest(5, 2, 1, 1, fromLeader, 1));
        assertEquals(new AppendEntriesResponse(5, true, -1), again);
        assertEquals(4, node.log().lastIndex());
        assertEquals(4, node.state().getLastLogIndex());
        assertEquals(5, node.log().get(2).term());

        // The merged entries are on disk too.
        List<LogEntry> onDisk = new LogStore(tempDir.resolve("node-1"), mapper).load();
        assertEquals(4, onDisk.size());
        assertEquals(5, onDisk.get(3).term());
    }

    // ------------------------------------------------------------------
    // Log replication: leader side (Phase 6)
    // ------------------------------------------------------------------

    @Test
    void leaderReplicatesEntryCommitsAndAppliesIt() throws Exception {
        List<AppendEntriesRequest> seen = Collections.synchronizedList(new ArrayList<>());
        Function<AppendEntriesRequest, AppendEntriesResponse> handler = request -> {
            seen.add(request);
            return new AppendEntriesResponse(request.term(), true, -1);
        };
        HttpServer peer2 = scriptedPeerServer(handler);
        HttpServer peer3 = scriptedPeerServer(handler);
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long leaderTerm = node.state().getCurrentTerm();

        CompletableFuture<LogEntry> future = node.propose(Command.put("name", "raft"));
        LogEntry entry = future.get(4, TimeUnit.SECONDS);

        // Entry 1 is the no-op added by the new leader. The client write is entry 2.
        assertEquals(2, entry.index());
        assertEquals(leaderTerm, entry.term());
        assertEquals(Command.noop(), node.log().get(1).command());
        waitUntil("both peers matched index 2",
                () -> Long.valueOf(2).equals(node.state().getLeaderMatchIndex().get(2))
                        && Long.valueOf(2).equals(node.state().getLeaderMatchIndex().get(3)), 3000);
        assertEquals(2, node.state().getCommitIndex());
        assertEquals(2, node.state().getLastLogIndex());
        assertEquals("raft", node.stateMachine().get("name"));
        MetadataStore.Metadata saved = new MetadataStore(tempDir.resolve("node-1")).load();
        assertEquals(2, saved.commitIndex());
        assertTrue(seen.stream().anyMatch(r -> r.entries().size() == 1 && r.entries().get(0).index() == 2),
                "Expected an AppendEntries carrying entry 2 to reach a peer");
    }

    @Test
    void leaderBacktracksNextIndexForFollowerWithShorterLog() throws Exception {
        AtomicLong peerLogLength = new AtomicLong(0);
        List<AppendEntriesRequest> seen = Collections.synchronizedList(new ArrayList<>());
        Function<AppendEntriesRequest, AppendEntriesResponse> followerWithShorterLog = request -> {
            seen.add(request);
            if (request.prevLogIndex() > peerLogLength.get()) {
                return new AppendEntriesResponse(request.term(), false, peerLogLength.get() + 1);
            }
            peerLogLength.set(request.prevLogIndex() + request.entries().size());
            return new AppendEntriesResponse(request.term(), true, -1);
        };
        HttpServer peer2 = scriptedPeerServer(followerWithShorterLog);
        HttpServer peer3 = scriptedPeerServer(followerWithShorterLog);
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        List<LogEntry> initialLog = List.of(
                new LogEntry(1, 1, Command.put("a", "1")),
                new LogEntry(2, 1, Command.put("b", "2")));
        RaftNode node = start(buildNode(1, 18081, peers, 800, initialLog));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);

        // The leader has 3 entries: the 2 old ones and its no-op at index 3.
        // First attempt uses prevLogIndex=3 and fails. The hint (1) moves nextIndex
        // back to 1, and the next attempt sends all 3 entries from the start.
        waitUntil("both peers caught up",
                () -> Long.valueOf(3).equals(node.state().getLeaderMatchIndex().get(2))
                        && Long.valueOf(3).equals(node.state().getLeaderMatchIndex().get(3)), 4000);
        // matchIndex changes before the commit finishes, so wait for commit and apply.
        // The commit index is saved before apply, so the file is complete at this point.
        waitUntil("leader committed and applied", () ->
                node.state().getCommitIndex() == 3
                        && "2".equals(node.stateMachine().get("b")),
                2000);

        assertEquals(3, node.state().getCommitIndex());
        assertEquals("1", node.stateMachine().get("a"));
        assertEquals("2", node.stateMachine().get("b"));
        assertEquals(Command.noop(), node.log().get(3).command());
        assertTrue(seen.stream().anyMatch(r -> r.prevLogIndex() == 3),
                "Expected the first attempt to use prevLogIndex=3");
        assertTrue(seen.stream().anyMatch(r -> r.prevLogIndex() == 0 && r.entries().size() == 3),
                "Expected a retry with prevLogIndex=0 and all 3 entries");
        MetadataStore.Metadata saved = new MetadataStore(tempDir.resolve("node-1")).load();
        assertEquals(3, saved.commitIndex());
    }

    @Test
    void leaderNoopEntryCommitsOlderTermEntries() throws Exception {
        HttpServer peer2 = scriptedPeerServer(acceptAll());
        HttpServer peer3 = scriptedPeerServer(acceptAll());
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        List<LogEntry> initialLog = List.of(
                new LogEntry(1, 1, Command.put("a", "1")),
                new LogEntry(2, 1, Command.put("b", "2")));
        RaftNode node = start(buildNode(1, 18081, peers, 800, initialLog));
        // Force the next election into a term newer than the two old entries.
        node.state().setCurrentTerm(2);
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long leaderTerm = node.state().getCurrentTerm();
        assertTrue(leaderTerm >= 3, "Expected a term of 3 or more");

        // The new leader adds a no-op entry in its own term at index 3.
        LogEntry noop = node.log().get(3);
        assertEquals(leaderTerm, noop.term());
        assertEquals(Command.noop(), noop.command());

        // When the no-op is on a majority, it commits; the older-term entries before it
        // commit too (Figure 2 rule 5.4.2), with no client write at all.
        // commitIndex changes before the entries are applied, so wait for the applied
        // state. The commit index is saved to disk before apply, so the file is complete
        // once the values are visible here.
        waitUntil("no-op committed and applied", () ->
                node.state().getCommitIndex() == 3
                        && "1".equals(node.stateMachine().get("a"))
                        && "2".equals(node.stateMachine().get("b")),
                4000);
        assertEquals("1", node.stateMachine().get("a"));
        assertEquals("2", node.stateMachine().get("b"));
        assertNull(node.stateMachine().get("c"));
        MetadataStore.Metadata saved = new MetadataStore(tempDir.resolve("node-1")).load();
        assertEquals(3, saved.commitIndex());

        // A client write after that goes into index 4 of the same term.
        LogEntry entry = node.propose(Command.put("c", "3")).get(4, TimeUnit.SECONDS);
        assertEquals(4, entry.index());
        assertEquals(leaderTerm, entry.term());
        assertEquals(4, node.state().getCommitIndex());
        assertEquals("3", node.stateMachine().get("c"));

        // The no-op is saved in the log file like any other entry.
        List<LogEntry> onDisk = new LogStore(tempDir.resolve("node-1"), mapper).load();
        assertEquals(4, onDisk.size());
        assertEquals(Command.noop(), onDisk.get(2).command());
        assertEquals(leaderTerm, onDisk.get(2).term());
    }

    @Test
    void proposeOnFollowerThrowsNotLeaderException() throws Exception {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));

        assertThrows(NotLeaderException.class, () -> node.propose(Command.put("a", "1")));
        assertEquals(0, node.log().lastIndex());
    }

    @Test
    void writeTimesOutWhenNoMajorityAcceptsTheEntry() throws Exception {
        Function<AppendEntriesRequest, AppendEntriesResponse> neverAccept =
                request -> new AppendEntriesResponse(request.term(), false, 1);
        HttpServer peer2 = scriptedPeerServer(neverAccept);
        HttpServer peer3 = scriptedPeerServer(neverAccept);
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);

        CompletableFuture<LogEntry> future = node.propose(Command.put("a", "1"));
        ExecutionException error = assertThrows(ExecutionException.class,
                () -> future.get(3, TimeUnit.SECONDS));

        assertTrue(error.getCause() instanceof WriteTimeoutException,
                "Expected WriteTimeoutException but got " + error.getCause());
        // Entry 1 is the leader's no-op and entry 2 is the write. Neither committed.
        assertEquals(0, node.state().getCommitIndex());
        assertNull(node.stateMachine().get("a"));
        assertEquals(2, node.log().lastIndex());
        assertEquals(Command.noop(), node.log().get(1).command());
        assertEquals(Command.put("a", "1"), node.log().get(2).command());
        // The peers still answer, so the leader keeps its role.
        assertEquals(RaftRole.LEADER, node.state().getRole());
    }

    @Test
    void stopFailsPendingWritesSoRequestThreadsDoNotHang() throws Exception {
        Function<AppendEntriesRequest, AppendEntriesResponse> neverAccept =
                request -> new AppendEntriesResponse(request.term(), false, 1);
        HttpServer peer2 = scriptedPeerServer(neverAccept);
        HttpServer peer3 = scriptedPeerServer(neverAccept);
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        // Write timeout is longer than the test wait, so only shutdown can fail the write.
        RaftNode node = start(buildNode(1, 18081, peers, 800, 30_000, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);

        CompletableFuture<LogEntry> future = node.propose(Command.put("a", "1"));
        node.stop();

        ExecutionException error = assertThrows(ExecutionException.class,
                () -> future.get(3, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof NotLeaderException,
                "Expected NotLeaderException but got " + error.getCause());
        assertEquals(0, node.state().getCommitIndex(), "the uncommitted write must not be applied");
    }

    @Test
    void steppingDownFailsPendingWrites() throws Exception {
        Function<AppendEntriesRequest, AppendEntriesResponse> neverAccept =
                request -> new AppendEntriesResponse(request.term(), false, 1);
        HttpServer peer2 = scriptedPeerServer(neverAccept);
        HttpServer peer3 = scriptedPeerServer(neverAccept);
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long leaderTerm = node.state().getCurrentTerm();

        CompletableFuture<LogEntry> future = node.propose(Command.put("a", "1"));
        // A new leader of a higher term sends a heartbeat: the old leader steps down.
        AppendEntriesResponse response = node.handleAppendEntries(
                AppendEntriesRequest.heartbeat(leaderTerm + 1, 3, 0, 0, 0));

        assertTrue(response.success());
        ExecutionException error = assertThrows(ExecutionException.class,
                () -> future.get(3, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof NotLeaderException,
                "Expected NotLeaderException but got " + error.getCause());
        assertEquals(3, ((NotLeaderException) error.getCause()).leaderId());
        assertEquals(RaftRole.FOLLOWER, node.state().getRole());
    }

    @Test
    void oldLeaderStepsDownWhenHeartbeatReplyHasHigherTerm() throws Exception {
        AtomicInteger heartbeats = new AtomicInteger();
        AtomicLong peer2ReplyTerm = new AtomicLong(1);
        HttpServer peer2 = voteAndHeartbeatServer(true, heartbeats, peer2ReplyTerm);
        HttpServer peer3 = voteAndHeartbeatServer(true, heartbeats, new AtomicLong(1));
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));

        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long leaderTerm = node.state().getCurrentTerm();
        // Now one peer replies to heartbeats with a higher term.
        peer2ReplyTerm.set(leaderTerm + 50);

        // Wait for the step-down in memory. The new term is saved while the node
        // holds its lock, so stop the node before reading the file: stop waits for
        // the lock. Reading the file during a save can fail the save on Windows.
        waitUntil("node 1 steps down", () -> node.state().getRole() == RaftRole.FOLLOWER
                && node.state().getCurrentTerm() == leaderTerm + 50, 4000);
        node.stop();

        assertEquals(leaderTerm + 50, node.state().getCurrentTerm());
        assertEquals(-1, node.state().getVotedFor());
        assertEquals(-1, node.state().getLeaderId());
        assertTrue(node.state().getLeaderMatchIndex().isEmpty());
        MetadataStore.Metadata saved = new MetadataStore(tempDir.resolve("node-1")).load();
        assertEquals(leaderTerm + 50, saved.currentTerm());
    }

    @Test
    void oldLeaderStepsDownOnHigherTermAppendEntries() throws Exception {
        AtomicInteger heartbeats = new AtomicInteger();
        HttpServer peer2 = voteAndHeartbeatServer(true, heartbeats, new AtomicLong(1));
        HttpServer peer3 = voteAndHeartbeatServer(true, heartbeats, new AtomicLong(1));
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long newTerm = node.state().getCurrentTerm() + 1;

        AppendEntriesResponse response = node.handleAppendEntries(
                AppendEntriesRequest.heartbeat(newTerm, 3, 0, 0, 0));

        assertEquals(RaftRole.FOLLOWER, node.state().getRole());
        assertEquals(newTerm, node.state().getCurrentTerm());
        assertEquals(3, node.state().getLeaderId());
        assertEquals(-1, node.state().getVotedFor());
        assertTrue(response.success());
        assertTrue(node.state().getLeaderMatchIndex().isEmpty());
    }

    @Test
    void leaderStepsDownWhenItLosesMajorityContact() throws Exception {
        HttpServer peer2 = scriptedPeerServer(acceptAll());
        HttpServer peer3 = scriptedPeerServer(acceptAll());
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long leaderTerm = node.state().getCurrentTerm();
        waitUntil("no-op committed", () -> node.state().getCommitIndex() == 1, 3000);

        // Both peers disappear. The leader needs one peer for a majority (2 of 3).
        peer2.stop(0);
        peer3.stop(0);
        servers.remove(peer2);
        servers.remove(peer3);
        long stoppedAt = System.currentTimeMillis();
        CompletableFuture<LogEntry> pending = node.propose(Command.put("a", "1"));

        waitUntil("node 1 steps down", () -> node.state().getRole() == RaftRole.FOLLOWER, 3000);
        long stepDownMs = System.currentTimeMillis() - stoppedAt;

        // The pending write fails at once with NotLeaderException (no leader known).
        ExecutionException error = assertThrows(ExecutionException.class,
                () -> pending.get(2, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof NotLeaderException,
                "Expected NotLeaderException but got " + error.getCause());
        assertEquals(-1, ((NotLeaderException) error.getCause()).leaderId());
        // The step-down keeps the term and the vote. No higher term was seen.
        assertEquals(RaftRole.FOLLOWER, node.state().getRole());
        assertEquals(leaderTerm, node.state().getCurrentTerm());
        assertEquals(1, node.state().getVotedFor());
        assertEquals(-1, node.state().getLeaderId());
        assertTrue(node.state().getLeaderMatchIndex().isEmpty());
        // The uncommitted write is not applied.
        assertEquals(1, node.state().getCommitIndex());
        assertEquals(2, node.state().getLastLogIndex());
        assertNull(node.stateMachine().get("a"));
        // The window is 800 ms, so the step-down cannot be instant. The low bound
        // leaves room for test-thread delay between the last reply and the peer stop.
        assertTrue(stepDownMs >= 100, "Stepped down too early after " + stepDownMs + " ms");
    }

    @Test
    void leaderStaysLeaderWithOnePeerDownAsLongAsMajorityReplies() throws Exception {
        HttpServer peer2 = scriptedPeerServer(acceptAll());
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long leaderTerm = node.state().getCurrentTerm();
        waitUntil("no-op committed by self and peer 2", () -> node.state().getCommitIndex() == 1, 3000);

        // Peer 3 is down the whole time. Self + peer 2 is a majority (2 of 3).
        // Sleep for more than two election timeouts (800 ms each).
        Thread.sleep(1800);

        assertEquals(RaftRole.LEADER, node.state().getRole());
        assertEquals(leaderTerm, node.state().getCurrentTerm());
        assertEquals(1, node.state().getCommitIndex());
    }

    // ------------------------------------------------------------------
    // Linearizable reads (ReadIndex)
    // ------------------------------------------------------------------

    @Test
    void readIndexOnFollowerThrowsNotLeaderException() throws IOException {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, LONG_TIMEOUT_MS, null));

        assertThrows(NotLeaderException.class, node::readIndex);
    }

    @Test
    void readIndexWaitsForNoopToCommitBeforeItAnswers() throws Exception {
        // Peers reject AppendEntries until the test allows them, so the no-op entry
        // of the new leader stays uncommitted for a while.
        AtomicBoolean accept = new AtomicBoolean(false);
        Function<AppendEntriesRequest, AppendEntriesResponse> handler = request -> accept.get()
                ? acceptAll().apply(request)
                : new AppendEntriesResponse(request.term(), false, 1);
        HttpServer peer2 = scriptedPeerServer(handler);
        HttpServer peer3 = scriptedPeerServer(handler);
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        // A 1500 ms election timeout (also the check-quorum window) gives a pause in
        // the test JVM room without turning this test into a step-down test.
        RaftNode node = start(buildNode(1, 18081, peers, 1500, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 5000);
        assertEquals(0, node.state().getCommitIndex());

        CompletableFuture<Long> read = node.readIndex();
        Thread.sleep(300);
        assertFalse(read.isDone(), "Read answered before the no-op entry of this term committed");
        assertEquals(0, node.state().getCommitIndex());

        accept.set(true);
        long readIndex = read.get(3, TimeUnit.SECONDS);
        assertEquals(1, readIndex, "a leader answers a read only after its own no-op commits");
        assertEquals(1, node.state().getCommitIndex());
        assertEquals(1, node.state().getLastLogIndex());
        assertEquals(RaftRole.LEADER, node.state().getRole());
    }

    @Test
    void readIndexIsNotAnsweredWithoutMajorityAndFailsWhenLeaderStepsDown() throws Exception {
        HttpServer peer2 = scriptedPeerServer(acceptAll());
        HttpServer peer3 = scriptedPeerServer(acceptAll());
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        // Election timeout 800 ms is below the write timeout (1200 ms), so check-quorum
        // steps the leader down and fails the read before the read timeout can fire.
        RaftNode node = start(buildNode(1, 18081, peers, 800, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        waitUntil("no-op committed", () -> node.state().getCommitIndex() == 1, 3000);

        // Both peers disappear. The no-op is committed, but a read still needs a
        // majority to answer a fresh heartbeat round.
        peer2.stop(0);
        peer3.stop(0);
        servers.remove(peer2);
        servers.remove(peer3);
        CompletableFuture<Long> read = node.readIndex();

        Thread.sleep(300);
        assertFalse(read.isDone(), "Read answered without a majority");

        // Check-quorum steps the leader down after an election timeout. The read fails.
        waitUntil("node 1 steps down", () -> node.state().getRole() == RaftRole.FOLLOWER, 3000);
        ExecutionException error = assertThrows(ExecutionException.class,
                () -> read.get(2, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof NotLeaderException,
                "Expected NotLeaderException but got " + error.getCause());
        assertEquals(-1, ((NotLeaderException) error.getCause()).leaderId());
    }

    @Test
    void readIndexFailsWithTimeoutWhenMajorityDoesNotConfirmInTime() throws Exception {
        HttpServer peer2 = scriptedPeerServer(acceptAll());
        HttpServer peer3 = scriptedPeerServer(acceptAll());
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        // Write timeout (500 ms) is below the election timeout (1500 ms), so the read
        // times out before check-quorum steps the leader down.
        RaftNode node = start(buildNode(1, 18081, peers, 1500, 500, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 5000);
        waitUntil("no-op committed", () -> node.state().getCommitIndex() == 1, 3000);

        peer2.stop(0);
        peer3.stop(0);
        servers.remove(peer2);
        servers.remove(peer3);
        CompletableFuture<Long> read = node.readIndex();

        Thread.sleep(200);
        assertFalse(read.isDone(), "Read answered without a majority");

        ExecutionException error = assertThrows(ExecutionException.class,
                () -> read.get(2, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof ReadTimeoutException,
                "Expected ReadTimeoutException but got " + error.getCause());
    }

    // ------------------------------------------------------------------
    // Snapshots and log compaction
    // ------------------------------------------------------------------

    @Test
    void nodeWritesSnapshotAndTrimsLogAfterIntervalEntries() throws Exception {
        snapshotInterval = 3;
        RaftNode node = start(buildNode(1, 18081, "1@localhost:18081", 100, null));
        waitUntil("single node becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        long term = node.state().getCurrentTerm();
        waitUntil("no-op committed", () -> node.state().getCommitIndex() == 1, 2000);
        assertNull(snapshotStore(1).load(), "no snapshot before the interval is reached");

        node.propose(Command.put("a", "1")).get(2, TimeUnit.SECONDS);
        assertEquals(2, node.state().getCommitIndex());
        assertNull(snapshotStore(1).load(), "two applied entries are below the interval of 3");

        node.propose(Command.put("b", "2")).get(2, TimeUnit.SECONDS);

        // 3 entries applied (no-op + 2 puts): snapshot at index 3 and the log is trimmed.
        Snapshot snapshot = snapshotStore(1).load();
        assertNotNull(snapshot);
        assertEquals(3, snapshot.lastIncludedIndex());
        assertEquals(term, snapshot.lastIncludedTerm());
        assertEquals(Map.of("a", "1", "b", "2"), snapshot.state());
        assertEquals(3, node.state().getSnapshotIndex());
        assertEquals(3, node.log().snapshotIndex());
        assertEquals(3, node.log().lastIndex());
        assertTrue(node.log().all().isEmpty(), "trimmed log keeps no entries yet");
        assertEquals(term, node.log().termAt(3));
        assertTrue(logStore(1).load().isEmpty(), "log.jsonl is trimmed too");
        assertTrue(node.log().entriesFrom(1).isEmpty());

        // New writes continue after the snapshot index.
        node.propose(Command.put("c", "3")).get(2, TimeUnit.SECONDS);
        assertEquals(4, node.state().getCommitIndex());
        assertEquals(4, node.log().lastIndex());
        assertEquals(4, node.log().get(4).index());
        assertEquals(1, node.log().all().size());
        assertEquals(4, logStore(1).load().get(0).index());
    }

    @Test
    void restartRestoresStateFromSnapshotThenCommittedLogEntries() throws Exception {
        snapshotInterval = 3;
        RaftNode first = start(buildNode(1, 18081, "1@localhost:18081", 100, null));
        waitUntil("single node becomes leader", () -> first.state().getRole() == RaftRole.LEADER, 4000);
        waitUntil("no-op committed", () -> first.state().getCommitIndex() == 1, 2000);
        first.propose(Command.put("a", "1")).get(2, TimeUnit.SECONDS);
        first.propose(Command.put("b", "2")).get(2, TimeUnit.SECONDS);
        assertEquals(3, first.state().getSnapshotIndex());
        // Entry 4 is committed and applied but below the next snapshot (4 - 3 < 3).
        first.propose(Command.put("c", "3")).get(2, TimeUnit.SECONDS);
        assertEquals(4, first.state().getCommitIndex());
        assertEquals(3, first.state().getSnapshotIndex());
        first.stop();

        // A stale state file must not win: startup rebuilds from snapshot.json and log.jsonl.
        new StateMachineStore(tempDir.resolve("node-1"), mapper).save(Map.of("stale", "old"));

        RaftNode restarted = start(buildNode(1, 18081, "1@localhost:18081", LONG_TIMEOUT_MS, null));
        assertEquals(3, restarted.state().getSnapshotIndex());
        assertEquals(4, restarted.state().getCommitIndex());
        assertEquals(4, restarted.log().lastIndex());
        assertEquals(3, restarted.log().snapshotIndex());
        assertEquals(Map.of("a", "1", "b", "2", "c", "3"), restarted.stateMachine().snapshot());
    }

    @Test
    void restartRecoversWhenAnInstalledSnapshotIsAheadOfSavedMetadata() throws Exception {
        Path dataDir = tempDir.resolve("node-1");
        new LogStore(dataDir, mapper).rewrite(List.of(
                new LogEntry(1, 1, Command.put("old", "1")),
                new LogEntry(2, 1, Command.put("old", "2"))));
        new MetadataStore(dataDir).save(new MetadataStore.Metadata(1, 1, 2));
        // A crash during InstallSnapshot can leave snapshot.json saved at index 10
        // while metadata and log.jsonl still hold the older state.
        new SnapshotStore(dataDir, mapper).save(new Snapshot(10, 3, Map.of("a", "1", "b", "2")));

        RaftNode node = start(buildNode(1, 18081, "1@localhost:18081", LONG_TIMEOUT_MS, null));

        assertEquals(10, node.state().getSnapshotIndex());
        assertEquals(10, node.state().getCommitIndex());
        assertEquals(10, node.state().getLastLogIndex());
        assertEquals(10, node.log().lastIndex());
        assertTrue(node.log().all().isEmpty(), "old log entries below the snapshot are dropped");
        assertEquals(Map.of("a", "1", "b", "2"), node.stateMachine().snapshot());
        assertEquals(10, new MetadataStore(dataDir).load().commitIndex());
    }

    @Test
    void followerInstallsSnapshotAndKeepsCommittedStateOnStaleSnapshot() throws Exception {
        String peers = peersOf(1, "127.0.0.1:" + closedPort(), 2, "localhost:18082", 3, "127.0.0.1:" + closedPort());
        List<LogEntry> oldLog = List.of(
                new LogEntry(1, 1, Command.put("old", "1")),
                new LogEntry(2, 1, Command.put("old", "2")),
                new LogEntry(3, 1, Command.put("old", "3")));
        RaftNode follower = start(buildNode(2, 18082, peers, LONG_TIMEOUT_MS, oldLog));
        // Commit the old entries on the follower so its state machine holds them.
        AppendEntriesResponse oldCommit = follower.handleAppendEntries(new AppendEntriesRequest(
                1, 1, 2, 1, List.of(new LogEntry(3, 1, Command.put("old", "3"))), 3));
        assertTrue(oldCommit.success());
        assertEquals("3", follower.stateMachine().get("old"));

        InstallSnapshotRequest request = new InstallSnapshotRequest(5, 1, 10, 3, Map.of("a", "1", "b", "2"));
        assertEquals(new InstallSnapshotResponse(5, true), follower.handleInstallSnapshot(request));

        assertEquals(5, follower.state().getCurrentTerm());
        assertEquals(1, follower.state().getLeaderId());
        assertEquals(10, follower.state().getSnapshotIndex());
        assertEquals(10, follower.state().getCommitIndex());
        assertEquals(10, follower.state().getLastLogIndex());
        assertEquals(10, follower.log().snapshotIndex());
        assertEquals(3, follower.log().termAt(10));
        assertTrue(follower.log().all().isEmpty(), "old log entries are dropped when the term does not match");
        assertEquals(Map.of("a", "1", "b", "2"), follower.stateMachine().snapshot());
        assertEquals(Map.of("a", "1", "b", "2"), snapshotStore(2).load().state());
        assertEquals(10, new MetadataStore(tempDir.resolve("node-2")).load().commitIndex());
        assertTrue(logStore(2).load().isEmpty(), "log.jsonl is trimmed too");

        // Entries after the snapshot are appended and committed normally.
        AppendEntriesResponse appended = follower.handleAppendEntries(new AppendEntriesRequest(
                5, 1, 10, 3, List.of(new LogEntry(11, 5, Command.put("c", "3"))), 11));
        assertTrue(appended.success());
        assertEquals(11, follower.state().getCommitIndex());
        assertEquals(Map.of("a", "1", "b", "2", "c", "3"), follower.stateMachine().snapshot());

        // A stale snapshot (index at or below what we already have) must not roll state back.
        InstallSnapshotResponse stale = follower.handleInstallSnapshot(
                new InstallSnapshotRequest(5, 1, 8, 2, Map.of("old", "state")));
        assertTrue(stale.success());
        assertEquals(10, follower.log().snapshotIndex());
        assertEquals(11, follower.state().getCommitIndex());
        assertEquals(Map.of("a", "1", "b", "2", "c", "3"), follower.stateMachine().snapshot());

        // A snapshot with an older term is rejected.
        InstallSnapshotResponse oldTerm = follower.handleInstallSnapshot(
                new InstallSnapshotRequest(4, 1, 12, 4, Map.of("x", "1")));
        assertFalse(oldTerm.success());
        assertEquals(5, oldTerm.term(), "the reply carries our current term");
        assertEquals(10, follower.state().getSnapshotIndex());
    }

    @Test
    void leaderSendsSnapshotToPeerBehindCompactedLog() throws Exception {
        List<InstallSnapshotRequest> snapshots = new CopyOnWriteArrayList<>();
        AtomicBoolean installed = new AtomicBoolean(false);
        HttpServer peer3 = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        peer3.createContext("/raft/request-vote", exchange -> {
            RequestVoteRequest request = mapper.readValue(
                    exchange.getRequestBody().readAllBytes(), RequestVoteRequest.class);
            replyJson(exchange, "{\"term\":" + request.term() + ",\"voteGranted\":true}");
        });
        peer3.createContext("/raft/append-entries", exchange -> {
            AppendEntriesRequest request = mapper.readValue(
                    exchange.getRequestBody().readAllBytes(), AppendEntriesRequest.class);
            AppendEntriesResponse response = installed.get()
                    ? new AppendEntriesResponse(request.term(), true, -1)
                    : new AppendEntriesResponse(request.term(), false, 1);
            replyJson(exchange, mapper.writeValueAsString(response));
        });
        peer3.createContext("/raft/install-snapshot", exchange -> {
            InstallSnapshotRequest request = mapper.readValue(
                    exchange.getRequestBody().readAllBytes(), InstallSnapshotRequest.class);
            snapshots.add(request);
            installed.set(true);
            replyJson(exchange, mapper.writeValueAsString(new InstallSnapshotResponse(request.term(), true)));
        });
        peer3.start();
        servers.add(peer3);
        HttpServer peer2 = scriptedPeerServer(acceptAll());

        snapshotInterval = 3;
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        // A wide election timeout keeps a pause in the test JVM from forcing a new election.
        RaftNode node = start(buildNode(1, 18081, peers, 2000, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        waitUntil("no-op committed", () -> node.state().getCommitIndex() == 1, 3000);
        node.propose(Command.put("a", "1")).get(2, TimeUnit.SECONDS);
        node.propose(Command.put("b", "2")).get(2, TimeUnit.SECONDS);
        // 3 entries applied: the leader snapshot is at index 3 and its log is empty.
        // The write future completes during apply, just before the snapshot is written under the same lock.
        waitUntil("leader snapshot at 3", () -> node.state().getSnapshotIndex() == 3, 2000);
        assertTrue(node.log().all().isEmpty());

        // Peer 3 never accepted the entries, so the leader sends the snapshot instead.
        waitUntil("leader sent a snapshot to peer 3", () -> !snapshots.isEmpty(), 3000);
        InstallSnapshotRequest sent = snapshots.get(0);
        assertEquals(3, sent.lastIncludedIndex());
        assertEquals(node.log().termAt(3), sent.lastIncludedTerm());
        assertEquals(Map.of("a", "1", "b", "2"), sent.state());
        waitUntil("peer 3 matched the snapshot index",
                () -> node.state().getLeaderMatchIndex().getOrDefault(3, 0L) == 3L, 3000);
        assertEquals(RaftRole.LEADER, node.state().getRole());
    }

    @Test
    void leaderSendsSnapshotStateAtSnapshotIndexNotLaterAppliedState() throws Exception {
        List<InstallSnapshotRequest> snapshots = new CopyOnWriteArrayList<>();
        HttpServer peer3 = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        peer3.createContext("/raft/request-vote", exchange -> {
            exchange.getRequestBody().readAllBytes();
            replyJson(exchange, "{\"term\":1,\"voteGranted\":false}");
        });
        peer3.createContext("/raft/append-entries", exchange -> {
            AppendEntriesRequest request = mapper.readValue(
                    exchange.getRequestBody().readAllBytes(), AppendEntriesRequest.class);
            replyJson(exchange, mapper.writeValueAsString(
                    new AppendEntriesResponse(request.term(), false, 1)));
        });
        peer3.createContext("/raft/install-snapshot", exchange -> {
            InstallSnapshotRequest request = mapper.readValue(
                    exchange.getRequestBody().readAllBytes(), InstallSnapshotRequest.class);
            snapshots.add(request);
            replyJson(exchange, mapper.writeValueAsString(new InstallSnapshotResponse(request.term(), true)));
        });
        peer3.start();
        servers.add(peer3);
        HttpServer peer2 = scriptedPeerServer(acceptAll());

        snapshotInterval = 3;
        String peers = peersOf(1, "localhost:18081", 2, addressOf(peer2), 3, addressOf(peer3));
        RaftNode node = start(buildNode(1, 18081, peers, 2000, null));
        waitUntil("node 1 becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        waitUntil("no-op committed", () -> node.state().getCommitIndex() == 1, 3000);
        node.propose(Command.put("a", "1")).get(2, TimeUnit.SECONDS);
        node.propose(Command.put("b", "2")).get(2, TimeUnit.SECONDS);
        // Snapshot at index 3 with state {a, b}; the log is trimmed up to 3.
        waitUntil("leader snapshot at 3", () -> node.state().getSnapshotIndex() == 3, 2000);
        // Entry 4 is committed and applied, but the next snapshot is not due yet.
        node.propose(Command.put("c", "3")).get(2, TimeUnit.SECONDS);
        assertEquals(4, node.state().getCommitIndex());
        assertEquals(3, node.state().getSnapshotIndex());
        assertEquals(Map.of("a", "1", "b", "2", "c", "3"), node.stateMachine().snapshot());

        // Peer 3 keeps rejecting AppendEntries, so the leader keeps sending snapshots.
        int before = snapshots.size();
        waitUntil("leader sent more snapshots after entry 4 was applied",
                () -> snapshots.size() >= before + 3, 4000);
        assertFalse(snapshots.isEmpty());
        for (InstallSnapshotRequest sent : snapshots) {
            assertEquals(3, sent.lastIncludedIndex());
            assertEquals(Map.of("a", "1", "b", "2"), sent.state(),
                    "snapshot at index 3 must carry the state at index 3, not later applied entries");
        }
    }

    @Test
    void staleElectionTimerDoesNotStartAnElectionAfterALateHeartbeat() throws Exception {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = buildNode(1, 18081, peers, 300, null);
        node.start();
        startedNodes.add(node);

        // Hold the Raft lock while the election timer fires. The timer task starts and
        // waits for the lock. A heartbeat that resets the timer is handled before the
        // lock is released, so the waiting task is stale when it finally runs.
        Field lockField = RaftNode.class.getDeclaredField("lock");
        lockField.setAccessible(true);
        Object lock = lockField.get(node);
        synchronized (lock) {
            Thread.sleep(500);
            AppendEntriesResponse response = node.handleAppendEntries(
                    AppendEntriesRequest.heartbeat(1, 2, 0, 0, 0));
            assertTrue(response.success());
        }
        Thread.sleep(100);

        assertEquals(RaftRole.FOLLOWER, node.state().getRole(),
                "a stale timer task must not start an election after a valid heartbeat");
        assertEquals(1, node.state().getCurrentTerm(), "term must not grow without an election");
        assertEquals(2, node.state().getLeaderId());
        assertEquals(-1, node.state().getVotedFor(), "a higher term clears the vote");
    }

    @Test
    void candidateWithoutMajorityStaysCandidateAndRetriesWithNewTerm() throws Exception {
        String peers = peersOf(1, "localhost:18081", 2, "127.0.0.1:" + closedPort(), 3, "127.0.0.1:" + closedPort());
        RaftNode node = start(buildNode(1, 18081, peers, 120, null));

        waitUntil("node 1 retries with a higher term", () -> node.state().getCurrentTerm() >= 2, 4000);

        assertEquals(RaftRole.CANDIDATE, node.state().getRole());
        assertEquals(-1, node.state().getLeaderId());
        assertEquals(1, node.state().getVotedFor());
    }
}
