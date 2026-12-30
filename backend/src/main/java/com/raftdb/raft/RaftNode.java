package com.raftdb.raft;

import com.raftdb.config.NodeProperties;
import com.raftdb.kv.NotLeaderException;
import com.raftdb.rpc.AppendEntriesRequest;
import com.raftdb.rpc.AppendEntriesResponse;
import com.raftdb.rpc.InstallSnapshotRequest;
import com.raftdb.rpc.InstallSnapshotResponse;
import com.raftdb.rpc.PeerClient;
import com.raftdb.rpc.RaftRpcHandler;
import com.raftdb.rpc.RequestVoteRequest;
import com.raftdb.rpc.RequestVoteResponse;
import com.raftdb.storage.MetadataStore;
import com.raftdb.storage.SnapshotStore;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * The Raft logic of one node.
 *
 * Phase 4: leader election (randomized timer, RequestVote, candidate logic).
 * Phase 5: heartbeats (empty AppendEntries from the leader).
 * Phase 6: log replication. The leader sends missing entries, the follower
 *          appends them (truncating conflicting uncommitted entries), the leader
 *          advances commitIndex by the quorum rule, and every node applies
 *          committed entries to the state machine. Client writes wait on a
 *          future that completes when the entry is applied.
 * Phase 7: persistence and restart. Term, vote, log and commit index are saved
 *          before any reply. On startup the committed entries 1..commitIndex
 *          are replayed into the state machine, so a crash between saving
 *          commitIndex and applying the entries loses no data.
 * Follow-up: a new leader appends one no-op entry in its term, so entries from
 *          older terms commit at once. A leader also steps down to follower
 *          when it has no reply from a majority within an election timeout.
 * Follow-up: linearizable reads (ReadIndex). The leader confirms with a fresh
 *          heartbeat round answered by a majority, waits for the no-op of its
 *          term and the read index to be applied, then lets the caller read.
 * Follow-up: snapshots and log compaction. After snapshot-interval applied
 *          entries a node writes its state machine and log position to
 *          snapshot.json and trims the log. A leader sends its snapshot to a
 *          follower that is behind the trimmed part (InstallSnapshot).
 *
 * All state changes happen while holding {@link #lock}.
 * Calls to peers happen outside the lock, so a slow peer never blocks the node.
 */
@Component
public class RaftNode implements RaftRpcHandler {

    private static final Logger log = LoggerFactory.getLogger(RaftNode.class);

    /** Reason codes stored in election-failure and leader-step-down events. */
    private static final String REASON_ELECTION_TIMEOUT = "election_timeout";
    private static final String REASON_HIGHER_TERM = "higher_term";
    private static final String REASON_LEADER_CONTACT = "leader_contact";
    private static final String REASON_CHECK_QUORUM = "check_quorum";

    private final NodeProperties properties;
    private final RaftState state;
    private final RaftLog raftLog;
    private final StateMachine stateMachine;
    private final MetadataStore metadataStore;
    private final SnapshotStore snapshotStore;
    private final PeerClient peerClient;

    private final Map<Integer, String> peers;
    private final List<Map.Entry<Integer, String>> otherPeers;
    /** Number of votes needed for a majority. For 3 nodes this is 2. */
    private final int quorum;

    private final Object lock = new Object();
    private final Random random;
    private final ScheduledExecutorService timerExecutor;
    private final ScheduledExecutorService heartbeatExecutor;
    private final ExecutorService rpcExecutor;
    /** Node ids that voted for us in the current election (includes our own vote). */
    private final Set<Integer> grantedVotes = new HashSet<>();
    /** Leader only: client writes waiting for their log index to commit and apply. */
    private final Map<Long, CompletableFuture<LogEntry>> pendingWrites = new HashMap<>();
    /** Leader only: last monotonic time (nanos) each peer replied in the current term. */
    private final Map<Integer, Long> lastPeerContactNanos = new HashMap<>();
    /** Leader only: highest heartbeat round each peer answered in the current term. */
    private final Map<Integer, Long> peerAckRound = new HashMap<>();
    /** Leader only: linearizable reads waiting for their heartbeat round to get a majority. */
    private final List<PendingRead> pendingReads = new ArrayList<>();
    /** Leader only: index of the no-op entry added when this node became leader. */
    private long leaderNoopIndex = 0;
    /** Leader only: counter for heartbeat rounds. Each read uses its own round. */
    private long heartbeatRound = 0;
    /** Newest saved snapshot (index, term and the state at that index). Null when none exists. */
    private Snapshot latestSnapshot;

    private boolean running = false;
    private ScheduledFuture<?> electionTimer;
    private ScheduledFuture<?> heartbeatTask;
    /**
     * Each reset of the election timer gets a new epoch. A timer task that was
     * already running (for example waiting for the lock while a valid heartbeat
     * is handled) is stale and must not start an election. Guarded by lock.
     */
    private long electionEpoch = 0;

    // Event publishing bookkeeping only. None of these fields is read by the
    // Raft algorithm; they keep steady-state empty heartbeats out of the event
    // journal while still journaling first contact, failures and recovery.
    /** Peers whose first AppendEntries in this leader term was journaled. */
    private final Set<Integer> appendPeersAnnounced = new HashSet<>();
    /** Peers whose first AppendEntries reply in this leader term was journaled. */
    private final Set<Integer> appendResponsesAnnounced = new HashSet<>();
    /** Last entry-carrying AppendEntries request shape journaled per peer in this leader term. */
    private final Map<Integer, String> lastAppendSendKeys = new HashMap<>();
    /** Peers whose first snapshot attempt in this leader term was journaled. */
    private final Set<Integer> snapshotPeersAnnounced = new HashSet<>();
    /** Peers currently getting no AppendEntries reply in this leader term. */
    private final Set<Integer> unreachableAppendPeers = new HashSet<>();
    /** Last follower-side heartbeat term and leader journaled, or -1. */
    private long loggedHeartbeatTerm = -1;
    private int loggedHeartbeatLeaderId = -1;

    public RaftNode(NodeProperties properties,
                    RaftState state,
                    RaftLog raftLog,
                    StateMachine stateMachine,
                    MetadataStore metadataStore,
                    SnapshotStore snapshotStore,
                    PeerClient peerClient) {
        this.properties = properties;
        this.state = state;
        this.raftLog = raftLog;
        this.stateMachine = stateMachine;
        this.metadataStore = metadataStore;
        this.snapshotStore = snapshotStore;
        this.peerClient = peerClient;

        this.peers = properties.peerAddresses();
        List<Map.Entry<Integer, String>> others = new ArrayList<>();
        for (Map.Entry<Integer, String> peer : peers.entrySet()) {
            if (peer.getKey() != properties.getId()) {
                others.add(peer);
            }
        }
        this.otherPeers = List.copyOf(others);
        this.quorum = peers.size() / 2 + 1;

        Long seed = properties.getRaft().getRandomSeed();
        this.random = seed != null ? new Random(seed) : new Random();
        int nodeId = properties.getId();
        this.timerExecutor = Executors.newSingleThreadScheduledExecutor(
                daemonThreads("raft-node-" + nodeId + "-timer"));
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(
                daemonThreads("raft-node-" + nodeId + "-heartbeat"));
        this.rpcExecutor = Executors.newCachedThreadPool(
                daemonThreads("raft-node-" + nodeId + "-rpc"));
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    /** Load saved state and start the election timer. Called by Spring after startup. */
    @PostConstruct
    public void start() {
        synchronized (lock) {
            if (running) {
                return;
            }
            MetadataStore.Metadata saved = metadataStore.load();
            Snapshot snapshot = snapshotStore.load();
            long snapshotIndex = snapshot == null ? 0 : snapshot.lastIncludedIndex();
            if (raftLog.snapshotIndex() != snapshotIndex) {
                throw new IllegalStateException("Log snapshot base " + raftLog.snapshotIndex()
                        + " does not match snapshot file index " + snapshotIndex);
            }
            long lastIndex = raftLog.lastIndex();
            long savedCommitIndex = saved.commitIndex();
            boolean commitMovedUp = false;
            if (savedCommitIndex < snapshotIndex) {
                // A crash during InstallSnapshot can save snapshot.json before metadata,
                // so the saved commit index is behind the snapshot. The snapshot holds
                // committed state, so the node continues from the snapshot index.
                log.warn("Node {} saved commitIndex {} is behind snapshot index {}; "
                                + "using the snapshot index",
                        properties.getId(), savedCommitIndex, snapshotIndex);
                savedCommitIndex = snapshotIndex;
                commitMovedUp = true;
            }
            if (savedCommitIndex > lastIndex) {
                throw new IllegalStateException("Saved commitIndex " + savedCommitIndex
                        + " is beyond the last log index " + lastIndex);
            }
            // Rebuild the state machine from the snapshot and the log, not from the
            // state file. The state file can be behind (crash after saving commitIndex,
            // before applying) or stale, so snapshot plus replay is the safe way.
            List<LogEntry> committedAfter = new ArrayList<>();
            for (long i = snapshotIndex + 1; i <= savedCommitIndex; i++) {
                committedAfter.add(raftLog.get(i));
            }
            stateMachine.restore(snapshot == null ? Map.of() : snapshot.state(), committedAfter);
            state.setCurrentTerm(saved.currentTerm());
            state.setVotedFor(saved.votedFor());
            state.setCommitIndex(savedCommitIndex);
            state.setSnapshotIndex(snapshotIndex);
            state.setLastLogIndex(lastIndex);
            latestSnapshot = snapshot;
            state.setRole(RaftRole.FOLLOWER);
            state.setLeaderId(-1);
            if (commitMovedUp) {
                persistMetadata();
            }
            Map<String, Object> startedDetails = new LinkedHashMap<>();
            startedDetails.put("role", state.getRole().name());
            startedDetails.put("lastLogIndex", state.getLastLogIndex());
            startedDetails.put("commitIndex", state.getCommitIndex());
            startedDetails.put("snapshotIndex", state.getSnapshotIndex());
            recordEventLocked(RaftEventType.NODE_STARTED, state.getCurrentTerm(), startedDetails);
            running = true;
            resetElectionTimer();
            log.info("Node {} started as FOLLOWER: term={}, votedFor={}, logEntries={}, commitIndex={}, "
                            + "snapshotIndex={}, replayed={}",
                    properties.getId(), state.getCurrentTerm(), state.getVotedFor(),
                    lastIndex - snapshotIndex, state.getCommitIndex(), snapshotIndex, committedAfter.size());
        }
    }

    /** Stop the timers and background threads. Called by Spring on shutdown. */
    @PreDestroy
    public void stop() {
        synchronized (lock) {
            if (!running) {
                return;
            }
            running = false;
            cancelElectionTimer();
            cancelHeartbeatTask();
            // Waiting writes and reads fail at once. Shutdown cancels their timeout tasks.
            failAllPendingWrites(new NotLeaderException(-1));
            failAllPendingReads(new NotLeaderException(-1));
        }
        timerExecutor.shutdownNow();
        heartbeatExecutor.shutdownNow();
        rpcExecutor.shutdownNow();
    }

    // ------------------------------------------------------------------
    // Client writes (leader)
    // ------------------------------------------------------------------

    /**
     * Add a client command to the log as leader.
     * The returned future completes with the entry after it is committed and
     * applied to the state machine.
     * - Not the leader: throws {@link NotLeaderException} at once.
     * - Not committed within write-timeout-ms: the future fails with
     *   {@link WriteTimeoutException}.
     * - Leadership lost while waiting: the future fails with NotLeaderException.
     */
    public CompletableFuture<LogEntry> propose(Command command) {
        CompletableFuture<LogEntry> future = new CompletableFuture<>();
        synchronized (lock) {
            if (!running || state.getRole() != RaftRole.LEADER) {
                throw new NotLeaderException(state.getLeaderId());
            }
            long index = raftLog.lastIndex() + 1;
            LogEntry entry = new LogEntry(index, state.getCurrentTerm(), command);
            // The entry is saved to the log before we try to replicate it.
            raftLog.append(entry);
            state.setLastLogIndex(index);
            pendingWrites.put(index, future);
            long timeoutMs = Math.max(1, properties.getRaft().getWriteTimeoutMs());
            timerExecutor.schedule(
                    () -> failPendingWrite(index, new WriteTimeoutException(index, timeoutMs)),
                    timeoutMs, TimeUnit.MILLISECONDS);
            // A one-node cluster commits at once. A larger cluster needs peer replies.
            advanceCommitIndex();
        }
        // Replicate now instead of waiting for the next heartbeat tick.
        try {
            heartbeatExecutor.execute(this::sendHeartbeats);
        } catch (RejectedExecutionException e) {
            // Node is stopping. stop() fails waiting writes.
        }
        return future;
    }

    private void failPendingWrite(long index, RuntimeException error) {
        synchronized (lock) {
            CompletableFuture<LogEntry> future = pendingWrites.remove(index);
            if (future != null) {
                future.completeExceptionally(error);
            }
        }
    }

    /** Must be called while holding the lock. */
    private void failAllPendingWrites(RuntimeException error) {
        for (CompletableFuture<LogEntry> future : pendingWrites.values()) {
            future.completeExceptionally(error);
        }
        pendingWrites.clear();
    }

    // ------------------------------------------------------------------
    // Client linearizable reads (leader, ReadIndex)
    // ------------------------------------------------------------------

    /**
     * Confirm this node is still the leader with a majority, then return the
     * commit index the read must see (Raft ReadIndex, dissertation section 6.4).
     *
     * 1. Not the leader: throw {@link NotLeaderException} at once.
     * 2. Send a fresh heartbeat round and wait until a majority of replies
     *    answers that round in the current term.
     * 3. Wait until the no-op entry of this term is committed. Commit and apply
     *    run under the same lock, so every entry up to the read index is applied
     *    when the future completes. The future returns the commit index.
     *
     * The caller reads the state machine only after the future completes.
     * - Leadership lost while waiting: the future fails with NotLeaderException.
     * - No majority within write-timeout-ms: the future fails with
     *   {@link ReadTimeoutException}.
     */
    public CompletableFuture<Long> readIndex() {
        PendingRead read;
        synchronized (lock) {
            if (!running || state.getRole() != RaftRole.LEADER) {
                throw new NotLeaderException(state.getLeaderId());
            }
            read = new PendingRead(++heartbeatRound);
            pendingReads.add(read);
            long timeoutMs = Math.max(1, properties.getRaft().getWriteTimeoutMs());
            timerExecutor.schedule(() -> failPendingRead(read, new ReadTimeoutException(timeoutMs)),
                    timeoutMs, TimeUnit.MILLISECONDS);
            // A one-node cluster is its own majority. Finish at once if the no-op is applied.
            completeReadyReads();
            if (read.result.isDone()) {
                return read.result;
            }
        }
        // Ask the peers now instead of waiting for the next heartbeat tick.
        try {
            heartbeatExecutor.execute(this::sendHeartbeats);
        } catch (RejectedExecutionException e) {
            // Node is stopping. stop() fails waiting reads.
        }
        return read.result;
    }

    private void failPendingRead(PendingRead read, RuntimeException error) {
        synchronized (lock) {
            if (pendingReads.remove(read)) {
                read.result.completeExceptionally(error);
            }
        }
    }

    /** Must be called while holding the lock. */
    private void failAllPendingReads(RuntimeException error) {
        for (PendingRead read : pendingReads) {
            read.result.completeExceptionally(error);
        }
        pendingReads.clear();
    }

    // ------------------------------------------------------------------
    // Election timer
    // ------------------------------------------------------------------

    /** Must be called while holding the lock. */
    private void resetElectionTimer() {
        if (!running) {
            return;
        }
        cancelElectionTimer();
        long delayMs = nextElectionTimeoutMs();
        long epoch = ++electionEpoch;
        electionTimer = timerExecutor.schedule(() -> onElectionTimeout(epoch), delayMs, TimeUnit.MILLISECONDS);
    }

    private void cancelElectionTimer() {
        if (electionTimer != null) {
            electionTimer.cancel(false);
            electionTimer = null;
        }
    }

    private long nextElectionTimeoutMs() {
        long min = properties.getRaft().getElectionTimeoutMinMs();
        long max = properties.getRaft().getElectionTimeoutMaxMs();
        if (max <= min) {
            return Math.max(1, min);
        }
        return min + random.nextInt((int) (max - min + 1));
    }

    /** Runs when the election timer fires. */
    private void onElectionTimeout(long epoch) {
        long electionTerm;
        List<Map.Entry<Integer, String>> targets;
        synchronized (lock) {
            if (!running || state.getRole() == RaftRole.LEADER || epoch != electionEpoch) {
                // Stale timer: a valid heartbeat, vote grant or snapshot moved the deadline.
                return;
            }
            RaftRole previousRole = state.getRole();
            long previousTerm = state.getCurrentTerm();
            int previousLeaderId = state.getLeaderId();
            int previousVotes = previousRole == RaftRole.CANDIDATE ? grantedVotes.size() : 0;

            Map<String, Object> timeoutDetails = new LinkedHashMap<>();
            timeoutDetails.put("previousRole", previousRole.name());
            timeoutDetails.put("previousLeaderId", previousLeaderId);
            timeoutDetails.put("candidateId", properties.getId());
            timeoutDetails.put("votes", previousVotes);
            timeoutDetails.put("quorum", quorum);
            recordEventLocked(RaftEventType.ELECTION_TIMEOUT, previousTerm, timeoutDetails);
            if (previousRole == RaftRole.CANDIDATE) {
                Map<String, Object> failedDetails = new LinkedHashMap<>();
                failedDetails.put("candidateId", properties.getId());
                failedDetails.put("votes", previousVotes);
                failedDetails.put("quorum", quorum);
                failedDetails.put("reason", REASON_ELECTION_TIMEOUT);
                recordEventLocked(RaftEventType.ELECTION_FAILED, previousTerm, failedDetails);
            }

            // Start a new election: new term, vote for ourselves.
            state.setRole(RaftRole.CANDIDATE);
            state.setCurrentTerm(state.getCurrentTerm() + 1);
            state.setVotedFor(properties.getId());
            state.setLeaderId(-1);
            electionTerm = state.getCurrentTerm();
            // Save term and vote before we ask anyone for a vote.
            persistMetadata();

            grantedVotes.clear();
            grantedVotes.add(properties.getId());
            // Schedule the next timeout now, in case this election does not finish.
            resetElectionTimer();
            targets = otherPeers;

            Map<String, Object> startedDetails = new LinkedHashMap<>();
            startedDetails.put("candidateId", properties.getId());
            startedDetails.put("quorum", quorum);
            startedDetails.put("lastLogIndex", raftLog.lastIndex());
            startedDetails.put("lastLogTerm", raftLog.lastTerm());
            recordEventLocked(RaftEventType.ELECTION_STARTED, electionTerm, startedDetails);
            Map<String, Object> voteCountDetails = new LinkedHashMap<>();
            voteCountDetails.put("candidateId", properties.getId());
            voteCountDetails.put("votes", grantedVotes.size());
            voteCountDetails.put("quorum", quorum);
            voteCountDetails.put("voterId", properties.getId());
            recordEventLocked(RaftEventType.VOTE_COUNT_UPDATED, electionTerm, voteCountDetails);

            log.info("Node {} started election for term {} (log lastIndex={}, lastTerm={})",
                    properties.getId(), electionTerm, raftLog.lastIndex(), raftLog.lastTerm());
            if (grantedVotes.size() >= quorum) {
                // A one-node cluster wins with its own vote alone.
                becomeLeader();
                return;
            }
        }
        for (Map.Entry<Integer, String> peer : targets) {
            rpcExecutor.submit(() -> askForVote(peer.getKey(), peer.getValue(), electionTerm));
        }
    }

    /** Ask one peer for its vote. Runs on an rpc thread, outside the lock. */
    private void askForVote(int peerId, String address, long electionTerm) {
        RequestVoteRequest request;
        synchronized (lock) {
            if (state.getRole() != RaftRole.CANDIDATE || state.getCurrentTerm() != electionTerm) {
                return; // This election round is over already.
            }
            request = new RequestVoteRequest(
                    electionTerm, properties.getId(), raftLog.lastIndex(), raftLog.lastTerm());
            Map<String, Object> sentDetails = new LinkedHashMap<>();
            sentDetails.put("candidateId", properties.getId());
            sentDetails.put("peerId", peerId);
            sentDetails.put("lastLogIndex", request.lastLogIndex());
            sentDetails.put("lastLogTerm", request.lastLogTerm());
            recordEventLocked(RaftEventType.VOTE_REQUEST_SENT, electionTerm, sentDetails);
        }

        RequestVoteResponse response;
        try {
            response = peerClient.requestVote(address, request);
        } catch (RestClientException e) {
            log.debug("Node {} got no vote reply from node {}: {}", properties.getId(), peerId, e.getMessage());
            Map<String, Object> replyDetails = new LinkedHashMap<>();
            replyDetails.put("candidateId", properties.getId());
            replyDetails.put("peerId", peerId);
            replyDetails.put("outcome", "NO_REPLY");
            replyDetails.put("granted", false);
            state.getEventLog().record(RaftEventType.VOTE_REQUEST_RESPONSE, electionTerm, replyDetails);
            return; // Peer is down or slow. No vote from it.
        }

        synchronized (lock) {
            Map<String, Object> replyDetails = new LinkedHashMap<>();
            replyDetails.put("candidateId", properties.getId());
            replyDetails.put("peerId", peerId);
            replyDetails.put("outcome", response.voteGranted() ? "GRANTED" : "REJECTED");
            replyDetails.put("granted", response.voteGranted());
            replyDetails.put("responseTerm", response.term());
            recordEventLocked(RaftEventType.VOTE_REQUEST_RESPONSE, electionTerm, replyDetails);

            if (response.term() > state.getCurrentTerm()) {
                stepDown(response.term(), REASON_HIGHER_TERM, peerId);
                return;
            }
            if (state.getRole() != RaftRole.CANDIDATE || state.getCurrentTerm() != electionTerm) {
                return;
            }
            if (response.voteGranted() && grantedVotes.add(peerId)) {
                log.info("Node {} got vote from node {} for term {} ({}/{})",
                        properties.getId(), peerId, electionTerm, grantedVotes.size(), quorum);
                Map<String, Object> voteCountDetails = new LinkedHashMap<>();
                voteCountDetails.put("candidateId", properties.getId());
                voteCountDetails.put("votes", grantedVotes.size());
                voteCountDetails.put("quorum", quorum);
                voteCountDetails.put("voterId", peerId);
                recordEventLocked(RaftEventType.VOTE_COUNT_UPDATED, electionTerm, voteCountDetails);
                if (grantedVotes.size() >= quorum) {
                    becomeLeader();
                }
            }
        }
    }

    /**
     * Become leader of the current term. Must be called while holding the lock.
     * Adds one no-op entry for this term (Raft section 8). When the no-op commits,
     * entries from older terms before it commit too, even with no client write.
     */
    private void becomeLeader() {
        state.setRole(RaftRole.LEADER);
        state.setLeaderId(properties.getId());
        long noopIndex = raftLog.lastIndex() + 1;
        raftLog.append(new LogEntry(noopIndex, state.getCurrentTerm(), Command.noop()));
        state.setLastLogIndex(noopIndex);
        leaderNoopIndex = noopIndex;
        heartbeatRound = 0;
        peerAckRound.clear();
        initLeaderTracking();
        long now = System.nanoTime();
        lastPeerContactNanos.clear();
        for (Map.Entry<Integer, String> peer : otherPeers) {
            lastPeerContactNanos.put(peer.getKey(), now);
        }
        startHeartbeatTask();
        Map<String, Object> electedDetails = new LinkedHashMap<>();
        electedDetails.put("leaderId", properties.getId());
        electedDetails.put("votes", grantedVotes.size());
        electedDetails.put("quorum", quorum);
        electedDetails.put("noopIndex", noopIndex);
        recordEventLocked(RaftEventType.LEADER_ELECTED, state.getCurrentTerm(), electedDetails);
        // A one-node cluster commits the no-op at once. A larger cluster needs peer replies.
        advanceCommitIndex();
        log.info("Node {} became LEADER for term {} (no-op entry at index {})",
                properties.getId(), state.getCurrentTerm(), noopIndex);
    }

    /**
     * A higher term was seen in a peer reply.
     * Update term, clear the vote, become a follower and restart the election timer.
     * Must be called while holding the lock.
     */
    private void stepDown(long newTerm, String reason, int sourcePeerId) {
        becomeFollower(newTerm, -1, reason, sourcePeerId);
        persistMetadata();
        resetElectionTimer();
        log.info("Node {} stepped down to FOLLOWER at term {}", properties.getId(), newTerm);
    }

    /**
     * Become a follower. A higher term also clears the vote.
     * A leader stops its heartbeat task, drops its peer tracking and fails
     * pending client writes (they were not committed).
     * Does not save metadata or touch the election timer. Callers do that.
     * Must be called while holding the lock.
     */
    private void becomeFollower(long newTerm, int newLeaderId, String reason, Integer sourcePeerId) {
        RaftRole oldRole = state.getRole();
        long oldTerm = state.getCurrentTerm();
        if (oldRole == RaftRole.CANDIDATE) {
            Map<String, Object> failedDetails = new LinkedHashMap<>();
            failedDetails.put("candidateId", properties.getId());
            failedDetails.put("votes", grantedVotes.size());
            failedDetails.put("quorum", quorum);
            failedDetails.put("reason", reason);
            if (sourcePeerId != null) {
                failedDetails.put("peerId", sourcePeerId);
            }
            if (newTerm > oldTerm) {
                failedDetails.put("newTerm", newTerm);
            }
            recordEventLocked(RaftEventType.ELECTION_FAILED, oldTerm, failedDetails);
        } else if (oldRole == RaftRole.LEADER) {
            Map<String, Object> stepDownDetails = new LinkedHashMap<>();
            stepDownDetails.put("leaderId", properties.getId());
            stepDownDetails.put("previousTerm", oldTerm);
            stepDownDetails.put("newTerm", Math.max(oldTerm, newTerm));
            stepDownDetails.put("reason", reason);
            if (sourcePeerId != null) {
                stepDownDetails.put("peerId", sourcePeerId);
            }
            recordEventLocked(RaftEventType.LEADER_STEPPED_DOWN, Math.max(oldTerm, newTerm), stepDownDetails);
        }
        if (newTerm > state.getCurrentTerm()) {
            state.setCurrentTerm(newTerm);
            state.setVotedFor(-1);
        }
        if (state.getRole() == RaftRole.LEADER) {
            cancelHeartbeatTask();
            clearLeaderTracking();
            failAllPendingWrites(new NotLeaderException(newLeaderId));
            failAllPendingReads(new NotLeaderException(newLeaderId));
            leaderNoopIndex = 0;
        }
        state.setRole(RaftRole.FOLLOWER);
        state.setLeaderId(newLeaderId);
    }

    private void persistMetadata() {
        MetadataStore.Metadata metadata = new MetadataStore.Metadata(
                state.getCurrentTerm(), state.getVotedFor(), state.getCommitIndex());
        metadataStore.save(metadata);
    }

    // ------------------------------------------------------------------
    // Replication and heartbeats (leader side)
    // ------------------------------------------------------------------

    /** Leader-only state: nextIndex and matchIndex for every peer. Lock held. */
    private void initLeaderTracking() {
        long nextIndex = raftLog.lastIndex() + 1;
        Map<Integer, Long> next = new LinkedHashMap<>();
        Map<Integer, Long> match = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> peer : otherPeers) {
            next.put(peer.getKey(), nextIndex);
            match.put(peer.getKey(), 0L);
        }
        state.setLeaderNextIndex(next);
        state.setLeaderMatchIndex(match);
        appendPeersAnnounced.clear();
        appendResponsesAnnounced.clear();
        lastAppendSendKeys.clear();
        snapshotPeersAnnounced.clear();
        unreachableAppendPeers.clear();
    }

    private void clearLeaderTracking() {
        state.setLeaderNextIndex(Map.of());
        state.setLeaderMatchIndex(Map.of());
        appendPeersAnnounced.clear();
        appendResponsesAnnounced.clear();
        lastAppendSendKeys.clear();
        snapshotPeersAnnounced.clear();
        unreachableAppendPeers.clear();
    }

    /** Must be called while holding the lock. */
    private void startHeartbeatTask() {
        cancelHeartbeatTask();
        long intervalMs = Math.max(1, properties.getRaft().getHeartbeatMs());
        heartbeatTask = heartbeatExecutor.scheduleWithFixedDelay(
                this::sendHeartbeats, 0, intervalMs, TimeUnit.MILLISECONDS);
    }

    private void cancelHeartbeatTask() {
        if (heartbeatTask != null) {
            heartbeatTask.cancel(false);
            heartbeatTask = null;
        }
    }

    /**
     * Runs on the heartbeat thread every heartbeat-ms while this node is leader.
     * For every peer, sends the entries it is missing (or an empty heartbeat when
     * it has them all), plus the leader's commit index.
     */
    private void sendHeartbeats() {
        Map<Integer, AppendEntriesRequest> appendRequests = new LinkedHashMap<>();
        Map<Integer, InstallSnapshotRequest> snapshotRequests = new LinkedHashMap<>();
        long term;
        long round;
        synchronized (lock) {
            if (!running || state.getRole() != RaftRole.LEADER) {
                return;
            }
            term = state.getCurrentTerm();
            round = heartbeatRound;
            long now = System.currentTimeMillis();
            // Check-quorum: a leader that cannot reach a majority is not the leader.
            // It steps down and lets the clients find the new leader.
            if (!hasMajorityContact(System.nanoTime())) {
                log.info("Node {} has no majority contact within {} ms, stepping down to FOLLOWER at term {}",
                        properties.getId(), checkQuorumTimeoutMs(), term);
                becomeFollower(term, -1, REASON_CHECK_QUORUM, null);
                resetElectionTimer();
                return;
            }
            // Leader heartbeat time, so the dashboard shows the leader is alive too.
            state.setLastHeartbeatTime(now);
            long lastIndex = raftLog.lastIndex();
            long snapshotIndex = raftLog.snapshotIndex();
            Map<Integer, Long> nextIndex = state.getLeaderNextIndex();
            long commitIndex = state.getCommitIndex();
            for (Map.Entry<Integer, String> peer : otherPeers) {
                long next = Math.max(1, nextIndex.getOrDefault(peer.getKey(), lastIndex + 1));
                if (next <= snapshotIndex) {
                    // The entries this peer needs are already trimmed. Send the snapshot instead.
                    // The state must be the state at snapshotIndex, not the current state
                    // machine, which may already include later applied entries. The saved
                    // snapshot always matches the log's snapshot base; if it ever does not,
                    // send nothing rather than a snapshot whose state and index disagree.
                    Snapshot saved = latestSnapshot;
                    if (saved == null || saved.lastIncludedIndex() != snapshotIndex) {
                        log.error("Node {} has no snapshot state for index {}; skipping snapshot to node {}",
                                properties.getId(), snapshotIndex, peer.getKey());
                        continue;
                    }
                    snapshotRequests.put(peer.getKey(), new InstallSnapshotRequest(
                            term,
                            properties.getId(),
                            snapshotIndex,
                            raftLog.termAt(snapshotIndex),
                            saved.state()));
                } else {
                    next = Math.min(next, lastIndex + 1);
                    long prevLogIndex = next - 1;
                    appendRequests.put(peer.getKey(), new AppendEntriesRequest(
                            term,
                            properties.getId(),
                            prevLogIndex,
                            raftLog.termAt(prevLogIndex),
                            raftLog.entriesFrom(next),
                            commitIndex));
                }
            }
        }
        for (Map.Entry<Integer, String> peer : otherPeers) {
            int peerId = peer.getKey();
            String address = peer.getValue();
            InstallSnapshotRequest snapshotRequest = snapshotRequests.get(peerId);
            if (snapshotRequest != null) {
                rpcExecutor.submit(() -> installSnapshotToPeer(peerId, address, term, snapshotRequest, round));
            } else {
                AppendEntriesRequest request = appendRequests.get(peerId);
                if (request != null) {
                    rpcExecutor.submit(() -> appendEntriesToPeer(peerId, address, term, request, round));
                }
            }
        }
    }

    /** Send one AppendEntries to one peer and handle the reply. Runs outside the lock. */
    private void appendEntriesToPeer(int peerId, String address, long term, AppendEntriesRequest request,
                                     long round) {
        synchronized (lock) {
            if (state.getRole() == RaftRole.LEADER && state.getCurrentTerm() == term) {
                boolean heartbeat = request.entries().isEmpty();
                boolean firstPeerSend = appendPeersAnnounced.add(peerId);
                boolean shouldLog;
                if (heartbeat) {
                    shouldLog = firstPeerSend;
                } else {
                    // Retrying the same unacknowledged request every heartbeat is one
                    // real send attempt; journal it again when the request changes.
                    String sendKey = request.prevLogIndex() + ":" + request.entries().size()
                            + ":" + request.leaderCommit();
                    shouldLog = !sendKey.equals(lastAppendSendKeys.get(peerId));
                    if (shouldLog) {
                        lastAppendSendKeys.put(peerId, sendKey);
                    }
                }
                if (shouldLog) {
                    Map<String, Object> sentDetails = new LinkedHashMap<>();
                    sentDetails.put("leaderId", properties.getId());
                    sentDetails.put("peerId", peerId);
                    sentDetails.put("heartbeat", heartbeat);
                    sentDetails.put("entries", request.entries().size());
                    sentDetails.put("prevLogIndex", request.prevLogIndex());
                    sentDetails.put("prevLogTerm", request.prevLogTerm());
                    sentDetails.put("leaderCommit", request.leaderCommit());
                    sentDetails.put("lastLogIndex", state.getLastLogIndex());
                    if (!heartbeat) {
                        sentDetails.put("firstEntryIndex", request.prevLogIndex() + 1);
                        sentDetails.put("lastEntryIndex", request.prevLogIndex() + request.entries().size());
                    }
                    recordEventLocked(RaftEventType.APPEND_ENTRIES_SENT, term, sentDetails);
                }
            }
        }

        AppendEntriesResponse response;
        try {
            response = peerClient.appendEntries(address, request);
        } catch (RestClientException e) {
            log.debug("Node {} got no AppendEntries reply from node {}: {}",
                    properties.getId(), peerId, e.getMessage());
            synchronized (lock) {
                if (state.getRole() == RaftRole.LEADER && state.getCurrentTerm() == term
                        && unreachableAppendPeers.add(peerId)) {
                    long currentMatch = state.getLeaderMatchIndex().getOrDefault(peerId, -1L);
                    long currentNext = state.getLeaderNextIndex().getOrDefault(peerId, -1L);
                    recordAppendEntriesResponseLocked(peerId, request, "NO_REPLY", null, false,
                            currentMatch, currentMatch, currentNext, currentNext, null, false);
                }
            }
            return; // Peer is down or slow. Try again on the next heartbeat.
        }

        synchronized (lock) {
            boolean wasUnreachable = unreachableAppendPeers.remove(peerId);
            boolean heartbeat = request.entries().isEmpty();
            boolean firstResponse = appendResponsesAnnounced.add(peerId);
            boolean logResponse = !heartbeat || !response.success() || firstResponse || wasUnreachable;
            long previousMatch = state.getLeaderMatchIndex().getOrDefault(peerId, -1L);
            long previousNext = state.getLeaderNextIndex().getOrDefault(peerId, -1L);

            if (response.term() > state.getCurrentTerm()) {
                // Another node has a higher term. An old leader must step down.
                if (logResponse) {
                    recordAppendEntriesResponseLocked(peerId, request, "HIGHER_TERM", response.term(),
                            response.success(), previousMatch, previousMatch, previousNext, previousNext,
                            null, wasUnreachable);
                }
                log.info("Node {} saw higher term {} from node {}, stepping down",
                        properties.getId(), response.term(), peerId);
                stepDown(response.term(), REASON_HIGHER_TERM, peerId);
                return;
            }
            if (state.getRole() != RaftRole.LEADER || state.getCurrentTerm() != term) {
                if (logResponse) {
                    recordAppendEntriesResponseLocked(peerId, request, "STALE_TERM", response.term(),
                            response.success(), previousMatch, previousMatch, previousNext, previousNext,
                            null, wasUnreachable);
                }
                return; // We are no longer the leader of this term.
            }
            // Any reply from a peer in our term proves it still hears us.
            lastPeerContactNanos.put(peerId, System.nanoTime());
            // The reply also confirms the heartbeat round, for linearizable reads.
            if (round > peerAckRound.getOrDefault(peerId, 0L)) {
                peerAckRound.put(peerId, round);
            }
            long requestNext = request.prevLogIndex() + 1;
            Map<Integer, Long> next = new LinkedHashMap<>(state.getLeaderNextIndex());
            if (response.success()) {
                long matched = request.prevLogIndex() + request.entries().size();
                Map<Integer, Long> match = new LinkedHashMap<>(state.getLeaderMatchIndex());
                long oldMatch = match.getOrDefault(peerId, 0L);
                long newMatch = oldMatch;
                if (matched > oldMatch) {
                    match.put(peerId, matched);
                    state.setLeaderMatchIndex(match);
                    newMatch = matched;
                }
                next.put(peerId, newMatch + 1);
                state.setLeaderNextIndex(next);
                if (logResponse) {
                    recordAppendEntriesResponseLocked(peerId, request, "ACCEPTED", response.term(), true,
                            oldMatch, newMatch, previousNext, next.getOrDefault(peerId, newMatch + 1),
                            null, wasUnreachable);
                }
                if (matched > oldMatch) {
                    Map<String, Object> progressDetails = new LinkedHashMap<>();
                    progressDetails.put("leaderId", properties.getId());
                    progressDetails.put("peerId", peerId);
                    progressDetails.put("previousMatchIndex", oldMatch);
                    progressDetails.put("matchIndex", matched);
                    progressDetails.put("lastLogIndex", state.getLastLogIndex());
                    progressDetails.put("lag", Math.max(0L, state.getLastLogIndex() - matched));
                    progressDetails.put("entries", request.entries().size());
                    recordEventLocked(RaftEventType.LOG_REPLICATION_PROGRESS,
                            state.getCurrentTerm(), progressDetails);
                }
                advanceCommitIndex();
            } else {
                // The follower's log did not match. Move nextIndex back using its hint
                // and retry on the next heartbeat. Only the current attempt can move it,
                // so a late reply from an older attempt does not undo progress.
                long hint = Math.max(1, response.conflictIndex());
                long currentNext = next.getOrDefault(peerId, 1L);
                if (currentNext == requestNext && hint < currentNext) {
                    next.put(peerId, hint);
                    state.setLeaderNextIndex(next);
                }
                if (logResponse) {
                    recordAppendEntriesResponseLocked(peerId, request, "REJECTED", response.term(), false,
                            previousMatch, previousMatch, previousNext, next.getOrDefault(peerId, currentNext),
                            response.conflictIndex(), wasUnreachable);
                }
            }
            // A reply in this term may complete reads waiting for this round.
            completeReadyReads();
        }
    }

    /** Publish one leader-side AppendEntries reply (or no reply). Lock held. */
    private void recordAppendEntriesResponseLocked(
            int peerId, AppendEntriesRequest request, String outcome, Long responseTerm,
            boolean success, long previousMatchIndex, long matchIndex, long previousNextIndex,
            long nextIndex, Long conflictIndex, boolean recovered) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("leaderId", properties.getId());
        details.put("peerId", peerId);
        details.put("outcome", outcome);
        details.put("success", success);
        details.put("entries", request.entries().size());
        details.put("heartbeat", request.entries().isEmpty());
        details.put("prevLogIndex", request.prevLogIndex());
        details.put("leaderCommit", request.leaderCommit());
        if (responseTerm != null) {
            details.put("responseTerm", responseTerm);
        }
        details.put("previousMatchIndex", previousMatchIndex);
        details.put("matchIndex", matchIndex);
        details.put("previousNextIndex", previousNextIndex);
        details.put("nextIndex", nextIndex);
        if (conflictIndex != null) {
            details.put("conflictIndex", conflictIndex);
        }
        if (recovered) {
            details.put("recovered", true);
        }
        recordEventLocked(RaftEventType.APPEND_ENTRIES_RESPONSE, request.term(), details);
    }

    /** Send one snapshot to a peer and handle the reply. Runs outside the lock. */
    private void installSnapshotToPeer(int peerId, String address, long term, InstallSnapshotRequest request,
                                       long round) {
        synchronized (lock) {
            if (state.getRole() == RaftRole.LEADER && state.getCurrentTerm() == term
                    && snapshotPeersAnnounced.add(peerId)) {
                Map<String, Object> sentDetails = new LinkedHashMap<>();
                sentDetails.put("leaderId", properties.getId());
                sentDetails.put("peerId", peerId);
                sentDetails.put("snapshotIndex", request.lastIncludedIndex());
                sentDetails.put("snapshotTerm", request.lastIncludedTerm());
                recordEventLocked(RaftEventType.SNAPSHOT_SENT, term, sentDetails);
            }
        }

        InstallSnapshotResponse response;
        try {
            response = peerClient.installSnapshot(address, request);
        } catch (RestClientException e) {
            log.debug("Node {} got no InstallSnapshot reply from node {}: {}",
                    properties.getId(), peerId, e.getMessage());
            synchronized (lock) {
                if (state.getRole() == RaftRole.LEADER && state.getCurrentTerm() == term) {
                    unreachableAppendPeers.add(peerId);
                }
            }
            return; // Peer is down or slow. Try again on the next heartbeat.
        }

        synchronized (lock) {
            if (response.term() > state.getCurrentTerm()) {
                log.info("Node {} saw higher term {} from node {}, stepping down",
                        properties.getId(), response.term(), peerId);
                stepDown(response.term(), REASON_HIGHER_TERM, peerId);
                return;
            }
            if (state.getRole() != RaftRole.LEADER || state.getCurrentTerm() != term) {
                return; // We are no longer the leader of this term.
            }
            lastPeerContactNanos.put(peerId, System.nanoTime());
            if (round > peerAckRound.getOrDefault(peerId, 0L)) {
                peerAckRound.put(peerId, round);
            }
            if (response.success()) {
                unreachableAppendPeers.remove(peerId);
                long index = request.lastIncludedIndex();
                Map<Integer, Long> match = new LinkedHashMap<>(state.getLeaderMatchIndex());
                long oldMatch = match.getOrDefault(peerId, 0L);
                if (index > oldMatch) {
                    match.put(peerId, index);
                    state.setLeaderMatchIndex(match);
                    Map<Integer, Long> next = new LinkedHashMap<>(state.getLeaderNextIndex());
                    next.put(peerId, index + 1);
                    state.setLeaderNextIndex(next);
                    Map<String, Object> progressDetails = new LinkedHashMap<>();
                    progressDetails.put("leaderId", properties.getId());
                    progressDetails.put("peerId", peerId);
                    progressDetails.put("previousMatchIndex", oldMatch);
                    progressDetails.put("matchIndex", index);
                    progressDetails.put("lastLogIndex", state.getLastLogIndex());
                    progressDetails.put("lag", Math.max(0L, state.getLastLogIndex() - index));
                    progressDetails.put("entries", 0);
                    progressDetails.put("viaSnapshot", true);
                    recordEventLocked(RaftEventType.LOG_REPLICATION_PROGRESS,
                            state.getCurrentTerm(), progressDetails);
                    advanceCommitIndex();
                }
            }
            completeReadyReads();
        }
    }

    /** How long a leader may go without a majority reply: one election timeout (the maximum). */
    private long checkQuorumTimeoutMs() {
        return Math.max(1, properties.getRaft().getElectionTimeoutMaxMs());
    }

    /**
     * True when the leader plus the peers that replied within the check-quorum
     * window form a majority. Lock held.
     */
    private boolean hasMajorityContact(long nowNanos) {
        int contact = 1; // The leader itself.
        long windowNanos = TimeUnit.MILLISECONDS.toNanos(checkQuorumTimeoutMs());
        for (Map.Entry<Integer, String> peer : otherPeers) {
            Long last = lastPeerContactNanos.get(peer.getKey());
            if (last != null && nowNanos - last <= windowNanos) {
                contact++;
            }
        }
        return contact >= quorum;
    }

    /**
     * True when the leader plus the peers that answered round (or a later round)
     * form a majority. Lock held.
     */
    private boolean hasRoundAck(long round) {
        int acks = 1; // The leader itself.
        for (Map.Entry<Integer, String> peer : otherPeers) {
            if (peerAckRound.getOrDefault(peer.getKey(), 0L) >= round) {
                acks++;
            }
        }
        return acks >= quorum;
    }

    /**
     * Complete pending reads whose heartbeat round has a majority of replies, once
     * this term's no-op and the read index are applied. Lock held, leader only.
     */
    private void completeReadyReads() {
        if (pendingReads.isEmpty() || state.getRole() != RaftRole.LEADER) {
            return;
        }
        Iterator<PendingRead> it = pendingReads.iterator();
        while (it.hasNext()) {
            PendingRead read = it.next();
            // A new leader may answer reads only after its own no-op entry commits.
            if (!hasRoundAck(read.round) || state.getCommitIndex() < leaderNoopIndex) {
                continue;
            }
            it.remove();
            // Apply runs under this lock with commit, so commitIndex is applied.
            read.result.complete(state.getCommitIndex());
        }
    }

    /** One linearizable read waiting for its heartbeat round to reach a majority. */
    private static final class PendingRead {
        final long round;
        final CompletableFuture<Long> result = new CompletableFuture<>();

        PendingRead(long round) {
            this.round = round;
        }
    }

    /**
     * Leader commit rule (Raft Figure 2): find the highest N above commitIndex
     * with log[N].term == currentTerm and a majority of nodes holding entry N.
     * Must be called while holding the lock.
     */
    private void advanceCommitIndex() {
        long lastIndex = raftLog.lastIndex();
        for (long n = lastIndex; n > state.getCommitIndex(); n--) {
            if (raftLog.termAt(n) != state.getCurrentTerm()) {
                continue;
            }
            int copies = 1; // The leader has every entry in its own log.
            for (long match : state.getLeaderMatchIndex().values()) {
                if (match >= n) {
                    copies++;
                }
            }
            if (copies >= quorum) {
                commitAndApply(n);
                return;
            }
        }
    }

    /**
     * Save the new commit index, then apply the newly committed entries to the
     * state machine in index order. Lock held.
     */
    private void commitAndApply(long newCommitIndex) {
        long oldCommitIndex = state.getCommitIndex();
        state.setCommitIndex(newCommitIndex);
        persistMetadata();
        applyCommitted(oldCommitIndex + 1, newCommitIndex);
        maybeTakeSnapshot(newCommitIndex);
        recordCommitAdvancedLocked(oldCommitIndex, newCommitIndex, false, newCommitIndex - oldCommitIndex);
    }

    /** Publish a real commit-index move. Lock held. */
    private void recordCommitAdvancedLocked(long previousCommitIndex, long commitIndex,
                                            boolean viaSnapshot, long appliedEntries) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("previousCommitIndex", previousCommitIndex);
        details.put("commitIndex", commitIndex);
        details.put("role", state.getRole().name());
        details.put("viaSnapshot", viaSnapshot);
        details.put("appliedEntries", Math.max(0L, appliedEntries));
        recordEventLocked(RaftEventType.COMMIT_INDEX_ADVANCED, state.getCurrentTerm(), details);
    }

    /**
     * Write a snapshot and trim the log after snapshot-interval entries were applied.
     * The snapshot file is saved before the log is trimmed. If the node stops
     * in between, startup drops the log entries up to the snapshot index.
     * Lock held.
     */
    private void maybeTakeSnapshot(long appliedIndex) {
        long interval = Math.max(1, properties.getRaft().getSnapshotInterval());
        if (appliedIndex - raftLog.snapshotIndex() < interval) {
            return;
        }
        long term = raftLog.termAt(appliedIndex);
        Snapshot snapshot = new Snapshot(appliedIndex, term, stateMachine.snapshot());
        snapshotStore.save(snapshot);
        latestSnapshot = snapshot;
        raftLog.compact(appliedIndex);
        state.setSnapshotIndex(appliedIndex);
        log.info("Node {} wrote snapshot at index {} (term {}) and trimmed the log ({} entries kept)",
                properties.getId(), appliedIndex, term, raftLog.lastIndex() - raftLog.snapshotIndex());
    }

    /** Apply entries fromIndex..toIndex to the state machine. Lock held. */
    private void applyCommitted(long fromIndex, long toIndex) {
        long lastIndex = raftLog.lastIndex();
        for (long i = fromIndex; i <= toIndex && i <= lastIndex; i++) {
            LogEntry entry = raftLog.get(i);
            stateMachine.apply(entry);
            CompletableFuture<LogEntry> pending = pendingWrites.remove(i);
            if (pending != null) {
                pending.complete(entry);
            }
        }
    }

    // ------------------------------------------------------------------
    // RPC handlers
    // ------------------------------------------------------------------

    /**
     * Handle RequestVote (Raft Figure 2):
     * 1. Reject if request.term < currentTerm.
     * 2. If request.term > currentTerm: update term, clear vote, become follower.
     * 3. Grant the vote only if we have not voted in this term (or voted for the
     *    same candidate) AND the candidate's log is at least as up-to-date as ours.
     * 4. Save votedFor before we reply.
     * 5. Restart the election timer when a vote is granted or the term went up.
     */
    @Override
    public RequestVoteResponse handleRequestVote(RequestVoteRequest request) {
        synchronized (lock) {
            long currentTerm = state.getCurrentTerm();
            if (request.term() < currentTerm) {
                return new RequestVoteResponse(currentTerm, false);
            }

            boolean termAdvanced = request.term() > currentTerm;
            if (termAdvanced) {
                becomeFollower(request.term(), -1, REASON_HIGHER_TERM, request.candidateId());
            }

            boolean sameCandidateAskedBefore = state.getVotedFor() == request.candidateId();
            boolean voteAvailable = state.getVotedFor() == -1 || sameCandidateAskedBefore;
            boolean logUpToDate = raftLog.isUpToDate(request.lastLogTerm(), request.lastLogIndex());

            if (voteAvailable && logUpToDate) {
                state.setVotedFor(request.candidateId());
                // Save the vote before the reply. A restart must not vote twice in one term.
                persistMetadata();
                // A node that grants a vote restarts its election timer and waits.
                resetElectionTimer();
                log.info("Node {} granted vote to node {} for term {}",
                        properties.getId(), request.candidateId(), state.getCurrentTerm());
                return new RequestVoteResponse(state.getCurrentTerm(), true);
            }

            if (termAdvanced) {
                // We moved to a higher term but did not vote. Save the new term.
                persistMetadata();
                resetElectionTimer();
            }
            return new RequestVoteResponse(state.getCurrentTerm(), false);
        }
    }

    /**
     * Handle AppendEntries (entries or a heartbeat) from a leader.
     *
     * 1. Reject if request.term < currentTerm.
     * 2. On term >= currentTerm the sender is the leader of this term:
     *    update the term if higher, stop being leader/candidate, become follower,
     *    remember leaderId, and restart the election timer.
     * 3. Check the log match at prevLogIndex/prevLogTerm. If it does not match,
     *    reject and give conflictIndex as a hint for the leader.
     * 4. Merge the entries: skip duplicates, truncate conflicting uncommitted
     *    entries, then append the new ones. Saved to disk by the log store.
     * 5. If leaderCommit is higher, advance commitIndex to
     *    min(leaderCommit, last new entry) and apply to the state machine.
     */
    @Override
    public AppendEntriesResponse handleAppendEntries(AppendEntriesRequest request) {
        synchronized (lock) {
            long currentTerm = state.getCurrentTerm();
            if (request.term() < currentTerm) {
                recordAppendEntriesReceivedLocked(request, false, "stale_term", null, null,
                        state.getLastLogIndex(), state.getCommitIndex());
                return new AppendEntriesResponse(currentTerm, false, 0);
            }

            boolean termAdvanced = request.term() > currentTerm;
            if (termAdvanced) {
                becomeFollower(request.term(), request.leaderId(), REASON_LEADER_CONTACT, request.leaderId());
                persistMetadata();
            } else {
                if (state.getRole() != RaftRole.FOLLOWER) {
                    // Same term, but a valid leader exists. Step down (leader or candidate).
                    becomeFollower(request.term(), request.leaderId(), REASON_LEADER_CONTACT, request.leaderId());
                }
                state.setLeaderId(request.leaderId());
            }

            // A valid AppendEntries from the current leader: reset the election timer.
            long now = System.currentTimeMillis();
            long previousHeartbeatTime = state.getLastHeartbeatTime();
            boolean heartbeatGap = previousHeartbeatTime > 0
                    && now - previousHeartbeatTime > properties.getRaft().getElectionTimeoutMaxMs();
            state.setLastHeartbeatTime(now);
            resetElectionTimer();

            if (!raftLog.matches(request.prevLogIndex(), request.prevLogTerm())) {
                long hint = conflictHint(request.prevLogIndex());
                recordAppendEntriesReceivedLocked(request, false, "log_mismatch", null, hint,
                        state.getLastLogIndex(), state.getCommitIndex());
                return new AppendEntriesResponse(state.getCurrentTerm(), false, hint);
            }

            int appended = 0;
            if (!request.entries().isEmpty()) {
                try {
                    appended = raftLog.mergeFromLeader(request.entries(), state.getCommitIndex());
                } catch (IllegalArgumentException | IllegalStateException e) {
                    log.error("Node {} rejected AppendEntries from node {}: {}",
                            properties.getId(), request.leaderId(), e.getMessage());
                    long conflictIndex = raftLog.lastIndex() + 1;
                    recordAppendEntriesReceivedLocked(request, false, "merge_rejected", null, conflictIndex,
                            raftLog.lastIndex(), state.getCommitIndex());
                    return new AppendEntriesResponse(state.getCurrentTerm(), false, conflictIndex);
                }
            }
            state.setLastLogIndex(raftLog.lastIndex());

            boolean heartbeat = request.entries().isEmpty();
            boolean shouldRecord = !heartbeat
                    || state.getCurrentTerm() != loggedHeartbeatTerm
                    || request.leaderId() != loggedHeartbeatLeaderId
                    || heartbeatGap;
            if (shouldRecord) {
                recordAppendEntriesReceivedLocked(request, true, "ok", appended, null,
                        state.getLastLogIndex(), state.getCommitIndex());
            }
            if (appended > 0) {
                Map<String, Object> syncedDetails = new LinkedHashMap<>();
                syncedDetails.put("leaderId", request.leaderId());
                syncedDetails.put("appendedEntries", appended);
                syncedDetails.put("entriesReceived", request.entries().size());
                syncedDetails.put("prevLogIndex", request.prevLogIndex());
                syncedDetails.put("lastLogIndex", state.getLastLogIndex());
                recordEventLocked(RaftEventType.FOLLOWER_LOG_SYNCED, state.getCurrentTerm(), syncedDetails);
            }
            loggedHeartbeatTerm = state.getCurrentTerm();
            loggedHeartbeatLeaderId = request.leaderId();

            long lastNewIndex = request.prevLogIndex() + request.entries().size();
            if (request.leaderCommit() > state.getCommitIndex()) {
                long newCommitIndex = Math.min(request.leaderCommit(), lastNewIndex);
                if (newCommitIndex > state.getCommitIndex()) {
                    commitAndApply(newCommitIndex);
                }
            }
            return new AppendEntriesResponse(state.getCurrentTerm(), true, -1);
        }
    }

    /** Publish one follower-side AppendEntries receipt. Lock held. */
    private void recordAppendEntriesReceivedLocked(
            AppendEntriesRequest request, boolean success, String outcome, Integer appendedEntries,
            Long conflictIndex, long lastLogIndex, long commitIndex) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("leaderId", request.leaderId());
        details.put("requestTerm", request.term());
        details.put("prevLogIndex", request.prevLogIndex());
        details.put("prevLogTerm", request.prevLogTerm());
        details.put("entries", request.entries().size());
        details.put("heartbeat", request.entries().isEmpty());
        details.put("leaderCommit", request.leaderCommit());
        details.put("success", success);
        details.put("outcome", outcome);
        details.put("lastLogIndex", lastLogIndex);
        details.put("commitIndex", commitIndex);
        if (appendedEntries != null) {
            details.put("appendedEntries", appendedEntries);
        }
        if (conflictIndex != null) {
            details.put("conflictIndex", conflictIndex);
        }
        recordEventLocked(RaftEventType.APPEND_ENTRIES_RECEIVED, state.getCurrentTerm(), details);
    }

    /**
     * Handle InstallSnapshot from the leader: a follower behind the leader's
     * trimmed log gets the leader's snapshot state and log position.
     *
     * 1. Reject a request with an older term.
     * 2. Otherwise the sender is the leader of its term: become follower,
     *    remember leaderId, restart the election timer.
     * 3. Ignore a snapshot at or below what we already have (snapshot or commit
     *    index); it must never roll committed state back.
     * 4. Save the snapshot file, reset the log base (keep later entries only
     *    when our entry at the snapshot index has the same term), set
     *    commitIndex to the snapshot index, save metadata, then replace the
     *    state machine with the snapshot state. Later entries stay uncommitted
     *    until AppendEntries.
     */
    @Override
    public InstallSnapshotResponse handleInstallSnapshot(InstallSnapshotRequest request) {
        synchronized (lock) {
            long currentTerm = state.getCurrentTerm();
            if (request.term() < currentTerm) {
                return new InstallSnapshotResponse(currentTerm, false);
            }
            if (request.term() > currentTerm) {
                becomeFollower(request.term(), request.leaderId(), REASON_LEADER_CONTACT, request.leaderId());
                persistMetadata();
            } else if (state.getRole() != RaftRole.FOLLOWER) {
                becomeFollower(request.term(), request.leaderId(), REASON_LEADER_CONTACT, request.leaderId());
            }
            state.setLeaderId(request.leaderId());
            state.setLastHeartbeatTime(System.currentTimeMillis());
            resetElectionTimer();

            if (request.lastIncludedIndex() <= Math.max(raftLog.snapshotIndex(), state.getCommitIndex())) {
                return new InstallSnapshotResponse(state.getCurrentTerm(), true);
            }
            Snapshot snapshot = new Snapshot(
                    request.lastIncludedIndex(), request.lastIncludedTerm(), request.state());
            snapshotStore.save(snapshot);
            latestSnapshot = snapshot;
            raftLog.resetFromSnapshot(snapshot.lastIncludedIndex(), snapshot.lastIncludedTerm());
            state.setSnapshotIndex(snapshot.lastIncludedIndex());
            long previousCommitIndex = state.getCommitIndex();
            // commitIndex is below the snapshot index here, so no committed entry is skipped.
            state.setCommitIndex(snapshot.lastIncludedIndex());
            // Save metadata before the state machine is rebuilt. If the node stops in between,
            // startup restores the same snapshot state from snapshot.json and the log.
            persistMetadata();
            stateMachine.restore(snapshot.state(), List.of());
            state.setLastLogIndex(raftLog.lastIndex());
            Map<String, Object> installedDetails = new LinkedHashMap<>();
            installedDetails.put("leaderId", request.leaderId());
            installedDetails.put("snapshotIndex", snapshot.lastIncludedIndex());
            installedDetails.put("snapshotTerm", snapshot.lastIncludedTerm());
            installedDetails.put("lastLogIndex", state.getLastLogIndex());
            installedDetails.put("commitIndex", state.getCommitIndex());
            recordEventLocked(RaftEventType.SNAPSHOT_INSTALLED, state.getCurrentTerm(), installedDetails);
            if (state.getCommitIndex() > previousCommitIndex) {
                recordCommitAdvancedLocked(previousCommitIndex, state.getCommitIndex(), true, 0);
            }
            log.info("Node {} installed snapshot at index {} (term {}) from node {} ({} log entries kept)",
                    properties.getId(), snapshot.lastIncludedIndex(), snapshot.lastIncludedTerm(),
                    request.leaderId(), raftLog.lastIndex() - raftLog.snapshotIndex());
            return new InstallSnapshotResponse(state.getCurrentTerm(), true);
        }
    }

    /**
     * Hint for the leader when the log does not match at prevLogIndex.
     * - prevLogIndex is covered by our snapshot: the leader starts after the snapshot.
     * - prevLogIndex is past our last entry: tell the leader our log ends sooner.
     * - Otherwise: go back one step (the leader's nextIndex becomes this value).
     */
    private long conflictHint(long prevLogIndex) {
        long snapshotIndex = raftLog.snapshotIndex();
        if (prevLogIndex < snapshotIndex) {
            return snapshotIndex + 1;
        }
        long lastIndex = raftLog.lastIndex();
        if (prevLogIndex > lastIndex) {
            return lastIndex + 1;
        }
        return Math.max(1, prevLogIndex);
    }

    // ------------------------------------------------------------------
    // Event publishing
    // ------------------------------------------------------------------

    private void recordEventLocked(RaftEventType type, long term, Map<String, Object> details) {
        state.getEventLog().record(type, term, details);
    }

    // ------------------------------------------------------------------
    // Read access for status and tests
    // ------------------------------------------------------------------

    public RaftState state() {
        return state;
    }

    public RaftLog log() {
        return raftLog;
    }

    public StateMachine stateMachine() {
        return stateMachine;
    }

    private static ThreadFactory daemonThreads(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }
}
