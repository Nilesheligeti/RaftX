package com.raftdb.rpc;

/**
 * The Raft logic behind the RPC endpoints.
 * RaftRpcController moves the HTTP messages in and out.
 * The RaftNode implements this interface and owns the real rules.
 */
public interface RaftRpcHandler {

    /** Handle a vote request from a candidate. */
    RequestVoteResponse handleRequestVote(RequestVoteRequest request);

    /** Handle log entries or a heartbeat from the leader. */
    AppendEntriesResponse handleAppendEntries(AppendEntriesRequest request);

    /** Handle a snapshot from the leader (for a follower behind the compacted log). */
    InstallSnapshotResponse handleInstallSnapshot(InstallSnapshotRequest request);
}
