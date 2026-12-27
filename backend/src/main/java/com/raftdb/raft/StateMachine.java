package com.raftdb.raft;

import com.raftdb.storage.StateMachineStore;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The key-value state of the database.
 * It changes only when a committed log entry is applied, in index order.
 * Every apply is saved to the StateMachineStore.
 */
public class StateMachine {

    private final Map<String, String> state = new TreeMap<>();
    private final StateMachineStore store;

    public StateMachine(StateMachineStore store) {
        this.store = store;
        this.state.putAll(store.load());
    }

    /** Apply one committed entry to the key-value map and save the result. */
    public synchronized void apply(LogEntry entry) {
        applyToMap(entry.command());
        store.save(state);
    }

    /**
     * Rebuild the state from a snapshot state and then the committed log
     * entries after the snapshot, in index order. The old map is cleared first,
     * so a stale state file can never leave extra keys behind. The rebuilt
     * state is saved once at the end.
     */
    public synchronized void restore(Map<String, String> snapshotState, List<LogEntry> committedAfter) {
        state.clear();
        state.putAll(snapshotState);
        for (LogEntry entry : committedAfter) {
            applyToMap(entry.command());
        }
        store.save(state);
    }

    /** Rebuild the state from committed log entries only (no snapshot). */
    public synchronized void replay(List<LogEntry> committedEntries) {
        restore(Map.of(), committedEntries);
    }

    private void applyToMap(Command command) {
        switch (command.type()) {
            case PUT -> state.put(command.key(), command.value());
            case DELETE -> state.remove(command.key());
            case NOOP -> { }
        }
    }

    /** Value for a key, or null when the key does not exist. */
    public synchronized String get(String key) {
        return state.get(key);
    }

    /** Number of keys in the state. */
    public synchronized int size() {
        return state.size();
    }

    /** A read-only copy of the state at this moment. */
    public synchronized Map<String, String> snapshot() {
        return Collections.unmodifiableMap(new TreeMap<>(state));
    }
}
