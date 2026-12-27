package com.raftdb.rpc;

/**
 * Reply to AppendEntries.
 * success=true: the follower's log matched prevLogIndex/prevLogTerm and the entries were stored.
 * success=false: the log did not match. conflictIndex is a hint for the leader:
 *                the first index the leader should try next. -1 when success is true.
 */
public record AppendEntriesResponse(long term, boolean success, long conflictIndex) {

    public AppendEntriesResponse {
        if (term < 0) {
            throw new IllegalArgumentException("term must be 0 or more, got " + term);
        }
        if (success && conflictIndex != -1) {
            throw new IllegalArgumentException("conflictIndex must be -1 when success is true");
        }
        if (!success && conflictIndex < 0) {
            throw new IllegalArgumentException("conflictIndex must be 0 or more when success is false");
        }
    }
}
