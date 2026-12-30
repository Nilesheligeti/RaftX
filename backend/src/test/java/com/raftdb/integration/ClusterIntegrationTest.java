package com.raftdb.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.RaftDbApplication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * End-to-end tests with three real nodes. Each node is a full Spring Boot
 * application with its own HTTP port, data folder and timers. The nodes talk
 * to each other over HTTP, exactly as in a real run.
 *
 * The tests use short timings (heartbeat 100 ms, election timeout 1000-1500 ms)
 * and random free ports, so they do not fight with a cluster on 8081-8083.
 * The election timeout is also the leader majority-contact window. It is wide
 * enough that a pause in this test JVM does not make a healthy leader step down.
 */
class ClusterIntegrationTest {

    private static final int NODE_COUNT = 3;
    private static final long START_TIMEOUT_MS = 30_000;
    private static final long WAIT_TIMEOUT_MS = 15_000;

    /** Snapshot interval passed to the nodes. Tests lower it to trigger snapshots quickly. */
    private long snapshotInterval = 100;

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();
    /** port[id] is the HTTP port of node id (1, 2 or 3). */
    private final int[] port = new int[NODE_COUNT + 1];
    private final Map<Integer, Path> dataDirs = new HashMap<>();
    /** Running Spring context of each node, by node id. */
    private final Map<Integer, ConfigurableApplicationContext> contexts = new HashMap<>();

    @BeforeEach
    void choosePortsAndDataDirs() throws IOException {
        for (int id = 1; id <= NODE_COUNT; id++) {
            dataDirs.put(id, tempDir.resolve("node-" + id));
        }
        // Keep all three sockets open while reading the ports, so the three ports are distinct.
        try (ServerSocket first = new ServerSocket(0);
             ServerSocket second = new ServerSocket(0);
             ServerSocket third = new ServerSocket(0)) {
            port[1] = first.getLocalPort();
            port[2] = second.getLocalPort();
            port[3] = third.getLocalPort();
        }
    }

    @AfterEach
    void stopAllNodes() {
        for (Integer id : new ArrayList<>(contexts.keySet())) {
            ConfigurableApplicationContext context = contexts.remove(id);
            if (context != null) {
                context.close();
            }
        }
    }

    // ------------------------------------------------------------------
    // Tests
    // ------------------------------------------------------------------

    @Test
    void threeNodesElectOneLeaderAndCommitAWrite() throws Exception {
        startCluster();
        int leaderId = waitForSingleLeader(List.of(1, 2, 3), 0, START_TIMEOUT_MS);
        int leaderPort = port[leaderId];
        long leaderTerm = statusOrNull(leaderPort).path("currentTerm").asLong();

        // The two other nodes are followers of the same term and know the leader.
        for (int id = 1; id <= NODE_COUNT; id++) {
            if (id == leaderId) {
                continue;
            }
            int nodePort = port[id];
            waitUntil("node " + id + " follows node " + leaderId, () -> {
                JsonNode s = statusOrNull(nodePort);
                return s != null
                        && "FOLLOWER".equals(s.path("role").asText())
                        && s.path("leaderId").asInt() == leaderId
                        && s.path("currentTerm").asLong() == leaderTerm;
            }, WAIT_TIMEOUT_MS);
        }

        // The new leader added a NOOP entry at index 1. It commits with no client write.
        waitUntil("no-op entry committed", () -> {
            JsonNode s = statusOrNull(leaderPort);
            return s != null
                    && s.path("lastLogIndex").asLong() == 1
                    && s.path("commitIndex").asLong() == 1;
        }, WAIT_TIMEOUT_MS);

        // Write through a follower. It must forward the write to the leader.
        int followerId = leaderId == 1 ? 2 : 1;
        Reply put = put(port[followerId], "name", "raft");
        assertEquals(200, put.status(), "PUT via follower: " + put.body());
        JsonNode putBody = mapper.readTree(put.body());
        assertEquals(2, putBody.path("index").asLong(), "write goes after the no-op");
        assertEquals(leaderTerm, putBody.path("term").asLong());

        // Linearizable read through the node that did not take the write. If that
        // node is a follower, it forwards the read to the leader, so a lagging
        // local state machine cannot return an old value.
        int readNodeId = 1;
        while (readNodeId == leaderId || readNodeId == followerId) {
            readNodeId++;
        }
        Reply consistent = get(port[readNodeId], "/kv/name?consistent=true");
        assertEquals(200, consistent.status(), "consistent GET: " + consistent.body());
        assertEquals("raft", mapper.readTree(consistent.body()).path("value").asText());

        // All three nodes commit and apply the write.
        for (int id = 1; id <= NODE_COUNT; id++) {
            int nodePort = port[id];
            waitUntil("node " + id + " has name=raft", () -> valueIs(nodePort, "name", "raft"), WAIT_TIMEOUT_MS);
        }
        for (int id = 1; id <= NODE_COUNT; id++) {
            JsonNode s = statusOrNull(port[id]);
            assertEquals(2, s.path("lastLogIndex").asLong(), "node " + id + " lastLogIndex");
            assertEquals(2, s.path("commitIndex").asLong(), "node " + id + " commitIndex");
        }

        // DELETE removes the key on every node.
        Reply delete = delete(leaderPort, "name");
        assertEquals(200, delete.status(), "DELETE: " + delete.body());
        assertEquals(3, mapper.readTree(delete.body()).path("index").asLong());
        // A linearizable read right after the delete sees the key as gone.
        Reply consistentGone = get(port[readNodeId], "/kv/name?consistent=true");
        assertEquals(404, consistentGone.status(), "consistent GET after DELETE: " + consistentGone.body());
        for (int id = 1; id <= NODE_COUNT; id++) {
            int nodePort = port[id];
            waitUntil("node " + id + " removed name", () -> get(nodePort, "/kv/name").status() == 404,
                    WAIT_TIMEOUT_MS);
        }
    }

