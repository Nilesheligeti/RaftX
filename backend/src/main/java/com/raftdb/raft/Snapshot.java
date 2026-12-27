package com.raftdb.raft;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * A saved copy of the state machine at one log position.
 * The snapshot stands for every log entry up to lastIncludedIndex:
 * lastIncludedIndex/lastIncludedTerm is the log position, state is the
 * key-value map after applying all entries up to that index.
 */
public record Snapshot(long lastIncludedIndex, long lastIncludedTerm, Map<String, String> state) {

    public Snapshot {
        if (lastIncludedIndex < 1) {
            throw new IllegalArgumentException("lastIncludedIndex must be 1 or more, got " + lastIncludedIndex);
        }
        if (lastIncludedTerm < 0) {
            throw new IllegalArgumentException("lastIncludedTerm must be 0 or more, got " + lastIncludedTerm);
        }
        if (state == null) {
            throw new IllegalArgumentException("Snapshot needs a state map");
        }
        TreeMap<String, String> copy = new TreeMap<>(state);
        for (Map.Entry<String, String> entry : copy.entrySet()) {
            if (entry.getValue() == null) {
                throw new IllegalArgumentException("Snapshot value for key '" + entry.getKey() + "' is null");
            }
        }
        state = Collections.unmodifiableMap(copy);
    }
}
