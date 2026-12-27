package com.raftdb.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.raft.Snapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotStoreTest {

    @TempDir
    Path dataDir;

    private final ObjectMapper mapper = new ObjectMapper();

    private SnapshotStore store() {
        return new SnapshotStore(dataDir, mapper);
    }

    @Test
    void loadReturnsNullWhenFileIsMissing() {
        assertNull(store().load());
        assertFalse(Files.exists(store().file()));
    }

    @Test
    void saveThenLoadReturnsSamePositionAndState() {
        Snapshot snapshot = new Snapshot(12, 4, Map.of("b", "2", "a", "1"));

        store().save(snapshot);

        Snapshot loaded = new SnapshotStore(dataDir, mapper).load();
        assertEquals(12, loaded.lastIncludedIndex());
        assertEquals(4, loaded.lastIncludedTerm());
        assertEquals(Map.of("a", "1", "b", "2"), loaded.state());
        assertEquals(snapshot, loaded);
    }

    @Test
    void saveOverwritesTheOlderSnapshot() {
        store().save(new Snapshot(5, 1, Map.of("a", "1")));
        store().save(new Snapshot(9, 3, Map.of("a", "1", "b", "2")));

        Snapshot loaded = store().load();
        assertEquals(9, loaded.lastIncludedIndex());
        assertEquals(3, loaded.lastIncludedTerm());
        assertEquals(Map.of("a", "1", "b", "2"), loaded.state());
    }

    @Test
    void snapshotStateIsASortedReadOnlyCopy() {
        TreeMap<String, String> state = new TreeMap<>();
        state.put("z", "26");
        state.put("a", "1");
        Snapshot snapshot = new Snapshot(1, 1, state);
        state.put("later", "x");

        assertEquals(List.of("a", "z"), List.copyOf(snapshot.state().keySet()));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.state().put("c", "3"));
    }

    @Test
    void snapshotRejectsBadValues() {
        assertThrows(IllegalArgumentException.class, () -> new Snapshot(0, 1, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new Snapshot(1, -1, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new Snapshot(1, 1, null));
    }

    @Test
    void loadFailsOnBrokenJson() throws IOException {
        Files.writeString(dataDir.resolve(SnapshotStore.FILE_NAME), "not json\n");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> store().load());
        assertTrue(error.getMessage().contains("snapshot"), error.getMessage());
    }

    @Test
    void saveLeavesNoTempFilesBehind() throws IOException {
        store().save(new Snapshot(1, 1, Map.of("a", "1")));
        store().save(new Snapshot(2, 1, Map.of("a", "2")));

        try (Stream<Path> files = Files.list(dataDir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertEquals(List.of(SnapshotStore.FILE_NAME), names);
        }
    }
}