    @Test
    void leaderFailoverKeepsCommittedDataAndOldLeaderCatchesUp() throws Exception {
        startCluster();
        int oldLeaderId = waitForSingleLeader(List.of(1, 2, 3), 0, START_TIMEOUT_MS);
        int oldLeaderPort = port[oldLeaderId];
        long oldTerm = statusOrNull(oldLeaderPort).path("currentTerm").asLong();

        // Two committed writes before the failover (after the no-op at index 1).
        assertEquals(200, put(oldLeaderPort, "k1", "one").status());
        assertEquals(200, put(oldLeaderPort, "k2", "two").status());
        for (int id = 1; id <= NODE_COUNT; id++) {
            int nodePort = port[id];
            waitUntil("node " + id + " has both keys", () ->
                    valueIs(nodePort, "k1", "one") && valueIs(nodePort, "k2", "two"), WAIT_TIMEOUT_MS);
        }
        JsonNode before = statusOrNull(oldLeaderPort);
        assertEquals(3, before.path("lastLogIndex").asLong(), "no-op + 2 writes");
        assertEquals(3, before.path("commitIndex").asLong(), "no-op + 2 writes");

        // Kill the leader: closing its context stops its HTTP server and Raft node.
        stopNode(oldLeaderId);
        List<Integer> alive = new ArrayList<>();
        for (int id = 1; id <= NODE_COUNT; id++) {
            if (id != oldLeaderId) {
                alive.add(id);
            }
        }
        int newLeaderId = waitForSingleLeader(alive, oldTerm, WAIT_TIMEOUT_MS);
        int newLeaderPort = port[newLeaderId];
        long newTerm = statusOrNull(newLeaderPort).path("currentTerm").asLong();
        assertTrue(newTerm > oldTerm, "new term " + newTerm + " must be higher than " + oldTerm);

        // The other live node follows the new leader.
        int otherAliveId = alive.get(0) == newLeaderId ? alive.get(1) : alive.get(0);
        int otherAlivePort = port[otherAliveId];
        waitUntil("node " + otherAliveId + " follows node " + newLeaderId, () -> {
            JsonNode s = statusOrNull(otherAlivePort);
            return s != null
                    && "FOLLOWER".equals(s.path("role").asText())
                    && s.path("leaderId").asInt() == newLeaderId;
        }, WAIT_TIMEOUT_MS);

        // Writes after the failover: one to the new leader, one through the follower.
        Reply putK3 = put(newLeaderPort, "k3", "three");
        assertEquals(200, putK3.status(), "PUT k3 after failover: " + putK3.body());
        Reply putK1 = put(otherAlivePort, "k1", "one-updated");
        assertEquals(200, putK1.status(), "PUT k1 via follower after failover: " + putK1.body());
        long k3Index = mapper.readTree(putK3.body()).path("index").asLong();
        long lastIndex = mapper.readTree(putK1.body()).path("index").asLong();
        assertEquals(k3Index + 1, lastIndex, "the two writes take two log positions");

        // Both live nodes keep the old data and apply the new data.
        for (int id : alive) {
            int nodePort = port[id];
            waitUntil("live node " + id + " has all three keys", () -> valueIs(nodePort, "k1", "one-updated")
                    && valueIs(nodePort, "k2", "two")
                    && valueIs(nodePort, "k3", "three"), WAIT_TIMEOUT_MS);
            JsonNode s = statusOrNull(nodePort);
            assertEquals(lastIndex, s.path("lastLogIndex").asLong(), "live node " + id + " lastLogIndex");
            assertEquals(lastIndex, s.path("commitIndex").asLong(), "live node " + id + " commitIndex");
        }

        // Restart the old leader from the same data folder.
        startNode(oldLeaderId);
        int restartedPort = port[oldLeaderId];
        waitUntil("restarted old leader caught up as follower", () -> {
            JsonNode s = statusOrNull(restartedPort);
            return s != null
                    && "FOLLOWER".equals(s.path("role").asText())
                    && s.path("leaderId").asInt() == newLeaderId
                    && s.path("lastLogIndex").asLong() == lastIndex
                    && s.path("commitIndex").asLong() == lastIndex;
        }, WAIT_TIMEOUT_MS);

        // All three nodes agree on the log position and on every committed value.
        for (int id = 1; id <= NODE_COUNT; id++) {
            int nodePort = port[id];
            waitUntil("node " + id + " serves all values", () -> valueIs(nodePort, "k1", "one-updated")
                    && valueIs(nodePort, "k2", "two")
                    && valueIs(nodePort, "k3", "three"), WAIT_TIMEOUT_MS);
            JsonNode s = statusOrNull(nodePort);
            assertEquals(lastIndex, s.path("lastLogIndex").asLong(), "node " + id + " lastLogIndex");
            assertEquals(lastIndex, s.path("commitIndex").asLong(), "node " + id + " commitIndex");
        }
    }

