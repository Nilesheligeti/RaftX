package com.raftdb.rpc;

/**
 * Sent by a candidate to ask for a vote. Body of POST /raft/request-vote.
 */
public record RequestVoteRequest(
        long term,
        int candidateId,
        long lastLogIndex,
        long lastLogTerm
) {

    public RequestVoteRequest {
        if (term < 0) {
            throw new IllegalArgumentException("term must be 0 or more, got " + term);
        }
        if (candidateId < 1) {
            throw new IllegalArgumentException("candidateId must be 1 or more, got " + candidateId);
        }
        if (lastLogIndex < 0) {
            throw new IllegalArgumentException("lastLogIndex must be 0 or more, got " + lastLogIndex);
        }
        if (lastLogTerm < 0) {
            throw new IllegalArgumentException("lastLogTerm must be 0 or more, got " + lastLogTerm);
        }
    }
}
