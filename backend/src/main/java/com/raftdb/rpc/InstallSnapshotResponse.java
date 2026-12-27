package com.raftdb.rpc;

/**
 * Reply to InstallSnapshot.
 * success=true: the follower now holds this snapshot (or one that already covers it).
 * success=false: the request term was older than the follower's term.
 */
public record InstallSnapshotResponse(long term, boolean success) {

    public InstallSnapshotResponse {
        if (term < 0) {
            throw new IllegalArgumentException("term must be 0 or more, got " + term);
        }
    }
}