    @Test
    void consensusEventsRecordElectionReplicationFailoverAndReconnect() throws Exception {
        startCluster();
        int oldLeaderId = waitForSingleLeader(List.of(1, 2, 3), 0, START_TIMEOUT_MS);
        int oldLeaderPort = port[oldLeaderId];

        waitUntil("all nodes committed a stable leader entry and journaled it", () -> {
            JsonNode leader = statusOrNull(oldLeaderPort);
            if (leader == null || !"LEADER".equals(leader.path("role").asText())) {
                return false;
            }
            long leaderTerm = leader.path("currentTerm").asLong();
            long index = leader.path("lastLogIndex").asLong();
            if (leaderTerm < 1 || index < 1
                    || leader.path("commitIndex").asLong() != index
                    || !hasEventWhere(leader, "LOG_REPLICATION_PROGRESS", "matchIndex", index)
                    || matchEvent(leader, "LEADER_ELECTED",
                            event -> event.path("term").asLong() == leaderTerm
                                    && event.path("details").path("leaderId").asInt() == oldLeaderId
                                    && event.path("details").path("noopIndex").asLong() == index) == null) {
                return false;
            }
            for (int id = 1; id <= NODE_COUNT; id++) {
                JsonNode s = statusOrNull(port[id]);
                if (s == null
                        || s.path("currentTerm").asLong() != leaderTerm
                        || s.path("lastLogIndex").asLong() != index
                        || s.path("commitIndex").asLong() != index
                        || !hasEventWhere(s, "COMMIT_INDEX_ADVANCED", "commitIndex", index)) {
                    return false;
                }
                if (id == oldLeaderId) {
                    if (!hasEvent(s, "APPEND_ENTRIES_RESPONSE")) {
                        return false;
                    }
                } else if (!"FOLLOWER".equals(s.path("role").asText())
                        || s.path("leaderId").asInt() != oldLeaderId
                        || !hasEvent(s, "APPEND_ENTRIES_RECEIVED")
                        || matchEvent(s, "FOLLOWER_LOG_SYNCED",
                                event -> event.path("term").asLong() == leaderTerm
                                        && event.path("details").path("leaderId").asInt() == oldLeaderId
                                        && event.path("details").path("lastLogIndex").asLong() == index) == null) {
                    return false;
                }
            }
            return true;
        }, WAIT_TIMEOUT_MS);

        JsonNode oldLeader = statusOrNull(oldLeaderPort);
        long oldTerm = oldLeader.path("currentTerm").asLong();
        long baseIndex = oldLeader.path("lastLogIndex").asLong();
        assertValidEventJournal(oldLeader);
        for (String type : List.of(
                "NODE_STARTED", "ELECTION_TIMEOUT", "ELECTION_STARTED",
                "VOTE_REQUEST_SENT", "VOTE_REQUEST_RESPONSE", "VOTE_COUNT_UPDATED",
                "LEADER_ELECTED", "APPEND_ENTRIES_SENT", "APPEND_ENTRIES_RESPONSE",
                "LOG_REPLICATION_PROGRESS", "COMMIT_INDEX_ADVANCED")) {
            assertTrue(hasEvent(oldLeader, type),
                    "leader event journal must include " + type + ": " + oldLeader.path("events"));
        }
        assertTrue(eventIndex(oldLeader, "ELECTION_TIMEOUT") < eventIndex(oldLeader, "ELECTION_STARTED"),
                "election timeout must precede election start");
        JsonNode elected = matchEvent(oldLeader, "LEADER_ELECTED",
                event -> event.path("term").asLong() == oldTerm
                        && event.path("details").path("leaderId").asInt() == oldLeaderId
                        && event.path("details").path("noopIndex").asLong() == baseIndex);
        assertTrue(elected != null, "leader must journal the election at its current term: "
                + oldLeader.path("events"));
        assertEquals(oldLeaderId, elected.path("details").path("leaderId").asInt());
        assertTrue(elected.path("details").path("votes").asInt() >= 2);
        assertEquals(2, elected.path("details").path("quorum").asInt());

        for (int id = 1; id <= NODE_COUNT; id++) {
            JsonNode s = statusOrNull(port[id]);
            assertValidEventJournal(s);
            assertTrue(hasEvent(s, "NODE_STARTED"));
        }

        Reply put = put(oldLeaderPort, "events-key", "events-value");
        assertEquals(200, put.status(), "PUT events-key: " + put.body());
        long writtenIndex = mapper.readTree(put.body()).path("index").asLong();
        assertEquals(baseIndex + 1, writtenIndex, "client write follows the committed leader entry");
        waitUntil("all nodes committed and journaled entry " + writtenIndex, () -> {
            for (int id = 1; id <= NODE_COUNT; id++) {
                JsonNode s = statusOrNull(port[id]);
                if (s == null
                        || s.path("commitIndex").asLong() != writtenIndex
                        || s.path("lastLogIndex").asLong() != writtenIndex
                        || !hasEventWhere(s, "COMMIT_INDEX_ADVANCED", "commitIndex", writtenIndex)) {
                    return false;
                }
                if (id == oldLeaderId) {
                    if (!hasEventWhere(s, "LOG_REPLICATION_PROGRESS", "matchIndex", writtenIndex)) {
                        return false;
                    }
                } else if (!hasEventWhere(s, "FOLLOWER_LOG_SYNCED", "lastLogIndex", writtenIndex)) {
                    return false;
                }
            }
            return true;
        }, WAIT_TIMEOUT_MS);

        String oldBootId = statusOrNull(oldLeaderPort).path("bootId").asText();
        stopNode(oldLeaderId);
        List<Integer> alive = new ArrayList<>();
        for (int id = 1; id <= NODE_COUNT; id++) {
            if (id != oldLeaderId) {
                alive.add(id);
            }
        }
        int newLeaderId = waitForSingleLeader(alive, oldTerm, WAIT_TIMEOUT_MS);
        int newLeaderPort = port[newLeaderId];
        long newTerm = statusOrNull(newLeaderPort).path("currentTerm").asLong();
        assertTrue(newTerm > oldTerm, "new leader term must be above " + oldTerm);

        waitUntil("new leader journaled its election", () -> {
            JsonNode s = statusOrNull(newLeaderPort);
            return s != null && matchEvent(s, "LEADER_ELECTED",
                    event -> event.path("term").asLong() == newTerm
                            && event.path("details").path("leaderId").asInt() == newLeaderId) != null;
        }, WAIT_TIMEOUT_MS);
        JsonNode newLeader = statusOrNull(newLeaderPort);
        assertValidEventJournal(newLeader);
        assertTrue(hasEvent(newLeader, "ELECTION_TIMEOUT"), "new election needs an election timeout");
        boolean timeoutReportedOldLeader = false;
        for (int id : alive) {
            JsonNode s = statusOrNull(port[id]);
            if (s != null && matchEvent(s, "ELECTION_TIMEOUT",
                    event -> event.path("term").asLong() == oldTerm
                            && event.path("details").path("previousLeaderId").asInt() == oldLeaderId) != null) {
                timeoutReportedOldLeader = true;
            }
        }
        assertTrue(timeoutReportedOldLeader,
                "an election timeout must report the failed old leader Node " + oldLeaderId);
        for (String type : List.of(
                "ELECTION_STARTED", "VOTE_REQUEST_SENT", "VOTE_REQUEST_RESPONSE",
                "VOTE_COUNT_UPDATED", "LEADER_ELECTED")) {
            assertTrue(hasEventAtTerm(newLeader, type, newTerm),
                    "new leader must journal " + type + " for term " + newTerm + ": " + newLeader.path("events"));
        }
        JsonNode newLeaderNoop = matchEvent(newLeader, "LEADER_ELECTED",
                event -> event.path("term").asLong() == newTerm);
        assertTrue(newLeaderNoop != null, "new leader must journal LEADER_ELECTED");
        long newNoopIndex = newLeaderNoop.path("details").path("noopIndex").asLong();
        assertEquals(baseIndex + 2, newNoopIndex,
                "new leader appends its no-op after the two committed entries");

        waitUntil("new leader journaled no reply from the stopped old leader", () -> {
            JsonNode s = statusOrNull(newLeaderPort);
            return s != null && matchEvent(s, "APPEND_ENTRIES_RESPONSE",
                    event -> event.path("details").path("peerId").asInt() == oldLeaderId
                            && "NO_REPLY".equals(event.path("details").path("outcome").asText())) != null;
        }, WAIT_TIMEOUT_MS);

        // Write while the old leader is down, so it must actually synchronize after restart.
        Reply afterFailover = put(newLeaderPort, "events-after", "after");
        assertEquals(200, afterFailover.status(), "PUT after failover: " + afterFailover.body());
        long afterIndex = mapper.readTree(afterFailover.body()).path("index").asLong();
        assertEquals(newNoopIndex + 1, afterIndex, "new write follows the new leader no-op");
        for (int id : alive) {
            int nodePort = port[id];
            waitUntil("live node " + id + " committed entry " + afterIndex, () -> {
                JsonNode s = statusOrNull(nodePort);
                return s != null && s.path("commitIndex").asLong() == afterIndex
                        && hasEventWhere(s, "COMMIT_INDEX_ADVANCED", "commitIndex", afterIndex);
            }, WAIT_TIMEOUT_MS);
        }

        startNode(oldLeaderId);
        waitUntil("restarted old leader reconnected and journaled its sync", () -> {
            JsonNode s = statusOrNull(oldLeaderPort);
            if (s == null
                    || !"FOLLOWER".equals(s.path("role").asText())
                    || s.path("leaderId").asInt() != newLeaderId
                    || s.path("lastLogIndex").asLong() != afterIndex
                    || s.path("commitIndex").asLong() != afterIndex) {
                return false;
            }
            return hasEvent(s, "APPEND_ENTRIES_RECEIVED")
                    && hasEventWhere(s, "FOLLOWER_LOG_SYNCED", "lastLogIndex", afterIndex)
                    && hasEventWhere(s, "COMMIT_INDEX_ADVANCED", "commitIndex", afterIndex);
        }, WAIT_TIMEOUT_MS);

        JsonNode restarted = statusOrNull(oldLeaderPort);
        assertValidEventJournal(restarted);
        assertNotEquals(oldBootId, restarted.path("bootId").asText(),
                "a restarted node process must get a new boot id");
        assertEquals(1, restarted.path("events").get(0).path("seq").asLong());
        assertEquals("NODE_STARTED", restarted.path("events").get(0).path("type").asText());

        waitUntil("new leader journaled the recovered AppendEntries reply", () -> {
            JsonNode s = statusOrNull(newLeaderPort);
            return s != null && matchEvent(s, "APPEND_ENTRIES_RESPONSE",
                    event -> event.path("details").path("peerId").asInt() == oldLeaderId
                            && event.path("details").path("recovered").asBoolean()) != null;
        }, WAIT_TIMEOUT_MS);

        for (int id = 1; id <= NODE_COUNT; id++) {
            JsonNode s = statusOrNull(port[id]);
            assertValidEventJournal(s);
            assertEquals(afterIndex, s.path("commitIndex").asLong(), "node " + id + " commitIndex");
            assertTrue(hasEventWhere(s, "COMMIT_INDEX_ADVANCED", "commitIndex", afterIndex),
                    "node " + id + " must journal entry " + afterIndex + " commit");
        }
    }

