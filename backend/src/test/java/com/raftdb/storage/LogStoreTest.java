package com.raftdb.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.raft.Command;
import com.raftdb.raft.LogEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogStoreTest {

    @TempDir
    Path dataDir;

    private final ObjectMapper mapper = new ObjectMapper();

    private LogStore store() {
        return new LogStore(dataDir, mapper);
    }

    private static LogEntry put(long index, long term) {
        return new LogEntry(index, term, Command.put("key" + index, "value" + index));
    }

    @Test
    void loadReturnsEmptyListWhenFileIsMissing() {
        assertTrue(store().load().isEmpty());
        assertFalse(Files.exists(store().file()));
    }

    @Test
    void appendThenLoadReturnsSameEntriesInOrder() {
        LogStore store = store();
        store.append(put(1, 1));
        store.append(put(2, 1));
        store.append(new LogEntry(3, 2, Command.delete("key2")));

        List<LogEntry> loaded = new LogStore(dataDir, mapper).load();

        assertEquals(List.of(
                put(1, 1),
                put(2, 1),
                new LogEntry(3, 2, Command.delete("key2"))
        ), loaded);
    }

    @Test
    void appendStoresSpecialCharactersExactly() {
        LogStore store = store();
        String trickyValue = "line1\nline2 \"quoted\" tab\t unicode \u0939\u093f\u0902\u0926\u0940";
        LogEntry entry = new LogEntry(1, 1, Command.put("a\"b", trickyValue));

        store.append(entry);

        assertEquals(List.of(entry), store().load());
        // One entry must stay on one line, so newlines in the value must be escaped.
        try {
            assertEquals(1, Files.readAllLines(store.file()).size());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void logFileHasOneJsonObjectPerLine() throws IOException {
        LogStore store = store();
        store.append(put(1, 1));
        store.append(put(2, 1));

        List<String> lines = Files.readAllLines(store.file());

        assertEquals(2, lines.size());
        for (String line : lines) {
            assertTrue(line.startsWith("{") && line.endsWith("}"), "Not a JSON object line: " + line);
        }
    }

    @Test
    void appendCreatesMissingDataFolder() {
        Path nested = dataDir.resolve("node-3");
        LogStore nestedStore = new LogStore(nested, mapper);

        nestedStore.append(put(1, 1));

        assertEquals(List.of(put(1, 1)), new LogStore(nested, mapper).load());
    }

    @Test
    void truncateFromRemovesTheTailAndPersistsIt() {
        LogStore store = store();
        for (long i = 1; i <= 5; i++) {
            store.append(put(i, 1));
        }

        List<LogEntry> kept = store.truncateFrom(4);

        List<LogEntry> expected = List.of(put(1, 1), put(2, 1), put(3, 1));
        assertEquals(expected, kept);
        assertEquals(expected, new LogStore(dataDir, mapper).load());
    }

    @Test
    void truncateFromBeyondLastIndexKeepsEverything() {
        LogStore store = store();
        store.append(put(1, 1));
        store.append(put(2, 1));

        List<LogEntry> kept = store.truncateFrom(99);

        assertEquals(List.of(put(1, 1), put(2, 1)), kept);
        assertEquals(2, store.load().size());
    }

    @Test
    void truncateFromOneEmptiesTheLog() {
        LogStore store = store();
        store.append(put(1, 1));
        store.append(put(2, 1));

        List<LogEntry> kept = store.truncateFrom(1);

        assertTrue(kept.isEmpty());
        assertTrue(store.load().isEmpty());
    }

    @Test
    void truncateFromRejectsZeroOrNegative() {
        assertThrows(IllegalArgumentException.class, () -> store().truncateFrom(0));
        assertThrows(IllegalArgumentException.class, () -> store().truncateFrom(-5));
    }

    @Test
    void rewriteReplacesTheWholeLog() {
        LogStore store = store();
        store.append(put(1, 1));
        store.append(put(2, 1));

        List<LogEntry> replacement = List.of(
                new LogEntry(1, 3, Command.put("x", "1")),
                new LogEntry(2, 3, Command.put("y", "2"))
        );
        store.rewrite(replacement);

        assertEquals(replacement, store.load());
    }

    @Test
    void rewriteRejectsEntriesWithIndexGaps() {
        List<LogEntry> bad = List.of(put(1, 1), put(3, 1));

        assertThrows(IllegalArgumentException.class, () -> store().rewrite(bad));
    }

    @Test
    void rewriteAndLoadAcceptEntriesThatStartAboveIndexOne() {
        List<LogEntry> entries = List.of(put(6, 2), put(7, 2));

        store().rewrite(entries);

        assertEquals(entries, store().load());
    }

    @Test
    void rewriteRejectsAGapWhenEntriesStartAboveIndexOne() {
        assertThrows(IllegalArgumentException.class, () -> store().rewrite(List.of(put(6, 2), put(8, 2))));
    }

    @Test
    void loadFailsOnAGapWhenEntriesStartAboveIndexOne() throws IOException {
        String line6 = mapper.writeValueAsString(put(6, 1));
        String line8 = mapper.writeValueAsString(put(8, 1));
        Files.writeString(dataDir.resolve(LogStore.FILE_NAME), line6 + "\n" + line8 + "\n");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> store().load());
        assertTrue(error.getMessage().contains("expected index 7"));
    }

    @Test
    void truncateFromKeepsTheStartIndexAfterCompaction() {
        LogStore store = store();
        store.rewrite(List.of(put(5, 2), put(6, 2), put(7, 2)));

        List<LogEntry> kept = store.truncateFrom(7);

        assertEquals(List.of(put(5, 2), put(6, 2)), kept);
        assertEquals(kept, store().load());
    }

    @Test
    void loadFailsOnBrokenLine() throws IOException {
        Files.writeString(dataDir.resolve(LogStore.FILE_NAME), "this is not json\n");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> store().load());
        assertTrue(error.getMessage().contains("line 1"));
    }

    @Test
    void loadFailsOnIndexGap() throws IOException {
        String line1 = mapper.writeValueAsString(put(1, 1));
        String line3 = mapper.writeValueAsString(put(3, 1));
        Files.writeString(dataDir.resolve(LogStore.FILE_NAME), line1 + "\n" + line3 + "\n");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> store().load());
        assertTrue(error.getMessage().contains("expected index 2"));
    }

    @Test
    void operationsLeaveNoTempFilesBehind() throws IOException {
        LogStore store = store();
        store.append(put(1, 1));
        store.append(put(2, 1));
        store.truncateFrom(2);

        try (Stream<Path> files = Files.list(dataDir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertEquals(List.of(LogStore.FILE_NAME), names);
        }
    }
}
