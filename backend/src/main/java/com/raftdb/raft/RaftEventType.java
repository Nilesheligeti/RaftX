package com.raftdb.raft;

/**
 * Real consensus events emitted by a Raft node.
 *
 * These are observations of state changes and RPCs that already happen in
 * RaftNode. Publishing an event never changes the Raft algorithm.
 */
public enum RaftEventType {
    NODE_STARTED,
    ELECTION_TIMEOUT,
    ELECTION_STARTED,
    VOTE_REQUEST_SENT,
    VOTE_REQUEST_RESPONSE,
    VOTE_COUNT_UPDATED,
    ELECTION_FAILED,
    LEADER_ELECTED,
    LEADER_STEPPED_DOWN,
    APPEND_ENTRIES_SENT,
    APPEND_ENTRIES_RECEIVED,
    APPEND_ENTRIES_RESPONSE,
    LOG_REPLICATION_PROGRESS,
    FOLLOWER_LOG_SYNCED,
    COMMIT_INDEX_ADVANCED,
    SNAPSHOT_SENT,
    SNAPSHOT_INSTALLED
}