    @Test
    void snapshotsTrimLogsAndRestartedNodesRestoreFromThem() throws Exception {
        snapshotInterval = 3;
        startCluster();
        int leaderId = waitForSingleLeader(List.of(1, 2, 3), 0, START_TIMEOUT_MS);
        int leaderPort = port[leaderId];
        waitUntil("no-op committed", () -> {
            JsonNode s = statusOrNull(leaderPort);
            return s != null && s.path("commitIndex").asLong() == 1 && "LEADER".equals(s.path("role").asText());
        }, WAIT_TIMEOUT_MS);

        // 5 writes -> commit index 6 -> each node snapshots at 6 (interval 3) and trims its log.
        for (int i = 1; i <= 5; i++) {
            Reply put = put(leaderPort, "k" + i, "v" + i);
            assertEquals(200, put.status(), "PUT k" + i + ": " + put.body());
        }
        for (int id = 1; id <= NODE_COUNT; id++) {
            int nodePort = port[id];
            waitUntil("node " + id + " snapshot at 6", () -> {
                JsonNode s = statusOrNull(nodePort);
                return s != null && s.path("commitIndex").asLong() == 6
                        && s.path("snapshotIndex").asLong() == 6
                        && s.path("lastLogIndex").asLong() == 6;
            }, WAIT_TIMEOUT_MS);
        }

        // Stop a follower. The live nodes write 3 more keys: commit 9, snapshot 9 on the live nodes.
        int stoppedId = leaderId == 2 ? 1 : 2;
        String stoppedBootId = statusOrNull(port[stoppedId]).path("bootId").asText();
        stopNode(stoppedId);
        for (int i = 6; i <= 8; i++) {
            Reply put = put(leaderPort, "k" + i, "v" + i);
            assertEquals(200, put.status(), "PUT k" + i + ": " + put.body());
        }
        for (int id = 1; id <= NODE_COUNT; id++) {
            if (id == stoppedId) {
                continue;
            }
            int nodePort = port[id];
            waitUntil("node " + id + " snapshot at 9", () -> {
                JsonNode s = statusOrNull(nodePort);
                return s != null && s.path("commitIndex").asLong() == 9
                        && s.path("snapshotIndex").asLong() == 9
                        && s.path("lastLogIndex").asLong() == 9;
            }, WAIT_TIMEOUT_MS);
        }

        // Restart the stopped follower. Its log ends at snapshot 6, so the leader sends its snapshot at 9.
        startNode(stoppedId);
        int restartedPort = port[stoppedId];
        waitUntil("restarted node caught up to snapshot 9 and journaled it", () -> {
            JsonNode s = statusOrNull(restartedPort);
            return s != null && s.path("commitIndex").asLong() == 9
                    && s.path("snapshotIndex").asLong() == 9
                    && s.path("lastLogIndex").asLong() == 9
                    && hasEventWhere(s, "SNAPSHOT_INSTALLED", "snapshotIndex", 9);
        }, WAIT_TIMEOUT_MS);
        JsonNode restartedAfterSnapshot = statusOrNull(restartedPort);
        assertValidEventJournal(restartedAfterSnapshot);
        assertNotEquals(stoppedBootId, restartedAfterSnapshot.path("bootId").asText());
        JsonNode leaderAfterSnapshot = statusOrNull(leaderPort);
        assertTrue(leaderAfterSnapshot != null, "leader must still answer status");
        assertTrue(hasEventWhere(leaderAfterSnapshot, "SNAPSHOT_SENT", "snapshotIndex", 9),
                "leader must journal the snapshot it sent to the reconnecting follower");
        Reply read = get(restartedPort, "/kv/k8");
        assertEquals(200, read.status(), "GET k8 on restarted node: " + read.body());
        assertEquals("v8", mapper.readTree(read.body()).path("value").asText());
        Reply consistent = get(restartedPort, "/kv/k1?consistent=true");
        assertEquals(200, consistent.status(), "consistent GET k1: " + consistent.body());
        assertEquals("v1", mapper.readTree(consistent.body()).path("value").asText());

        // Restart it again: it must rebuild its state from its own snapshot and log.
        stopNode(stoppedId);
        startNode(stoppedId);
        waitUntil("restarted node loaded snapshot 9", () -> {
            JsonNode s = statusOrNull(restartedPort);
            return s != null && s.path("snapshotIndex").asLong() == 9
                    && s.path("commitIndex").asLong() == 9
                    && s.path("lastLogIndex").asLong() == 9;
        }, WAIT_TIMEOUT_MS);
        Reply local = get(restartedPort, "/kv/k5");
        assertEquals(200, local.status(), "local GET k5 after restore: " + local.body());
        assertEquals("v5", mapper.readTree(local.body()).path("value").asText());
        Reply missing = get(restartedPort, "/kv/never-written");
        assertEquals(404, missing.status(), "missing key after restore: " + missing.body());
    }

