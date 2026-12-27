package com.raftdb.raft;

/**
 * One entry in the Raft log.
 * index starts at 1 and grows by one for each entry.
 * term is the leader term when the entry was added.
 */
public record LogEntry(long index, long term, Command command) {

    public LogEntry {
        if (index < 1) {
            throw new IllegalArgumentException("Log index must be 1 or more, got " + index);
        }
        if (term < 0) {
            throw new IllegalArgumentException("Log term must be 0 or more, got " + term);
        }
        if (command == null) {
            throw new IllegalArgumentException("Log entry needs a command");
        }
    }
}
