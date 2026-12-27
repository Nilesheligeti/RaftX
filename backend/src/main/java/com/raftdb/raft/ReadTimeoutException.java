package com.raftdb.raft;

/**
 * A linearizable read could not confirm leadership with a majority within
 * node.raft.write-timeout-ms. No value was returned.
 */
public class ReadTimeoutException extends RuntimeException {

    public ReadTimeoutException(long timeoutMs) {
        super("A majority did not confirm leadership within " + timeoutMs + " ms");
    }
}