    @Test
    void quorumLossBlocksWritesAndRecoveryRestoresService() throws Exception {
        startCluster();
        int originalLeaderId = waitForSingleLeader(List.of(1, 2, 3), 0, START_TIMEOUT_MS);
        int originalLeaderPort = port[originalLeaderId];
        waitUntil("no-op committed", () -> {
            JsonNode s = statusOrNull(originalLeaderPort);
            return s != null && s.path("commitIndex").asLong() == 1
                    && "LEADER".equals(s.path("role").asText());
        }, WAIT_TIMEOUT_MS);
        assertEquals(200, put(originalLeaderPort, "base", "kept").status());

        // Stop both followers. Only the leader is left: one node is not a majority.
        List<Integer> followers = new ArrayList<>();
        for (int id = 1; id <= NODE_COUNT; id++) {
            if (id != originalLeaderId) {
                followers.add(id);
            }
        }
        for (int id : followers) {
            stopNode(id);
        }

        // Check-quorum: the alone leader steps down within one election timeout.
        waitUntil("alone leader steps down", () -> {
            JsonNode s = statusOrNull(originalLeaderPort);
            return s != null && !"LEADER".equals(s.path("role").asText());
        }, WAIT_TIMEOUT_MS);

        // No quorum: writes and consistent reads are refused and add no log entry.
        Reply blockedWrite = put(originalLeaderPort, "blocked", "must-not-commit");
        assertEquals(503, blockedWrite.status(), "PUT without quorum: " + blockedWrite.body());
        Reply blockedRead = get(originalLeaderPort, "/kv/blocked?consistent=true");
        assertEquals(503, blockedRead.status(), "consistent GET without quorum: " + blockedRead.body());
        JsonNode alone = statusOrNull(originalLeaderPort);
        assertEquals(2, alone.path("lastLogIndex").asLong(), "no entry added without quorum");
        assertEquals(2, alone.path("commitIndex").asLong(), "commit index did not move");

        // Plain local reads still work on the reachable node and keep committed data.
        Reply localRead = get(originalLeaderPort, "/kv/base");
        assertEquals(200, localRead.status(), "local GET without quorum: " + localRead.body());
        assertEquals("kept", mapper.readTree(localRead.body()).path("value").asText());

        // Restore one follower: 2 of 3 nodes are back, so a leader is elected again.
        int revivedId = followers.get(0);
        int stillDownId = followers.get(1);
        startNode(revivedId);
        List<Integer> live = List.of(originalLeaderId, revivedId);
        int newLeaderId = waitForSingleLeader(live, 0, WAIT_TIMEOUT_MS);
        int newLeaderPort = port[newLeaderId];
        Reply afterRecovery = put(newLeaderPort, "after-recovery", "ok");
        assertEquals(200, afterRecovery.status(), "PUT after quorum returns: " + afterRecovery.body());
        Reply consistent = get(port[revivedId], "/kv/after-recovery?consistent=true");
        assertEquals(200, consistent.status(), "consistent GET after quorum returns: " + consistent.body());
        assertEquals("ok", mapper.readTree(consistent.body()).path("value").asText());
        assertEquals(404, get(newLeaderPort, "/kv/blocked").status(),
                "the refused write must not appear after recovery");

        // Restart the last node. All three nodes must agree on the log and the data.
        startNode(stillDownId);
        long lastIndex = statusOrNull(newLeaderPort).path("lastLogIndex").asLong();
        for (int id = 1; id <= NODE_COUNT; id++) {
            int nodePort = port[id];
            waitUntil("node " + id + " caught up after recovery", () -> {
                JsonNode s = statusOrNull(nodePort);
                return s != null && s.path("lastLogIndex").asLong() == lastIndex
                        && s.path("commitIndex").asLong() == lastIndex;
            }, WAIT_TIMEOUT_MS);
            assertEquals(404, get(nodePort, "/kv/blocked").status(),
                    "node " + id + " must not hold the refused write");
            assertTrue(valueIs(nodePort, "base", "kept") && valueIs(nodePort, "after-recovery", "ok"),
                    "node " + id + " must serve the committed values");
        }
    }

