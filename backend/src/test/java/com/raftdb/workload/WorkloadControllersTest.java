package com.raftdb.workload;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.cache.CacheController;
import com.raftdb.config.NodeProperties;
import com.raftdb.ecommerce.EcommerceController;
import com.raftdb.kv.KvClient;
import com.raftdb.raft.RaftLog;
import com.raftdb.raft.RaftNode;
import com.raftdb.raft.RaftRole;
import com.raftdb.raft.RaftState;
import com.raftdb.raft.Snapshot;
import com.raftdb.raft.StateMachine;
import com.raftdb.rpc.PeerClient;
import com.raftdb.session.SessionController;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the Feature 4 workload controllers: E-commerce inventory,
 * distributed cache and user sessions. Each test builds a real RaftNode
 * (without Spring) and calls the controller methods directly.
 */
class WorkloadControllersTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<RaftNode> startedNodes = new ArrayList<>();
    private NodeProperties currentProperties;

    @AfterEach
    void cleanUp() {
        for (RaftNode node : startedNodes) {
            node.stop();
        }
        startedNodes.clear();
    }

    private NodeProperties properties(int port) {
        NodeProperties properties = new NodeProperties();
        properties.setId(1);
        properties.setHost("localhost");
        properties.setPort(port);
        properties.setPeers("1@localhost:" + port);
        properties.setDataDir(tempDir.resolve("node-1").toString());
        properties.getRaft().setElectionTimeoutMinMs(100);
        properties.getRaft().setElectionTimeoutMaxMs(100);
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

    private static void waitUntil(String what, BooleanSupplier condition, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Timed out waiting for: " + what);
    }

    private RaftNode leaderNode() throws Exception {
        currentProperties = properties(closedPort());
        RaftNode node = startNode(currentProperties);
        waitUntil("single node becomes leader",
                () -> node.state().getRole() == RaftRole.LEADER, 4000);
        return node;
    }

    private EcommerceController ecommerce(RaftNode node) {
        return new EcommerceController(node, node.stateMachine(), currentProperties,
                new KvClient(currentProperties));
    }

    private CacheController cache(RaftNode node) {
        return new CacheController(node, node.stateMachine(), currentProperties,
                new KvClient(currentProperties));
    }

    private SessionController sessions(RaftNode node) {
        return new SessionController(node, node.stateMachine(), currentProperties,
                new KvClient(currentProperties));
    }

    private static String errorMessage(ResponseEntity<?> response) {
        Object body = response.getBody();
        if (body instanceof WorkloadErrorResponse error) {
            return error.error();
        }
        throw new AssertionError("Unexpected error body: " + body);
    }

    @Test
    void ecommerceProductStockAndPurchaseFlow() throws Exception {
        RaftNode node = leaderNode();
        EcommerceController controller = ecommerce(node);

        assertEquals(200, controller.createProduct(
                new EcommerceController.ProductCreateRequest("p1", "Widget", 25, 10)).getStatusCode().value());
        ResponseEntity<?> duplicate = controller.createProduct(
                new EcommerceController.ProductCreateRequest("p1", "Other", 5, 1));
        assertEquals(400, duplicate.getStatusCode().value());
        assertEquals("Product already exists", errorMessage(duplicate));
        assertEquals(400, controller.createProduct(
                new EcommerceController.ProductCreateRequest("", "Widget", 25, 1)).getStatusCode().value());
        assertEquals(400, controller.createProduct(
                new EcommerceController.ProductCreateRequest("p2", "Free", 0, 1)).getStatusCode().value());
        assertEquals(400, controller.createProduct(
                new EcommerceController.ProductCreateRequest("p2", "Bad stock", 10, -1)).getStatusCode().value());

        ResponseEntity<?> product = controller.getProduct("p1");
        assertEquals(200, product.getStatusCode().value());
        assertEquals(new EcommerceController.ProductState("p1", "Widget", 25, 10), product.getBody());
        assertEquals(404, controller.getProduct("missing").getStatusCode().value());

        ResponseEntity<?> available = controller.checkAvailability("p1", 4);
        assertEquals(200, available.getStatusCode().value());
        assertEquals(new EcommerceController.AvailabilityResponse("p1", true, 10, 4), available.getBody());
        ResponseEntity<?> unavailable = controller.checkAvailability("p1", 11);
        assertEquals(new EcommerceController.AvailabilityResponse("p1", false, 10, 11), unavailable.getBody());
        assertEquals(400, controller.checkAvailability("p1", 0).getStatusCode().value());
        assertEquals(404, controller.checkAvailability("missing", 1).getStatusCode().value());

        ResponseEntity<?> restock = controller.updateStock(
                new EcommerceController.StockUpdateRequest("p1", 5));
        assertEquals(200, restock.getStatusCode().value());
        assertEquals(new EcommerceController.ProductMutationResponse(
                ((EcommerceController.ProductMutationResponse) restock.getBody()).index(),
                ((EcommerceController.ProductMutationResponse) restock.getBody()).term(),
                "p1", 15), restock.getBody());
        ResponseEntity<?> tooMuch = controller.updateStock(
                new EcommerceController.StockUpdateRequest("p1", -20));
        assertEquals(400, tooMuch.getStatusCode().value());
        assertEquals("Insufficient stock", errorMessage(tooMuch));
        assertEquals(400, controller.updateStock(
                new EcommerceController.StockUpdateRequest("p1", 0)).getStatusCode().value());
        assertEquals(404, controller.updateStock(
                new EcommerceController.StockUpdateRequest("missing", 1)).getStatusCode().value());
        ResponseEntity<?> deduct = controller.updateStock(
                new EcommerceController.StockUpdateRequest("p1", -5));
        assertEquals(200, deduct.getStatusCode().value());
        assertEquals(10, ((EcommerceController.ProductMutationResponse) deduct.getBody()).stock());

        ResponseEntity<?> purchase = controller.purchase(
                new EcommerceController.PurchaseRequest("p1", 4));
        assertEquals(200, purchase.getStatusCode().value());
        EcommerceController.PurchaseResponse purchased =
                (EcommerceController.PurchaseResponse) purchase.getBody();
        assertEquals("p1", purchased.productId());
        assertEquals(6, purchased.remainingStock());
        assertEquals(100, purchased.totalPrice());
        assertEquals(6, ((EcommerceController.ProductState) controller.getProduct("p1").getBody()).stock());

        ResponseEntity<?> oversell = controller.purchase(
                new EcommerceController.PurchaseRequest("p1", 7));
        assertEquals(400, oversell.getStatusCode().value());
        assertEquals("Insufficient stock", errorMessage(oversell));
        assertEquals(400, controller.purchase(
                new EcommerceController.PurchaseRequest("p1", 0)).getStatusCode().value());
        assertEquals(404, controller.purchase(
                new EcommerceController.PurchaseRequest("missing", 1)).getStatusCode().value());
        assertNotNull(node.stateMachine().get("ecommerce:product:p1"));
    }

    @Test
    void concurrentPurchasesNeverOversellStock() throws Exception {
        RaftNode node = leaderNode();
        EcommerceController controller = ecommerce(node);
        assertEquals(200, controller.createProduct(
                new EcommerceController.ProductCreateRequest("hot", "Hot item", 10, 20))
                .getStatusCode().value());

        int buyers = 30;
        ExecutorService pool = Executors.newFixedThreadPool(buyers);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < buyers; i++) {
                futures.add(pool.submit((Callable<Integer>) () -> {
                    start.await();
                    return controller.purchase(
                            new EcommerceController.PurchaseRequest("hot", 1))
                            .getStatusCode().value();
                }));
            }
            start.countDown();
            int ok = 0;
            int insufficient = 0;
            for (Future<Integer> future : futures) {
                int status = future.get(20, TimeUnit.SECONDS);
                if (status == 200) {
                    ok++;
                } else if (status == 400) {
                    insufficient++;
                }
            }
            assertEquals(20, ok, "Exactly the available stock should be sold");
            assertEquals(10, insufficient, "The rest should be rejected");
        } finally {
            pool.shutdownNow();
        }
        EcommerceController.ProductState product =
                (EcommerceController.ProductState) controller.getProduct("hot").getBody();
        assertEquals(0, product.stock());
    }

    @Test
    void cacheOperationsAndLazyExpiration() throws Exception {
        RaftNode node = leaderNode();
        CacheController controller = cache(node);

        ResponseEntity<?> inserted = controller.insert(
                new CacheController.CacheInsertRequest("alpha", "one", null));
        assertEquals(200, inserted.getStatusCode().value());
        assertEquals(0, ((CacheController.CacheMutationResponse) inserted.getBody()).expiresAt());
        ResponseEntity<?> duplicate = controller.insert(
                new CacheController.CacheInsertRequest("alpha", "again", null));
        assertEquals(400, duplicate.getStatusCode().value());
        assertEquals("Key already exists", errorMessage(duplicate));
        assertEquals(400, controller.insert(
                new CacheController.CacheInsertRequest("", "x", null)).getStatusCode().value());
        assertEquals(400, controller.insert(
                new CacheController.CacheInsertRequest("bad key", "x", null)).getStatusCode().value());
        assertEquals(400, controller.insert(
                new CacheController.CacheInsertRequest("beta", null, null)).getStatusCode().value());
        assertEquals(400, controller.insert(
                new CacheController.CacheInsertRequest("beta", "x", 0L)).getStatusCode().value());

        ResponseEntity<?> read = controller.read("alpha");
        assertEquals(200, read.getStatusCode().value());
        assertEquals(new CacheController.CacheEntryResponse("alpha", "one", 0), read.getBody());
        assertEquals(404, controller.read("missing").getStatusCode().value());

        ResponseEntity<?> updated = controller.update("alpha",
                new CacheController.CacheUpdateRequest("two", null));
        assertEquals(200, updated.getStatusCode().value());
        assertEquals("two", ((CacheController.CacheEntryResponse) controller.read("alpha").getBody()).value());
        assertEquals(404, controller.update("missing",
                new CacheController.CacheUpdateRequest("x", null)).getStatusCode().value());
        assertEquals(400, controller.update("alpha",
                new CacheController.CacheUpdateRequest("x", -1L)).getStatusCode().value());

        assertEquals(200, controller.delete("alpha").getStatusCode().value());
        assertEquals(404, controller.read("alpha").getStatusCode().value());
        assertEquals(404, controller.delete("alpha").getStatusCode().value());

        // Lazy TTL expiration: an expired entry is deleted through Raft on read.
        ResponseEntity<?> temp = controller.insert(
                new CacheController.CacheInsertRequest("temp", "short", 80L));
        assertEquals(200, temp.getStatusCode().value());
        long expiresAt = ((CacheController.CacheMutationResponse) temp.getBody()).expiresAt();
        assertTrue(expiresAt > 0);
        assertEquals(200, controller.read("temp").getStatusCode().value());
        Thread.sleep(160);
        ResponseEntity<?> expired = controller.read("temp");
        assertEquals(404, expired.getStatusCode().value());
        assertEquals("Key expired", errorMessage(expired));
        assertNull(node.stateMachine().get("cache:temp"),
                "Expired cache entry must be removed by a replicated DELETE");
        ResponseEntity<?> gone = controller.read("temp");
        assertEquals(404, gone.getStatusCode().value());
        assertEquals("Key not found", errorMessage(gone));

        // Expired entry can be overwritten by a new insert and removed on update.
        assertEquals(200, controller.insert(
                new CacheController.CacheInsertRequest("temp", "again", null)).getStatusCode().value());
        assertEquals(200, controller.read("temp").getStatusCode().value());
        assertEquals(200, controller.insert(
                new CacheController.CacheInsertRequest("once", "v", 50L)).getStatusCode().value());
        Thread.sleep(120);
        ResponseEntity<?> expiredUpdate = controller.update("once",
                new CacheController.CacheUpdateRequest("v2", null));
        assertEquals(404, expiredUpdate.getStatusCode().value());
        assertEquals("Key expired", errorMessage(expiredUpdate));
        assertNull(node.stateMachine().get("cache:once"));
    }

    @Test
    void sessionLifecycleExplicitExpireAndLazyExpiration() throws Exception {
        RaftNode node = leaderNode();
        SessionController controller = sessions(node);

        ResponseEntity<?> created = controller.create(
                new SessionController.SessionCreateRequest("s1", "user-1", "d1", 60_000L));
        assertEquals(200, created.getStatusCode().value());
        ResponseEntity<?> duplicate = controller.create(
                new SessionController.SessionCreateRequest("s1", "user-1", "d1", 60_000L));
        assertEquals(400, duplicate.getStatusCode().value());
        assertEquals("Session already exists", errorMessage(duplicate));
        assertEquals(400, controller.create(
                new SessionController.SessionCreateRequest("s-x", "u", "d", 0L)).getStatusCode().value());
        assertEquals(400, controller.create(
                new SessionController.SessionCreateRequest("bad id", "u", "d", 1000L)).getStatusCode().value());
        assertEquals(400, controller.create(
                new SessionController.SessionCreateRequest("s-y", "", "d", 1000L)).getStatusCode().value());

        ResponseEntity<?> retrieved = controller.retrieve("s1");
        assertEquals(200, retrieved.getStatusCode().value());
        SessionController.SessionState state1 = (SessionController.SessionState) retrieved.getBody();
        assertEquals("user-1", state1.userId());
        assertEquals("d1", state1.data());
        assertTrue(state1.createdAt() > 0);
        assertTrue(state1.expiresAt() > state1.createdAt());
        assertEquals(404, controller.retrieve("missing").getStatusCode().value());

        ResponseEntity<?> updated = controller.update("s1",
                new SessionController.SessionUpdateRequest(null, "d2", null));
        assertEquals(200, updated.getStatusCode().value());
        SessionController.SessionState state2 =
                (SessionController.SessionState) controller.retrieve("s1").getBody();
        assertEquals("d2", state2.data());
        assertEquals(state1.expiresAt(), state2.expiresAt(), "TTL is kept when not provided");
        assertEquals(400, controller.update("s1",
                new SessionController.SessionUpdateRequest(null, null, null)).getStatusCode().value());
        assertEquals(400, controller.update("s1",
                new SessionController.SessionUpdateRequest(null, null, 0L)).getStatusCode().value());
        assertEquals(404, controller.update("missing",
                new SessionController.SessionUpdateRequest("u", "d", null)).getStatusCode().value());
        ResponseEntity<?> extended = controller.update("s1",
                new SessionController.SessionUpdateRequest("user-2", null, 120_000L));
        assertEquals(200, extended.getStatusCode().value());
        SessionController.SessionState state3 =
                (SessionController.SessionState) controller.retrieve("s1").getBody();
        assertEquals("user-2", state3.userId());
        assertEquals("d2", state3.data());
        assertTrue(state3.expiresAt() > state1.expiresAt());

        ResponseEntity<?> expired = controller.expire("s1");
        assertEquals(200, expired.getStatusCode().value());
        assertEquals(new SessionController.SessionExpireResponse(
                ((SessionController.SessionExpireResponse) expired.getBody()).index(),
                ((SessionController.SessionExpireResponse) expired.getBody()).term(),
                "s1", true), expired.getBody());
        assertEquals(404, controller.retrieve("s1").getStatusCode().value());
        assertEquals(404, controller.expire("s1").getStatusCode().value());

        // Lazy TTL expiry: retrieval deletes the expired session via Raft.
        assertEquals(200, controller.create(
                new SessionController.SessionCreateRequest("s2", "user-2", "d", 80L))
                .getStatusCode().value());
        assertEquals(200, controller.retrieve("s2").getStatusCode().value());
        Thread.sleep(160);
        ResponseEntity<?> expiredRead = controller.retrieve("s2");
        assertEquals(404, expiredRead.getStatusCode().value());
        assertEquals("Session expired", errorMessage(expiredRead));
        assertNull(node.stateMachine().get("session:s2"),
                "Expired session must be removed by a replicated DELETE");
        assertEquals("Session not found", errorMessage(controller.retrieve("s2")));

        // Delete lifecycle.
        assertEquals(200, controller.create(
                new SessionController.SessionCreateRequest("s3", "user-3", "d", 60_000L))
                .getStatusCode().value());
        assertEquals(200, controller.delete("s3").getStatusCode().value());
        assertEquals(404, controller.retrieve("s3").getStatusCode().value());
        assertEquals(404, controller.delete("s3").getStatusCode().value());
    }

    @Test
    void concurrentSessionCreatesAllowExactlyOneWinner() throws Exception {
        RaftNode node = leaderNode();
        SessionController controller = sessions(node);
        int creators = 12;
        ExecutorService pool = Executors.newFixedThreadPool(creators);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < creators; i++) {
                final int index = i;
                futures.add(pool.submit((Callable<Integer>) () -> {
                    start.await();
                    return controller.create(new SessionController.SessionCreateRequest(
                            "shared", "user-" + index, "d", 60_000L)).getStatusCode().value();
                }));
            }
            start.countDown();
            int ok = 0;
            int conflict = 0;
            for (Future<Integer> future : futures) {
                int status = future.get(20, TimeUnit.SECONDS);
                if (status == 200) {
                    ok++;
                } else if (status == 400) {
                    conflict++;
                }
            }
            assertEquals(1, ok);
            assertEquals(creators - 1, conflict);
        } finally {
            pool.shutdownNow();
        }
        assertNotNull(controller.retrieve("shared").getBody());
    }

    @Test
    void workloadStatePersistsAcrossRestart() throws Exception {
        NodeProperties properties = properties(closedPort());
        currentProperties = properties;
        RaftNode node = startNode(properties);
        waitUntil("node becomes leader", () -> node.state().getRole() == RaftRole.LEADER, 4000);
        EcommerceController ecom = ecommerce(node);
        CacheController cacheController = cache(node);
        SessionController sessionController = sessions(node);

        assertEquals(200, ecom.createProduct(
                new EcommerceController.ProductCreateRequest("p1", "Widget", 25, 10))
                .getStatusCode().value());
        assertEquals(200, ecom.purchase(new EcommerceController.PurchaseRequest("p1", 3))
                .getStatusCode().value());
        assertEquals(200, cacheController.insert(
                new CacheController.CacheInsertRequest("keep", "value-1", null))
                .getStatusCode().value());
        assertEquals(200, sessionController.create(
                new SessionController.SessionCreateRequest("s1", "user-1", "data-1", 60_000L))
                .getStatusCode().value());

        // Simulate a crash/restart: stop the node and start a new instance on
        // the same data directory.
        node.stop();
        RaftNode restarted = startNode(properties);
        waitUntil("restarted node becomes leader",
                () -> restarted.state().getRole() == RaftRole.LEADER, 4000);

        EcommerceController ecom2 = ecommerce(restarted);
        CacheController cache2 = cache(restarted);
        SessionController sessions2 = sessions(restarted);
        assertEquals(7, ((EcommerceController.ProductState) ecom2.getProduct("p1").getBody()).stock());
        assertEquals("value-1",
                ((CacheController.CacheEntryResponse) cache2.read("keep").getBody()).value());
        SessionController.SessionState restored =
                (SessionController.SessionState) sessions2.retrieve("s1").getBody();
        assertEquals("user-1", restored.userId());
        assertEquals("data-1", restored.data());
        assertFalse(restarted.stateMachine().get("ecommerce:product:p1").isEmpty());
    }
}
