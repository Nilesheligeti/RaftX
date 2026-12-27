package com.raftdb.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateMachineStoreTest {

    @TempDir
    Path dataDir;

    private final ObjectMapper mapper = new ObjectMapper();

    private StateMachineStore store() {
        return new StateMachineStore(dataDir, mapper);
    }

    @Test
    void loadReturnsEmptyMapWhenFileIsMissing() {
        Map<String, String> loaded = store().load();

        assertTrue(loaded.isEmpty());
        assertFalse(Files.exists(store().file()));
    }

    @Test
    void saveAndLoadRoundTrip() {
        Map<String, String> state = new TreeMap<>();
        state.put("name", "raft");
        state.put("count", "3");
        state.put("empty", "");

        store().save(state);

        assertEquals(state, new StateMachineStore(dataDir, mapper).load());
    }

    @Test
    void saveReplacesTheWholeState() {
        StateMachineStore store = store();
        Map<String, String> first = new TreeMap<>(Map.of("a", "1", "b", "2"));
        Map<String, String> second = new TreeMap<>(Map.of("a", "changed"));

        store.save(first);
        store.save(second);

        assertEquals(second, store.load());
    }

    @Test
    void handlesUnicodeAndSpecialCharacters() {
        Map<String, String> state = new TreeMap<>();
        state.put("greeting", "namaste \u0928\u092e\u0938\u094d\u0924\u0947");
        state.put("quoted", "say \"hi\"\nnext line");

        store().save(state);

        assertEquals(state, store().load());
    }

    @Test
    void emptyMapRoundTrip() {
        store().save(new TreeMap<>());

        assertTrue(store().load().isEmpty());
        assertTrue(Files.exists(store().file()));
    }

    @Test
    void stateFileIsAJsonObjectWithTheKeys() throws IOException {
        store().save(new HashMap<>(Map.of("alpha", "1", "beta", "2")));

        JsonNode root = mapper.readTree(Files.readString(store().file()));

        assertTrue(root.isObject());
        assertEquals("1", root.get("alpha").asText());
        assertEquals("2", root.get("beta").asText());
    }

    @Test
    void saveRejectsNullValue() {
        Map<String, String> state = new HashMap<>();
        state.put("a", null);

        assertThrows(IllegalArgumentException.class, () -> store().save(state));
    }

    @Test
    void saveLeavesNoTempFilesBehind() throws IOException {
        store().save(Map.of("a", "1"));

        try (Stream<Path> files = Files.list(dataDir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertEquals(List.of(StateMachineStore.FILE_NAME), names);
        }
    }
}
