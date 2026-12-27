package com.raftdb.raft;

/** The three roles a Raft node can have. */
public enum RaftRole {
    FOLLOWER,
    CANDIDATE,
    LEADER
}
