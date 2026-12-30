package com.raftdb.bank;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.config.NodeProperties;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the bank endpoints. Each test builds a real RaftNode (without
 * Spring) and calls the controller methods directly.
 */
class BankControllerTest {

    private static final long LONG_TIMEOUT_MS = 600_000;

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<RaftNode> startedNodes = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (RaftNode node : startedNodes) {
            node.stop();
        }
        startedNodes.clear();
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
        throw new AssertionError("Timed out after " + timeoutMs + " ms waiting for: " + what);
    }

    private static Map<?, ?> body(ResponseEntity<?> response) {
        Object value = response.getBody();
        if (value instanceof Map<?, ?> map) {
            return map;
        }
        if (value instanceof BankController.BankErrorResponse record) {
            return Map.of("error", record.error());
        }
        throw new AssertionError("Unexpected response body: " + value);
    }

    private BankController newController(RaftNode node, NodeProperties properties) {
        return new BankController(node, node.stateMachine(), properties, new com.raftdb.kv.KvClient(properties));
    }

    @Test
    void singleNodeLeaderBankOperations() throws Exception {
        NodeProperties properties = properties(1, 18081, "1@localhost:18081", 100);
        RaftNode node = startNode(properties);
        waitUntil("single node becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        BankController controller = newController(node, properties);

        // Create accounts with validation.
        ResponseEntity<?> create = controller.createAccount(new BankController.BankCreateRequest(1, 1000));
        assertEquals(200, create.getStatusCode().value());
        assertEquals(400, controller.createAccount(new BankController.BankCreateRequest(0, 5)).getStatusCode().value());
        assertEquals(400, controller.createAccount(new BankController.BankCreateRequest(1, -5)).getStatusCode().value());
        ResponseEntity<?> duplicate = controller.createAccount(new BankController.BankCreateRequest(1, 5));
        assertEquals(400, duplicate.getStatusCode().value());
        assertEquals("Account already exists", body(duplicate).get("error"));

        // Deposit with validation.
        ResponseEntity<?> deposit = controller.deposit(new BankController.BankDepositRequest(1, 100));
        assertEquals(200, deposit.getStatusCode().value());
        assertEquals(400, controller.deposit(new BankController.BankDepositRequest(1, 0)).getStatusCode().value());
        assertEquals(400, controller.deposit(new BankController.BankDepositRequest(1, -3)).getStatusCode().value());
        ResponseEntity<?> missingDeposit = controller.deposit(new BankController.BankDepositRequest(99, 5));
        assertEquals(404, missingDeposit.getStatusCode().value());
        assertEquals("Account not found", body(missingDeposit).get("error"));

        // Withdraw with validation.
        ResponseEntity<?> withdraw = controller.withdraw(new BankController.BankWithdrawRequest(1, 50));
        assertEquals(200, withdraw.getStatusCode().value());
        assertEquals(400, controller.withdraw(new BankController.BankWithdrawRequest(1, 0)).getStatusCode().value());
        ResponseEntity<?> tooMuch = controller.withdraw(new BankController.BankWithdrawRequest(1, 100000));
        assertEquals(400, tooMuch.getStatusCode().value());
        assertEquals("Insufficient balance", body(tooMuch).get("error"));

        // Second account and transfer validation.
        ResponseEntity<?> create2 = controller.createAccount(new BankController.BankCreateRequest(2, 0));
        assertEquals(200, create2.getStatusCode().value());
        assertEquals(400, controller.transfer(new BankController.BankTransferRequest(1, 1, 5)).getStatusCode().value());
        ResponseEntity<?> transferTooMuch = controller.transfer(new BankController.BankTransferRequest(1, 2, 100000));
        assertEquals(400, transferTooMuch.getStatusCode().value());
        assertEquals(400, controller.transfer(new BankController.BankTransferRequest(1, 2, 0)).getStatusCode().value());
        ResponseEntity<?> transferMissing = controller.transfer(new BankController.BankTransferRequest(1, 99, 5));
        assertEquals(404, transferMissing.getStatusCode().value());

        // A valid transfer: account 1 has 1050, account 2 has 0.
        ResponseEntity<?> transfer = controller.transfer(new BankController.BankTransferRequest(1, 2, 30));
        assertEquals(200, transfer.getStatusCode().value());

        // Balances after the operations: account 1 = 1000 + 100 - 50 - 30 = 1020, account 2 = 30.
        ResponseEntity<?> balance1 = controller.getBalance(1);
        assertEquals(200, balance1.getStatusCode().value());
        assertEquals(new BankController.BankBalanceResponse(1, 1020), balance1.getBody());
        ResponseEntity<?> balance2 = controller.getBalance(2);
        assertEquals(200, balance2.getStatusCode().value());
        assertEquals(new BankController.BankBalanceResponse(2, 30), balance2.getBody());
        assertEquals(400, controller.getBalance(0).getStatusCode().value());
        ResponseEntity<?> missingBalance = controller.getBalance(99);
        assertEquals(404, missingBalance.getStatusCode().value());
        assertEquals("Account not found", body(missingBalance).get("error"));
    }

    @Test
    void concurrentTransfersDepositsAndWithdrawals() throws Exception {
        NodeProperties properties = properties(1, 18081, "1@localhost:18081", 100);
        RaftNode node = startNode(properties);
        waitUntil("single node becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        BankController controller = newController(node, properties);

        assertEquals(200, controller.createAccount(new BankController.BankCreateRequest(1, 100)).getStatusCode().value());
        assertEquals(200, controller.createAccount(new BankController.BankCreateRequest(2, 0)).getStatusCode().value());

        int transferThreads = 4;
        int depositThreads = 4;
        int withdrawThreads = 2;
        ExecutorService pool = Executors.newFixedThreadPool(transferThreads + depositThreads + withdrawThreads);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < transferThreads; i++) {
                futures.add(pool.submit(() -> controller.transfer(new BankController.BankTransferRequest(1, 2, 10)).getStatusCode().value() == 200));
            }
            for (int i = 0; i < depositThreads; i++) {
                futures.add(pool.submit(() -> controller.deposit(new BankController.BankDepositRequest(1, 5)).getStatusCode().value() == 200));
            }
            for (int i = 0; i < withdrawThreads; i++) {
                futures.add(pool.submit(() -> controller.withdraw(new BankController.BankWithdrawRequest(1, 5)).getStatusCode().value() == 200));
            }
            for (Future<Boolean> future : futures) {
                assertTrue(future.get(), "Concurrent operation failed");
            }
        } finally {
            pool.shutdownNow();
        }

        // Account 1: 100 - 4*10 + 4*5 - 2*5 = 70. Account 2: 4*10 = 40.
        ResponseEntity<?> balance1 = controller.getBalance(1);
        assertEquals(new BankController.BankBalanceResponse(1, 70), balance1.getBody());
        ResponseEntity<?> balance2 = controller.getBalance(2);
        assertEquals(new BankController.BankBalanceResponse(2, 40), balance2.getBody());
    }

    @Test
    void balancesSurviveLeaderFailureAndRestart() throws Exception {
        NodeProperties properties = properties(1, 18081, "1@localhost:18081", 100);
        RaftNode node = startNode(properties);
        waitUntil("single node becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        BankController controller = newController(node, properties);
        assertEquals(200, controller.createAccount(new BankController.BankCreateRequest(1, 500)).getStatusCode().value());
        assertEquals(200, controller.deposit(new BankController.BankDepositRequest(1, 100)).getStatusCode().value());

        // Simulate a crash of the leader node process: stop the node and
        // start a new node instance on the same data directory.
        node.stop();
        RaftNode restarted = startNode(properties);
        waitUntil("restarted node becomes leader", () -> restarted.state().getRole() == RaftRole.LEADER, 4000);

        BankController restartedController = newController(restarted, properties);
        ResponseEntity<?> balance = restartedController.getBalance(1);
        assertEquals(200, balance.getStatusCode().value());
        assertEquals(new BankController.BankBalanceResponse(1, 600), balance.getBody());
    }
}
