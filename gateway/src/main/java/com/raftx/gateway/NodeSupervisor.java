package com.raftx.gateway;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Owns the three RaftDB node processes started by the gateway.
 *
 * Safety rules:
 * - It only ever stops Process handles that it started itself. It never looks
 *   up or kills processes by name, pid, port or operating-system command.
 * - Persistent node data is never deleted or rewritten. A restart reuses the
 *   exact same --node.data-dir, so the node reloads its own files.
 * - Stop/restart/fail-leader refuse unsafe actions (already stopped, missing
 *   leader, or dropping reachable nodes below quorum) and return 409.
 * - Lifecycle actions are serialized so two controls cannot race.
 */
public final class NodeSupervisor implements AutoCloseable {

    public enum State {
        STOPPED,
        STARTING,
        RUNNING,
        STOPPING,
        CRASHED
    }

    public record NodeSnapshot(int nodeId, int port, State state) {
    }

    public record Snapshot(boolean busy, String activeOperation, List<NodeSnapshot> nodes) {
    }

    public record ActionResult(
            String action,
            int nodeId,
            State state,
            String message,
            Integer leaderId,
            Long term) {
    }

    /** Expected control-plane rejection with an HTTP status for the gateway. */
    public static final class ControlException extends Exception {
        private final int status;

        ControlException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private static final class ManagedNode {
        final int nodeId;
        final int port;
        final Path dataDir;
        final Path logFile;
        Process process;
        State state = State.STOPPED;

        ManagedNode(int nodeId, int port, Path dataDir, Path logFile) {
            this.nodeId = nodeId;
            this.port = port;
            this.dataDir = dataDir;
            this.logFile = logFile;
        }
    }

    private record Probe(boolean reachable, String role, int nodeId, long currentTerm) {
        static Probe unreachable() {
            return new Probe(false, null, -1, -1);
        }
    }

    private static final Pattern ROLE = Pattern.compile("\"role\"\\s*:\\s*\"([A-Z]+)\"");
    private static final Pattern NODE_ID = Pattern.compile("\"nodeId\"\\s*:\\s*(-?\\d+)");
    private static final Pattern CURRENT_TERM = Pattern.compile("\"currentTerm\"\\s*:\\s*(-?\\d+)");

    private final List<ManagedNode> nodes;
    private final Path jarPath;
    private final String peers;
    private final List<String> nodeJvmArgs;
    private final long startTimeoutMs;
    private final long stopTimeoutMs;
    private final HttpClient http;
    private final ReentrantLock operationLock = new ReentrantLock();
    private final Object stateLock = new Object();
    private volatile String activeOperation;
    private volatile boolean closed;

    public NodeSupervisor(int[] nodePorts,
                          Path jarPath,
                          Path dataRoot,
                          Path logRoot,
                          String peers,
                          List<String> nodeJvmArgs,
                          long startTimeoutMs,
                          long stopTimeoutMs) throws IOException {
        if (nodePorts == null || nodePorts.length != 3) {
            throw new IllegalArgumentException("Exactly three node ports are required");
        }
        if (jarPath == null || !Files.isRegularFile(jarPath)) {
            throw new IllegalArgumentException("Node jar was not found: " + jarPath);
        }
        this.jarPath = jarPath.toAbsolutePath().normalize();
        this.peers = peers;
        this.nodeJvmArgs = List.copyOf(nodeJvmArgs);
        this.startTimeoutMs = Math.max(1000, startTimeoutMs);
        this.stopTimeoutMs = Math.max(500, stopTimeoutMs);
        Files.createDirectories(dataRoot);
        Files.createDirectories(logRoot);

        List<ManagedNode> managed = new ArrayList<>();
        for (int index = 0; index < nodePorts.length; index++) {
            int nodeId = index + 1;
            Path dataDir = dataRoot.resolve("node-" + nodeId).toAbsolutePath().normalize();
            Path logFile = logRoot.resolve("node-" + nodeId + ".log").toAbsolutePath().normalize();
            managed.add(new ManagedNode(nodeId, nodePorts[index], dataDir, logFile));
        }
        this.nodes = List.copyOf(managed);
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(400))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    /** Launch all configured node processes at gateway startup. */
    public void launchAll() {
        for (ManagedNode node : nodes) {
            launchStartup(node);
        }
    }

