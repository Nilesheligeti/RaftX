package com.raftdb.rpc;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * Sent by the leader when a follower is behind the leader's compacted log.
 * The follower replaces its state with this snapshot and sets its log base
 * to lastIncludedIndex/lastIncludedTerm.
 * Body of POST /raft/install-snapshot.
 */
public record InstallSnapshotRequest(
        long term,
        int leaderId,
        long lastIncludedIndex,
        long lastIncludedTerm,
        Map<String, String> state
) {

    public InstallSnapshotRequest {
        if (term < 0) {
            throw new IllegalArgumentException("term must be 0 or more, got " + term);
        }
        if (leaderId < 1) {
            throw new IllegalArgumentException("leaderId must be 1 or more, got " + leaderId);
        }
        if (lastIncludedIndex < 1) {
            throw new IllegalArgumentException("lastIncludedIndex must be 1 or more, got " + lastIncludedIndex);
        }
        if (lastIncludedTerm < 0) {
            throw new IllegalArgumentException("lastIncludedTerm must be 0 or more, got " + lastIncludedTerm);
        }
        if (state == null) {
            throw new IllegalArgumentException("state must not be null");
        }
        TreeMap<String, String> copy = new TreeMap<>(state);
        for (Map.Entry<String, String> entry : copy.entrySet()) {
            if (entry.getValue() == null) {
                throw new IllegalArgumentException("state value for key '" + entry.getKey() + "' is null");
            }
        }
        state = Collections.unmodifiableMap(copy);
    }
}
