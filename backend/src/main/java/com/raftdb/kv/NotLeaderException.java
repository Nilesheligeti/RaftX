package com.raftdb.kv;

/**
 * This node cannot take a write because it is not the leader.
 * leaderId is the leader this node knows, or -1 when it knows none yet.
 */
public class NotLeaderException extends RuntimeException {

    private final int leaderId;

    public NotLeaderException(int leaderId) {
        super(leaderId >= 0
                ? "This node is not the leader (known leader: node " + leaderId + ")"
                : "This node is not the leader (no leader known yet)");
        this.leaderId = leaderId;
    }

    public int leaderId() {
        return leaderId;
    }
}
