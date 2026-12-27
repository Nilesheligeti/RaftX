package com.raftdb.rpc;

import com.raftdb.raft.LogEntry;

import java.util.List;

/**
 * Sent by the leader to copy log entries and to send heartbeats.
 * Body of POST /raft/append-entries.
 * An empty entries list is a heartbeat.
 */
public record AppendEntriesRequest(
        long term,
        int leaderId,
        long prevLogIndex,
        long prevLogTerm,
        List<LogEntry> entries,
        long leaderCommit
) {

    public AppendEntriesRequest {
        if (term < 0) {
            throw new IllegalArgumentException("term must be 0 or more, got " + term);
        }
        if (leaderId < 1) {
            throw new IllegalArgumentException("leaderId must be 1 or more, got " + leaderId);
        }
        if (prevLogIndex < 0) {
            throw new IllegalArgumentException("prevLogIndex must be 0 or more, got " + prevLogIndex);
        }
        if (prevLogTerm < 0) {
            throw new IllegalArgumentException("prevLogTerm must be 0 or more, got " + prevLogTerm);
        }
        if (leaderCommit < 0) {
            throw new IllegalArgumentException("leaderCommit must be 0 or more, got " + leaderCommit);
        }
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    /** A heartbeat is an AppendEntries request with no new entries. */
    public static AppendEntriesRequest heartbeat(long term, int leaderId,
                                                 long prevLogIndex, long prevLogTerm,
                                                 long leaderCommit) {
        return new AppendEntriesRequest(term, leaderId, prevLogIndex, prevLogTerm, List.of(), leaderCommit);
    }
}
