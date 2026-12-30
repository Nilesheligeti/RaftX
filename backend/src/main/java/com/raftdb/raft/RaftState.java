package com.raftdb.raft;

import java.util.Map;
import java.util.UUID;

/**
 * Raft state of one node, shared by the Raft logic and the status endpoint.
 * The Raft logic keeps these fields up to date;
 * GET /status and the dashboard read them.
 */
public class RaftState {

    private final int nodeId;
    /** Unique per running node process, so event sequences from restart do not collide. */
    private final String bootId = UUID.randomUUID().toString();
    /** Real consensus events observed by this running node. */
    private final RaftEventLog eventLog;

    private volatile RaftRole role = RaftRole.FOLLOWER;
    private volatile long currentTerm = 0;
    /** Candidate id we voted for in currentTerm, or -1. */
    private volatile int votedFor = -1;
    /** Node id of the leader we know, or -1. */
    private volatile int leaderId = -1;
    private volatile long lastLogIndex = 0;
    private volatile long commitIndex = 0;
    /** Last log index included in the newest snapshot on disk. 0 means no snapshot. */
    private volatile long snapshotIndex = 0;
    /** Time of the last leader heartbeat sent (leader) or received (follower), in epoch milliseconds. 0 means never. */
    private volatile long lastHeartbeatTime = 0;
    /** Leader only: highest log index known to be copied on each peer. Empty when not leader. */
    private volatile Map<Integer, Long> leaderMatchIndex = Map.of();
    /** Leader only: next log index to send to each peer. Empty when not leader. */
    private volatile Map<Integer, Long> leaderNextIndex = Map.of();

    public RaftState(int nodeId) {
        this.nodeId = nodeId;
        this.eventLog = new RaftEventLog(nodeId);
    }

    public int getNodeId() {
        return nodeId;
    }

    public String getBootId() {
        return bootId;
    }

    public RaftEventLog getEventLog() {
        return eventLog;
    }

    public RaftRole getRole() {
        return role;
    }

    public void setRole(RaftRole role) {
        this.role = role;
    }

    public long getCurrentTerm() {
        return currentTerm;
    }

    public void setCurrentTerm(long currentTerm) {
        this.currentTerm = currentTerm;
    }

    public int getVotedFor() {
        return votedFor;
    }

    public void setVotedFor(int votedFor) {
        this.votedFor = votedFor;
    }

    public int getLeaderId() {
        return leaderId;
    }

    public void setLeaderId(int leaderId) {
        this.leaderId = leaderId;
    }

    public long getLastLogIndex() {
        return lastLogIndex;
    }

    public void setLastLogIndex(long lastLogIndex) {
        this.lastLogIndex = lastLogIndex;
    }

    public long getCommitIndex() {
        return commitIndex;
    }

    public void setCommitIndex(long commitIndex) {
        this.commitIndex = commitIndex;
    }

    public long getSnapshotIndex() {
        return snapshotIndex;
    }

    public void setSnapshotIndex(long snapshotIndex) {
        this.snapshotIndex = snapshotIndex;
    }

    public long getLastHeartbeatTime() {
        return lastHeartbeatTime;
    }

    public void setLastHeartbeatTime(long lastHeartbeatTime) {
        this.lastHeartbeatTime = lastHeartbeatTime;
    }

    public Map<Integer, Long> getLeaderMatchIndex() {
        return leaderMatchIndex;
    }

    public void setLeaderMatchIndex(Map<Integer, Long> leaderMatchIndex) {
        this.leaderMatchIndex = leaderMatchIndex;
    }

    public Map<Integer, Long> getLeaderNextIndex() {
        return leaderNextIndex;
    }

    public void setLeaderNextIndex(Map<Integer, Long> leaderNextIndex) {
        this.leaderNextIndex = leaderNextIndex;
    }
}
