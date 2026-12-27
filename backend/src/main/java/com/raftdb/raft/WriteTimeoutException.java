package com.raftdb.raft;

/**
 * A client write was added to the leader's log but was not committed and
 * applied within node.raft.write-timeout-ms.
 * The entry may still commit later, for example after a new leader is elected.
 */
public class WriteTimeoutException extends RuntimeException {

    private final long index;
    private final long timeoutMs;

    public WriteTimeoutException(long index, long timeoutMs) {
        super("Log entry " + index + " was not committed within " + timeoutMs + " ms");
        this.index = index;
        this.timeoutMs = timeoutMs;
    }

    public long index() {
        return index;
    }

    public long timeoutMs() {
        return timeoutMs;
    }
}