    @Test
    void concurrentClientRequestsAllCommitOnceAndConverge() throws Exception {
        startCluster();
        int leaderId = waitForSingleLeader(List.of(1, 2, 3), 0, START_TIMEOUT_MS);
        int leaderPort = port[leaderId];
        waitUntil("no-op committed", () -> {
            JsonNode s = statusOrNull(leaderPort);
            return s != null && s.path("commitIndex").asLong() == 1
                    && "LEADER".equals(s.path("role").asText());
        }, WAIT_TIMEOUT_MS);
        long baseIndex = statusOrNull(leaderPort).path("lastLogIndex").asLong();

        // 24 concurrent PUTs for different keys, sent to all three nodes (followers forward).
        final int writeCount = 24;
        List<CompletableFuture<Reply>> writes = new ArrayList<>();
        for (int i = 0; i < writeCount; i++) {
            int nodePort = port[(i % NODE_COUNT) + 1];
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://localhost:" + nodePort + "/kv/concurrent-" + i))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"value\":\"v" + i + "\"}"))
                    .build();
            writes.add(http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> new Reply(response.statusCode(), response.body()))
                    .exceptionally(error -> new Reply(0, "request failed: " + error)));
        }
        Set<Long> indexes = new HashSet<>();
        for (int i = 0; i < writeCount; i++) {
            Reply reply = writes.get(i).get(30, TimeUnit.SECONDS);
            assertEquals(200, reply.status(), "concurrent PUT " + i + ": " + reply.body());
            long index = mapper.readTree(reply.body()).path("index").asLong();
            assertTrue(index > baseIndex, "write index " + index + " must be above " + baseIndex);
            assertTrue(indexes.add(index), "log index " + index + " was used by two writes");
        }
        long expectedLast = baseIndex + writeCount;
        assertEquals(writeCount, indexes.size());
        assertEquals(expectedLast, indexes.stream().mapToLong(Long::longValue).max().orElse(-1));

