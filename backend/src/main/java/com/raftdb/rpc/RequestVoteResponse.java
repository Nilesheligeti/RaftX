package com.raftdb.rpc;

/**
 * Reply to RequestVote.
 * term is the responder's current term, so the candidate can update itself.
 */
public record RequestVoteResponse(long term, boolean voteGranted) {

    public RequestVoteResponse {
        if (term < 0) {
            throw new IllegalArgumentException("term must be 0 or more, got " + term);
        }
    }
}