    private void launchStartup(ManagedNode node) {
        if (closed) {
            return;
        }
        if (probe(node).reachable) {
            log("Port " + node.port + " already answers for Node " + node.nodeId
                    + "; leaving that existing process untouched");
            synchronized (stateLock) {
                node.state = State.CRASHED;
            }
            return;
        }
        Process process;
        try {
            prepareDirectories(node);
            process = startProcessHandle(node);
        } catch (IOException | RuntimeException error) {
            log("Failed to launch Node " + node.nodeId + ": " + error.getMessage());
            synchronized (stateLock) {
                node.state = State.CRASHED;
            }
            return;
        }
        synchronized (stateLock) {
            node.process = process;
            node.state = State.STARTING;
        }
        log("Started Node " + node.nodeId + " pid " + process.pid()
                + " on port " + node.port + " (data " + node.dataDir + ")");
        Thread waiter = new Thread(() -> waitForStartupReady(node, process),
                "node-startup-" + node.nodeId);
        waiter.setDaemon(true);
        waiter.start();
    }

    private void waitForStartupReady(ManagedNode node, Process process) {
        while (!closed) {
            if (!process.isAlive()) {
                synchronized (stateLock) {
                    if (node.process == process) {
                        node.process = null;
                        node.state = State.CRASHED;
                    }
                }
                log("Node " + node.nodeId + " exited during startup with code "
                        + process.exitValue());
                return;
            }
            if (probe(node).reachable) {
                synchronized (stateLock) {
                    if (node.process == process && node.state == State.STARTING) {
                        node.state = State.RUNNING;
                    }
                }
                log("Node " + node.nodeId + " is ready on port " + node.port);
                return;
            }
            try {
                Thread.sleep(150);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Current state for the control status endpoint. Never throws. */
    public Snapshot snapshot() {
        refreshStates();
        List<NodeSnapshot> result = new ArrayList<>();
        synchronized (stateLock) {
            for (ManagedNode node : nodes) {
                result.add(new NodeSnapshot(node.nodeId, node.port, node.state));
            }
        }
        return new Snapshot(operationLock.isLocked(), activeOperation, List.copyOf(result));
    }

    public ActionResult stopNode(int nodeId) throws ControlException {
        acquireOperation("Stopping Node " + nodeId);
        try {
            ManagedNode node = node(nodeId);
            State state = stateOf(node);
            if (state != State.RUNNING && state != State.STARTING) {
                throw new ControlException(409,
                        "Node " + nodeId + " is already stopped.");
            }
            ensureQuorumAfterStopping(node, "Stopping");
            stopProcess(node);
            return new ActionResult(
                    "stopped",
                    nodeId,
                    State.STOPPED,
                    "Node " + nodeId + " stopped. Its persistent data directory was preserved.",
                    null,
                    null);
        } finally {
            releaseOperation();
        }
    }

    public ActionResult restartNode(int nodeId) throws ControlException {
        acquireOperation("Restarting Node " + nodeId);
        try {
            ManagedNode node = node(nodeId);
            State state = stateOf(node);
            boolean wasRunning = state == State.RUNNING || state == State.STARTING;
            if (wasRunning) {
                ensureQuorumAfterStopping(node, "Restarting");
                stopProcess(node);
            }
            startProcess(node);
            String action = wasRunning ? "restarted" : "started";
            String message = wasRunning
                    ? "Node " + nodeId + " restarted with the same data directory and is rejoining the cluster."
                    : "Node " + nodeId + " started with its existing data directory and is rejoining the cluster.";
            return new ActionResult(action, nodeId, State.RUNNING, message, null, null);
        } finally {
            releaseOperation();
        }
    }

    /**
     * Controlled leader failure: find the single reported leader from real
     * /status replies, verify stopping it keeps a quorum, then stop only that
     * managed child process. The remaining majority elects a new leader.
     */
    public ActionResult failLeader() throws ControlException {
        acquireOperation("Simulating leader failure");
        try {
            Map<Integer, Probe> probes = new HashMap<>();
            int reachable = 0;
            List<Integer> leaderIds = new ArrayList<>();
            for (ManagedNode node : nodes) {
                Probe probe = probe(node);
                probes.put(node.nodeId, probe);
                if (probe.reachable) {
                    reachable++;
                    if ("LEADER".equals(probe.role)) {
                        leaderIds.add(node.nodeId);
                    }
                }
            }

            if (leaderIds.size() != 1) {
                throw new ControlException(409,
                        "Cannot simulate leader failure: expected exactly one node reporting LEADER but found "
                                + leaderIds.size() + ".");
            }
            int leaderId = leaderIds.get(0);
            ManagedNode leader = node(leaderId);
            State leaderState = stateOf(leader);
            if (leaderState != State.RUNNING && leaderState != State.STARTING) {
                throw new ControlException(409,
                        "Leader Node " + leaderId + " is not managed as a running process.");
            }

            int quorum = quorum();
            int remainingReachable = reachable - 1;
            if (remainingReachable < quorum) {
                throw new ControlException(409,
                        "Cannot fail leader Node " + leaderId + ": stopping it would leave "
                                + remainingReachable + " of " + nodes.size()
                                + " nodes reachable, below quorum " + quorum
                                + ". Restore a stopped node first.");
            }

            long term = probes.get(leaderId).currentTerm;
            stopProcess(leader);
            return new ActionResult(
                    "leader_failed",
                    leaderId,
                    State.STOPPED,
                    "Stopped leader Node " + leaderId + (term >= 0 ? " (term " + term + ")" : "")
                            + ". The remaining " + remainingReachable
                            + " nodes keep quorum and will elect a new leader automatically. "
                            + "Persistent data on disk was preserved.",
                    leaderId,
                    term >= 0 ? term : null);
        } finally {
            releaseOperation();
        }
    }

    // ------------------------------------------------------------------
    // Process lifecycle
    // ------------------------------------------------------------------

    private void acquireOperation(String description) throws ControlException {
        if (closed) {
            throw new ControlException(503, "Gateway is shutting down; no lifecycle action was started.");
        }
        if (!operationLock.tryLock()) {
            throw new ControlException(409,
                    "Another node lifecycle operation is already in progress. Wait for it to finish.");
        }
        activeOperation = description;
    }

    private void releaseOperation() {
        activeOperation = null;
        operationLock.unlock();
    }

    private ManagedNode node(int nodeId) throws ControlException {
        for (ManagedNode node : nodes) {
            if (node.nodeId == nodeId) {
                return node;
            }
        }
        throw new ControlException(404, "Node " + nodeId + " is not managed by this gateway.");
    }

    private int quorum() {
        return nodes.size() / 2 + 1;
    }

    private void ensureQuorumAfterStopping(ManagedNode target, String verb)
            throws ControlException {
        int otherReachable = 0;
        for (ManagedNode other : nodes) {
            if (other.nodeId != target.nodeId && probe(other).reachable) {
                otherReachable++;
            }
        }
        if (otherReachable < quorum()) {
            throw new ControlException(409,
                    verb + " Node " + target.nodeId + " would leave " + otherReachable
                            + " of " + nodes.size() + " nodes reachable, below quorum "
                            + quorum() + ". Restore a stopped node or wait for recovery first.");
        }
    }

    private void stopProcess(ManagedNode node) throws ControlException {
        Process process;
        synchronized (stateLock) {
            process = node.process;
            if (process == null || !process.isAlive()) {
                node.process = null;
                node.state = State.CRASHED;
                throw new ControlException(409,
                        "Node " + node.nodeId + " is not running.");
            }
            node.state = State.STOPPING;
        }

        boolean exited;
        try {
            process.destroy();
            exited = process.waitFor(stopTimeoutMs, TimeUnit.MILLISECONDS);
            if (!exited) {
                process.destroyForcibly();
                exited = process.waitFor(5_000, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            synchronized (stateLock) {
                if (node.process == process && process.isAlive()) {
                    node.state = State.RUNNING;
                }
            }
            throw new ControlException(500,
                    "Interrupted while stopping Node " + node.nodeId + ".");
        }

        if (!exited) {
            synchronized (stateLock) {
                if (node.process == process && process.isAlive()) {
                    node.state = State.RUNNING;
                }
            }
            throw new ControlException(500,
                    "Could not stop Node " + node.nodeId + "'s process (pid "
                            + process.pid() + ").");
        }

        synchronized (stateLock) {
            if (node.process == process) {
                node.process = null;
            }
            node.state = State.STOPPED;
        }
        log("Stopped Node " + node.nodeId + " (pid " + process.pid() + ") on port " + node.port);

        // Make sure the HTTP listener is really gone before reporting success
        // or allowing an immediate restart onto the same port.
        long deadline = System.currentTimeMillis() + 3_000;
        while (System.currentTimeMillis() < deadline && probe(node).reachable) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void startProcess(ManagedNode node) throws ControlException {
        if (closed) {
            throw new ControlException(503, "Gateway is shutting down; cannot start nodes.");
        }
        synchronized (stateLock) {
            if (node.process != null && node.process.isAlive()) {
                throw new ControlException(409,
                        "Node " + node.nodeId + " is already running.");
            }
            node.process = null;
        }
        if (probe(node).reachable) {
            throw new ControlException(409,
                    "Port " + node.port + " already answers /status for Node " + node.nodeId
                            + ". Refusing to start a duplicate process.");
        }
        try {
            prepareDirectories(node);
        } catch (IOException error) {
            throw new ControlException(500,
                    "Could not prepare Node " + node.nodeId + " directories: "
                            + error.getMessage());
        }

        Process process;
        try {
            process = startProcessHandle(node);
        } catch (IOException error) {
            synchronized (stateLock) {
                node.state = State.CRASHED;
            }
            throw new ControlException(500,
                    "Could not start Node " + node.nodeId + ": " + error.getMessage());
        }
        synchronized (stateLock) {
            node.process = process;
            node.state = State.STARTING;
        }
        log("Starting Node " + node.nodeId + " pid " + process.pid()
                + " on port " + node.port + " (data " + node.dataDir + ")");

        long deadline = System.currentTimeMillis() + startTimeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (!process.isAlive()) {
                int exit = process.exitValue();
                synchronized (stateLock) {
                    if (node.process == process) {
                        node.process = null;
                        node.state = State.CRASHED;
                    }
                }
                throw new ControlException(500,
                        "Node " + node.nodeId + " exited during startup (exit code " + exit
                                + "). Check " + node.logFile + ".");
            }
            if (probe(node).reachable) {
                synchronized (stateLock) {
                    if (node.process == process) {
                        node.state = State.RUNNING;
                    }
                }
                log("Node " + node.nodeId + " is ready on port " + node.port);
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                cleanupFailedStart(node, process);
                throw new ControlException(500,
                        "Interrupted while starting Node " + node.nodeId + ".");
            }
        }

        cleanupFailedStart(node, process);
        throw new ControlException(504,
                "Node " + node.nodeId + " did not become ready within " + startTimeoutMs
                        + " ms. Check " + node.logFile + ".");
    }

    private void cleanupFailedStart(ManagedNode node, Process process) {
        if (process.isAlive()) {
            process.destroy();
            try {
                if (!process.waitFor(2_000, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(2_000, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (stateLock) {
            if (node.process == process) {
                node.process = null;
            }
            node.state = State.CRASHED;
        }
        log("Cleaned up failed startup process for Node " + node.nodeId
                + " (pid " + process.pid() + ")");
    }

    private void prepareDirectories(ManagedNode node) throws IOException {
        Files.createDirectories(node.dataDir);
        Files.createDirectories(node.logFile.getParent());
    }

    private Process startProcessHandle(ManagedNode node) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(buildCommand(node));
        builder.redirectErrorStream(true);
        // Append keeps previous node logs; data files are never touched here.
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(node.logFile.toFile()));
        return builder.start();
    }

    private List<String> buildCommand(ManagedNode node) {
        List<String> command = new ArrayList<>();
        command.add(javaBinary());
        command.addAll(nodeJvmArgs);
        command.add("-jar");
        command.add(jarPath.toString());
        command.add("--node.id=" + node.nodeId);
        command.add("--node.port=" + node.port);
        command.add("--node.peers=" + peers);
        command.add("--node.data-dir=" + node.dataDir);
        return command;
    }

    private static String javaBinary() {
        String executable = System.getProperty("os.name", "")
                .toLowerCase()
                .contains("win") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable).toString();
    }

    // ------------------------------------------------------------------
    // Status probes and state
    // ------------------------------------------------------------------

    private State stateOf(ManagedNode node) {
        synchronized (stateLock) {
            if (node.state == State.RUNNING
                    && (node.process == null || !node.process.isAlive())) {
                node.process = null;
                node.state = State.CRASHED;
            }
            return node.state;
        }
    }

    private void refreshStates() {
        synchronized (stateLock) {
            for (ManagedNode node : nodes) {
                if (node.state == State.RUNNING
                        && (node.process == null || !node.process.isAlive())) {
                    node.process = null;
                    node.state = State.CRASHED;
                }
            }
        }
    }

    private Probe probe(ManagedNode node) {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + node.port + "/status"))
                    .timeout(Duration.ofMillis(900))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return Probe.unreachable();
            }
            String body = response.body() == null ? "" : response.body();
            Integer reportedNodeId = matchInt(NODE_ID, body);
            // A matching nodeId proves this reply belongs to this Raft node,
            // not to some unrelated listener on the same port.
            if (reportedNodeId == null || reportedNodeId != node.nodeId) {
                return Probe.unreachable();
            }
            String role = matchString(ROLE, body);
            Long term = matchLong(CURRENT_TERM, body);
            return new Probe(true, role, reportedNodeId, term == null ? -1 : term);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return Probe.unreachable();
        } catch (Exception error) {
            return Probe.unreachable();
        }
    }

    private static String matchString(Pattern pattern, String body) {
        Matcher matcher = pattern.matcher(body);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static Integer matchInt(Pattern pattern, String body) {
        Long value = matchLong(pattern, body);
        if (value == null || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            return null;
        }
        return value.intValue();
    }

    private static Long matchLong(Pattern pattern, String body) {
        Matcher matcher = pattern.matcher(body);
        if (!matcher.find()) {
            return null;
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException error) {
            return null;
        }
    }

    @Override
    public void close() {
        closed = true;
        List<Process> alive = new ArrayList<>();
        synchronized (stateLock) {
            for (ManagedNode node : nodes) {
                if (node.process != null && node.process.isAlive()) {
                    alive.add(node.process);
                }
            }
        }
        for (Process process : alive) {
            process.destroy();
        }
        long deadline = System.currentTimeMillis() + Math.max(2_000, stopTimeoutMs);
        for (Process process : alive) {
            long remaining = Math.max(0, deadline - System.currentTimeMillis());
            try {
                if (!process.waitFor(remaining, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
        for (Process process : alive) {
            try {
                process.waitFor(2_000, TimeUnit.MILLISECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (stateLock) {
            for (ManagedNode node : nodes) {
                if (node.process != null && !node.process.isAlive()) {
                    node.process = null;
                    if (node.state != State.CRASHED) {
                        node.state = State.STOPPED;
                    }
                }
            }
        }
        if (!alive.isEmpty()) {
            log("Gateway shutdown stopped " + alive.size() + " managed node process(es)");
        }
    }

    private static void log(String message) {
        System.out.println(Instant.now() + " [supervisor] " + message);
    }
}