        // 10 concurrent PUTs for the same key. All commit; every node keeps the same final value.
        List<CompletableFuture<Reply>> sameKey = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            int nodePort = port[(i % NODE_COUNT) + 1];
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + nodePort + "/kv/shared"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"value\":\"s" + i + "\"}"))
                    .build();
            sameKey.add(http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .thenApply(response -> new Reply(response.statusCode(), response.body()))
                    .exceptionally(error -> new Reply(0, "request failed: " + error)));
        }
        Set<String> written = new HashSet<>();
        for (int i = 0; i < 10; i++) {
            Reply reply = sameKey.get(i).get(30, TimeUnit.SECONDS);
            assertEquals(200, reply.status(), "concurrent PUT shared " + i + ": " + reply.body());
            long index = mapper.readTree(reply.body()).path("index").asLong();
            assertTrue(index > expectedLast && index <= expectedLast + 10,
                    "shared write index " + index + " is out of range");
            written.add("s" + i);
        }
        expectedLast += 10;
        final long finalLast = expectedLast;

        String sharedValue = null;
        for (int id = 1; id <= NODE_COUNT; id++) {
            int nodePort = port[id];
            waitUntil("node " + id + " applied all concurrent writes", () -> {
                JsonNode s = statusOrNull(nodePort);
                return s != null && s.path("lastLogIndex").asLong() == finalLast
                        && s.path("commitIndex").asLong() == finalLast;
            }, WAIT_TIMEOUT_MS);
            for (int i = 0; i < writeCount; i++) {
                assertTrue(valueIs(nodePort, "concurrent-" + i, "v" + i),
                        "node " + id + " is missing concurrent-" + i);
            }
            Reply shared = get(nodePort, "/kv/shared");
            assertEquals(200, shared.status(), "GET /kv/shared on node " + id + ": " + shared.body());
            String value = mapper.readTree(shared.body()).path("value").asText();
            assertTrue(written.contains(value), "unexpected value for shared key: " + value);
            if (sharedValue == null) {
                sharedValue = value;
            } else {
                assertEquals(sharedValue, value, "node " + id + " has a different final value for shared");
            }
        }
    }

    @Test
    void invalidRequestsGetClearErrorsAndChangeNoState() throws Exception {
        startCluster();
        int leaderId = waitForSingleLeader(List.of(1, 2, 3), 0, START_TIMEOUT_MS);
        int leaderPort = port[leaderId];
        waitUntil("no-op committed", () -> {
            JsonNode s = statusOrNull(leaderPort);
            return s != null && s.path("commitIndex").asLong() == 1
                    && "LEADER".equals(s.path("role").asText());
        }, WAIT_TIMEOUT_MS);

        Reply malformed = putRaw(leaderPort, "name", "{bad json");
        assertEquals(400, malformed.status(), "malformed JSON: " + malformed.body());

        Reply missingValue = putRaw(leaderPort, "name", "{}");
        assertEquals(400, missingValue.status(), "missing value: " + missingValue.body());
        assertTrue(missingValue.body().contains("PUT needs a JSON body with a value"),
                "expected a clear message, got: " + missingValue.body());

        assertEquals(400, putRaw(leaderPort, "%20", "{\"value\":\"x\"}").status(),
                "blank PUT key");
        HttpRequest blankDelete = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + leaderPort + "/kv/%20"))
                .timeout(Duration.ofSeconds(5))
                .DELETE()
                .build();
        assertEquals(400, send(blankDelete).status(), "blank DELETE key");

        Reply missingKey = get(leaderPort, "/kv/does-not-exist");
        assertEquals(404, missingKey.status(), "missing key: " + missingKey.body());
        JsonNode missingBody = mapper.readTree(missingKey.body());
        assertEquals("Key not found", missingBody.path("error").asText());
        assertEquals("does-not-exist", missingBody.path("key").asText());

        assertEquals(400, get(leaderPort, "/kv/name?consistent=maybe").status(),
                "bad consistent parameter");

        Reply badRpc = postJson(leaderPort, "/raft/append-entries", "{}");
        assertEquals(400, badRpc.status(), "AppendEntries with missing fields: " + badRpc.body());
        Reply wrongMethod = get(leaderPort, "/raft/request-vote");
        assertEquals(405, wrongMethod.status(), "GET on an RPC endpoint: " + wrongMethod.body());

        // None of the rejected requests added a log entry or changed committed state.
        JsonNode status = statusOrNull(leaderPort);
        assertEquals(1, status.path("lastLogIndex").asLong(), "rejected requests must not add log entries");
        assertEquals(1, status.path("commitIndex").asLong(), "rejected requests must not move commitIndex");
        assertEquals(404, get(leaderPort, "/kv/name").status());
    }

    // ------------------------------------------------------------------
    // Cluster helpers
    // ------------------------------------------------------------------

    private void startCluster() throws InterruptedException {
        for (int id = 1; id <= NODE_COUNT; id++) {
            startNode(id);
        }
    }

    private void startNode(int id) throws InterruptedException {
        String peers = "1@localhost:" + port[1] + ",2@localhost:" + port[2] + ",3@localhost:" + port[3];
        ConfigurableApplicationContext context = new SpringApplicationBuilder(RaftDbApplication.class)
                .web(WebApplicationType.SERVLET)
                .run(
                        "--server.port=" + port[id],
                        "--node.id=" + id,
                        "--node.port=" + port[id],
                        "--node.host=localhost",
                        "--node.data-dir=" + dataDirs.get(id).toAbsolutePath(),
                        "--node.peers=" + peers,
                        "--node.raft.heartbeat-ms=100",
                        "--node.raft.election-timeout-min-ms=1000",
                        "--node.raft.election-timeout-max-ms=1500",
                        "--node.raft.rpc-timeout-ms=500",
                        "--node.raft.write-timeout-ms=5000",
                        "--node.raft.snapshot-interval=" + snapshotInterval,
                        "--spring.main.banner-mode=off",
                        "--spring.jmx.enabled=false",
                        "--logging.level.root=WARN"
                );
        contexts.put(id, context);
        waitUntil("node " + id + " answers GET /status", () -> statusOrNull(port[id]) != null, START_TIMEOUT_MS);
    }

    private void stopNode(int id) throws InterruptedException {
        ConfigurableApplicationContext context = contexts.remove(id);
        if (context != null) {
            context.close();
        }
        waitUntil("node " + id + " stopped listening", () -> statusOrNull(port[id]) == null, START_TIMEOUT_MS);
    }

    /**
     * Wait until exactly one node in the list reports LEADER and its term is above minTerm.
     * Returns the node id of that leader.
     */
    private int waitForSingleLeader(List<Integer> nodeIds, long minTerm, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        String lastSeen = "no node answered";
        while (System.currentTimeMillis() < deadline) {
            int leaderCount = 0;
            int leaderId = -1;
            StringBuilder snapshot = new StringBuilder();
            for (int id : nodeIds) {
                JsonNode s = statusOrNull(port[id]);
                if (s == null) {
                    snapshot.append("node ").append(id).append("=down ");
                    continue;
                }
                String role = s.path("role").asText();
                long term = s.path("currentTerm").asLong();
                snapshot.append("node ").append(id).append('=').append(role).append("@term").append(term).append(' ');
                if ("LEADER".equals(role) && term > minTerm) {
                    leaderCount++;
                    leaderId = id;
                }
            }
            lastSeen = snapshot.toString().trim();
            if (leaderCount == 1) {
                return leaderId;
            }
            Thread.sleep(100);
        }
        return fail("Timed out after " + timeoutMs + " ms waiting for one leader with term > " + minTerm
                + ". Last status: " + lastSeen);
    }

    // ------------------------------------------------------------------
    // HTTP helpers
    // ------------------------------------------------------------------

    /** Small HTTP reply: status code and body text. Status 0 means the node did not answer. */
    private record Reply(int status, String body) {
    }

    private Reply get(int nodePort, String path) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + nodePort + path))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        return send(request);
    }

    private Reply put(int nodePort, String key, String value) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + nodePort + "/kv/" + key))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"value\":\"" + value + "\"}"))
                .build();
        return send(request);
    }

    private Reply putRaw(int nodePort, String key, String body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + nodePort + "/kv/" + key))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return send(request);
    }

    private Reply postJson(int nodePort, String path, String body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + nodePort + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return send(request);
    }

    private Reply delete(int nodePort, String key) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + nodePort + "/kv/" + key))
                .timeout(Duration.ofSeconds(10))
                .DELETE()
                .build();
        return send(request);
    }

    private Reply send(HttpRequest request) {
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return new Reply(response.statusCode(), response.body());
        } catch (Exception e) {
            return new Reply(0, "request failed: " + e);
        }
    }

    /** Parsed GET /status of a node, or null when the node does not answer with HTTP 200. */
    private JsonNode statusOrNull(int nodePort) {
        Reply response = get(nodePort, "/status");
        if (response.status() != 200) {
            return null;
        }
        try {
            return mapper.readTree(response.body());
        } catch (Exception e) {
            return null;
        }
    }

    private static JsonNode matchEvent(JsonNode status, String type, Predicate<JsonNode> condition) {
        for (JsonNode event : status.path("events")) {
            if (type.equals(event.path("type").asText()) && condition.test(event)) {
                return event;
            }
        }
        return null;
    }

    private static boolean hasEvent(JsonNode status, String type) {
        return matchEvent(status, type, event -> true) != null;
    }

    private static JsonNode firstEvent(JsonNode status, String type) {
        return matchEvent(status, type, event -> true);
    }

    private static boolean hasEventWhere(JsonNode status, String type, String field, long value) {
        return matchEvent(status, type, event -> event.path("details").path(field).isNumber()
                && event.path("details").path(field).asLong() == value) != null;
    }

    private static boolean hasEventAtTerm(JsonNode status, String type, long term) {
        return matchEvent(status, type, event -> event.path("term").asLong() == term) != null;
    }

    private static int eventIndex(JsonNode status, String type) {
        int index = 0;
        for (JsonNode event : status.path("events")) {
            if (type.equals(event.path("type").asText())) {
                return index;
            }
            index++;
        }
        return -1;
    }

    private static void assertValidEventJournal(JsonNode status) {
        JsonNode events = status.path("events");
        assertTrue(events.isArray(), "events must be an array: " + status);
        assertTrue(status.path("bootId").asText().length() > 0, "bootId must be present: " + status);
        long previousSeq = 0;
        for (JsonNode event : events) {
            long seq = event.path("seq").asLong();
            assertTrue(seq > previousSeq, "event seq must strictly increase: " + events);
            previousSeq = seq;
            assertEquals(status.path("nodeId").asLong(), event.path("nodeId").asLong());
            assertTrue(event.path("timestampMs").asLong() > 0, "event timestamp must be set: " + event);
            assertTrue(event.path("type").asText().length() > 0, "event type must be set: " + event);
            assertTrue(event.path("term").asLong() >= 0, "event term must be non-negative: " + event);
            assertTrue(event.path("details").isObject(), "event details must be an object: " + event);
        }
    }

    private boolean valueIs(int nodePort, String key, String expected) {
        Reply response = get(nodePort, "/kv/" + key);
        if (response.status() != 200) {
            return false;
        }
        try {
            return expected.equals(mapper.readTree(response.body()).path("value").asText());
        } catch (Exception e) {
            return false;
        }
    }

    private static void waitUntil(String what, BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        fail("Timed out after " + timeoutMs + " ms waiting for: " + what);
    }
}
