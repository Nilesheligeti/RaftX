package com.raftdb.raft;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.storage.StateMachineStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StateMachineTest {

    @TempDir
    Path dataDir;

    private final ObjectMapper mapper = new ObjectMapper();

    private StateMachineStore store() {
        return new StateMachineStore(dataDir, mapper);
    }

    private static LogEntry put(long index, String key, String value) {
        return new LogEntry(index, 1, Command.put(key, value));
    }

    private static LogEntry delete(long index, String key) {
        return new LogEntry(index, 1, Command.delete(key));
    }

    @Test
    void startsEmptyWhenNoStateFileExists() {
        StateMachine machine = new StateMachine(store());

        assertEquals(0, machine.size());
        assertNull(machine.get("missing"));
    }

    @Test
    void applyPutStoresAndSavesTheValue() {
        StateMachine machine = new StateMachine(store());

        machine.apply(put(1, "name", "raft"));

        assertEquals("raft", machine.get("name"));
        // A new state machine on the same folder loads the saved value.
        assertEquals("raft", new StateMachine(store()).get("name"));
    }

    @Test
    void applyPutOverwritesPreviousValue() {
        StateMachine machine = new StateMachine(store());

        machine.apply(put(1, "count", "1"));
        machine.apply(put(2, "count", "2"));

        assertEquals("2", machine.get("count"));
        assertEquals(1, machine.size());
    }

    @Test
    void applyDeleteRemovesTheKey() {
        StateMachine machine = new StateMachine(store());
        machine.apply(put(1, "a", "1"));
        machine.apply(put(2, "b", "2"));

        machine.apply(delete(3, "a"));

        assertNull(machine.get("a"));
        assertEquals("2", machine.get("b"));
        assertNull(new StateMachine(store()).get("a"));
    }

    @Test
    void deleteOfMissingKeyDoesNothing() {
        StateMachine machine = new StateMachine(store());
        machine.apply(put(1, "a", "1"));

        machine.apply(delete(2, "missing"));

        assertEquals(1, machine.size());
        assertEquals("1", machine.get("a"));
    }

    @Test
    void replayRebuildsStateFromEntriesAndDropsOldKeys() {
        StateMachine machine = new StateMachine(store());
        machine.apply(put(1, "stale", "old"));

        machine.replay(List.of(put(1, "a", "1"), put(2, "b", "2"), delete(3, "a")));

        assertNull(machine.get("stale"));
        assertNull(machine.get("a"));
        assertEquals("2", machine.get("b"));
        assertEquals(Map.of("b", "2"), new StateMachine(store()).snapshot());
    }

    @Test
    void replayOfNoEntriesClearsSavedState() {
        StateMachine machine = new StateMachine(store());
        machine.apply(put(1, "a", "1"));

        machine.replay(List.of());

        assertEquals(0, machine.size());
        assertEquals(0, new StateMachine(store()).size());
    }

    @Test
    void applyAndReplayIgnoreNoopEntries() {
        StateMachine machine = new StateMachine(store());
        machine.apply(put(1, "a", "1"));

        machine.apply(new LogEntry(2, 1, Command.noop()));

        assertEquals(Map.of("a", "1"), machine.snapshot());
        assertEquals(Map.of("a", "1"), new StateMachine(store()).snapshot());

        machine.replay(List.of(put(1, "a", "1"), new LogEntry(2, 1, Command.noop())));

        assertEquals(Map.of("a", "1"), machine.snapshot());
    }

    @Test
    void restoreStartsFromSnapshotStateThenAppliesLaterEntries() {
        StateMachine machine = new StateMachine(store());
        machine.apply(put(1, "stale", "old"));

        machine.restore(Map.of("a", "1", "b", "2"),
                List.of(put(4, "b", "2-new"), delete(5, "a"), new LogEntry(6, 2, Command.noop())));

        assertEquals(Map.of("b", "2-new"), machine.snapshot());
        assertEquals(Map.of("b", "2-new"), new StateMachine(store()).snapshot());
    }

    @Test
    void snapshotIsAReadOnlyCopy() {
        StateMachine machine = new StateMachine(store());
        machine.apply(put(1, "a", "1"));

        Map<String, String> snapshot = machine.snapshot();
        machine.apply(put(2, "b", "2"));

        assertEquals(Map.of("a", "1"), snapshot);
        assertEquals(2, machine.snapshot().size());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put("c", "3"));
    }
}
