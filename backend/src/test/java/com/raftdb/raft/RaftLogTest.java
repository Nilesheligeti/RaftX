package com.raftdb.raft;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.storage.LogStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RaftLogTest {

    @TempDir
    Path dataDir;

    private final ObjectMapper mapper = new ObjectMapper();

    private LogStore store() {
        return new LogStore(dataDir, mapper);
    }

    private RaftLog newLog(List<LogEntry> entries) {
        LogStore store = store();
        if (entries != null && !entries.isEmpty()) {
            store.rewrite(entries);
        }
        return new RaftLog(store.load(), store);
    }

    private static LogEntry entry(long index, long term) {
        return new LogEntry(index, term, Command.put("k" + index, "v" + index));
    }

    @Test
    void emptyLogHasIndexAndTermZero() {
        RaftLog log = newLog(null);

        assertEquals(0, log.lastIndex());
        assertEquals(0, log.lastTerm());
        assertEquals(0, log.termAt(0));
        assertTrue(log.all().isEmpty());
    }

    @Test
    void appendAddsToMemoryAndDisk() {
        RaftLog log = newLog(null);

        log.append(entry(1, 1));
        log.append(entry(2, 1));
        log.append(entry(3, 2));

        assertEquals(3, log.lastIndex());
        assertEquals(2, log.lastTerm());
        assertEquals(List.of(entry(1, 1), entry(2, 1), entry(3, 2)), log.all());

        // A new log built from the same folder sees the same entries.
        RaftLog reloaded = new RaftLog(store().load(), store());
        assertEquals(log.all(), reloaded.all());
    }

    @Test
    void appendRejectsWrongIndex() {
        RaftLog log = newLog(null);
        log.append(entry(1, 1));

        assertThrows(IllegalArgumentException.class, () -> log.append(entry(3, 1)));
        assertThrows(IllegalArgumentException.class, () -> log.append(entry(1, 1)));
        assertEquals(1, log.lastIndex());
    }

    @Test
    void getAndTermAtValidateTheIndex() {
        RaftLog log = newLog(List.of(entry(1, 1), entry(2, 3)));

        assertEquals(3, log.termAt(2));
        assertEquals(entry(1, 1), log.get(1));
        assertThrows(IllegalArgumentException.class, () -> log.get(0));
        assertThrows(IllegalArgumentException.class, () -> log.get(3));
        assertThrows(IllegalArgumentException.class, () -> log.termAt(5));
    }

    @Test
    void matchesChecksIndexAndTerm() {
        RaftLog log = newLog(List.of(entry(1, 1), entry(2, 1), entry(3, 2)));

        assertTrue(log.matches(0, 0));
        assertFalse(log.matches(0, 1));
        assertTrue(log.matches(2, 1));
        assertFalse(log.matches(2, 2));
        assertFalse(log.matches(4, 2));
        assertFalse(log.matches(-1, 0));
    }

    @Test
    void isUpToDateComparesTermFirstThenIndex() {
        // Own log: last index 3, last term 2.
        RaftLog log = newLog(List.of(entry(1, 1), entry(2, 1), entry(3, 2)));

        // Higher last term wins, even with a shorter log.
        assertTrue(log.isUpToDate(3, 1));
        assertFalse(log.isUpToDate(1, 10));
        // Same last term: longer or equal log wins.
        assertTrue(log.isUpToDate(2, 3));
        assertTrue(log.isUpToDate(2, 4));
        assertFalse(log.isUpToDate(2, 2));
        // Empty log is behind any non-empty log.
        assertFalse(log.isUpToDate(0, 0));
    }

    @Test
    void truncateFromRemovesTheTailInMemoryAndOnDisk() {
        RaftLog log = newLog(List.of(entry(1, 1), entry(2, 1), entry(3, 2), entry(4, 2)));

        List<LogEntry> kept = log.truncateFrom(3);

        assertEquals(List.of(entry(1, 1), entry(2, 1)), kept);
        assertEquals(2, log.lastIndex());
        assertEquals(1, log.lastTerm());
        assertEquals(kept, store().load());
    }

    @Test
    void entriesFromReturnsTheRequestedTail() {
        RaftLog log = newLog(List.of(entry(1, 1), entry(2, 1), entry(3, 2)));

        assertEquals(List.of(entry(2, 1), entry(3, 2)), log.entriesFrom(2));
        assertEquals(log.all(), log.entriesFrom(1));
        assertTrue(log.entriesFrom(10).isEmpty());
    }

    @Test
    void constructorRejectsIndexGaps() {
        LogStore store = store();
        assertThrows(IllegalArgumentException.class,
                () -> new RaftLog(List.of(entry(1, 1), entry(3, 1)), store));
    }

    @Test
    void compactTrimsEntriesButKeepsTheSnapshotPosition() {
        RaftLog log = newLog(List.of(entry(1, 1), entry(2, 1), entry(3, 1), entry(4, 2), entry(5, 2)));

        log.compact(3);

        assertEquals(List.of(entry(4, 2), entry(5, 2)), log.all());
        assertEquals(3, log.snapshotIndex());
        assertEquals(1, log.snapshotTerm());
        assertEquals(5, log.lastIndex());
        assertEquals(2, log.lastTerm());
        assertEquals(1, log.termAt(3), "the snapshot index keeps its term for log matching");
        assertTrue(log.matches(3, 1));
        assertFalse(log.matches(3, 2));
        assertFalse(log.matches(2, 1), "entries below the snapshot can no longer be checked");
        assertThrows(IllegalArgumentException.class, () -> log.get(3));
        assertThrows(IllegalArgumentException.class, () -> log.termAt(2));
        assertThrows(IllegalArgumentException.class, () -> log.termAt(0));
        assertThrows(IllegalArgumentException.class, () -> log.truncateFrom(3));
        assertEquals(List.of(entry(4, 2), entry(5, 2)), log.entriesFrom(1));

        // Disk has only the kept entries, and a fresh log built on the snapshot reloads the same range.
        assertEquals(List.of(entry(4, 2), entry(5, 2)), store().load());
        RaftLog reloaded = new RaftLog(3, 1, store().load(), store());
        assertEquals(List.of(entry(4, 2), entry(5, 2)), reloaded.all());
        assertEquals(5, reloaded.lastIndex());

        // New entries continue right after the snapshot.
        log.append(entry(6, 2));
        assertEquals(6, log.lastIndex());
        assertEquals(entry(6, 2), log.get(6));
    }

    @Test
    void constructorDropsEntriesCoveredByTheSnapshotAndChecksTheBase() {
        // A crash after saving the snapshot but before trimming log.jsonl leaves old entries in the file.
        RaftLog log = new RaftLog(3, 1,
                List.of(entry(1, 1), entry(2, 1), entry(3, 1), entry(4, 2)), store());
        assertEquals(List.of(entry(4, 2)), log.all());
        assertEquals(4, log.lastIndex());

        assertThrows(IllegalArgumentException.class,
                () -> new RaftLog(3, 9, List.of(entry(1, 1), entry(2, 1), entry(3, 1), entry(4, 2)), store()));
        assertThrows(IllegalArgumentException.class,
                () -> new RaftLog(3, 1, List.of(entry(5, 2)), store()));
        assertThrows(IllegalArgumentException.class,
                () -> new RaftLog(0, 1, List.of(entry(1, 1)), store()));
    }

    @Test
    void mergeFromLeaderSkipsEntriesCoveredByTheSnapshot() {
        RaftLog log = new RaftLog(3, 1,
                List.of(entry(1, 1), entry(2, 1), entry(3, 1), entry(4, 2)), store());

        int appended = log.mergeFromLeader(List.of(entry(2, 1), entry(3, 1), entry(4, 2)), 3);

        assertEquals(0, appended);
        assertEquals(List.of(entry(4, 2)), log.all());
        assertEquals(4, log.lastIndex());
    }

    @Test
    void mergeFromLeaderCountsOnlyNewlyAppendedEntries() {
        RaftLog log = newLog(List.of(entry(1, 1)));

        int appended = log.mergeFromLeader(List.of(entry(1, 1), entry(2, 1), entry(3, 1)), 1);

        assertEquals(2, appended);
        assertEquals(List.of(entry(1, 1), entry(2, 1), entry(3, 1)), log.all());
    }

    @Test
    void resetFromSnapshotKeepsOnlyAMatchingSuffix() {
        RaftLog matching = newLog(List.of(entry(1, 1), entry(2, 1), entry(3, 1), entry(4, 2), entry(5, 2)));
        matching.resetFromSnapshot(3, 1);
        assertEquals(3, matching.snapshotIndex());
        assertEquals(1, matching.snapshotTerm());
        assertEquals(List.of(entry(4, 2), entry(5, 2)), matching.all());
        assertEquals(List.of(entry(4, 2), entry(5, 2)), store().load());

        RaftLog conflicting = new RaftLog(0, 0,
                List.of(entry(1, 1), entry(2, 1), entry(3, 2), entry(4, 2)), store());
        conflicting.resetFromSnapshot(3, 1);
        assertEquals(3, conflicting.snapshotIndex());
        assertEquals(1, conflicting.snapshotTerm());
        assertEquals(3, conflicting.lastIndex());
        assertEquals(1, conflicting.lastTerm());
        assertTrue(conflicting.all().isEmpty());
        assertTrue(store().load().isEmpty());
        assertEquals(1, conflicting.termAt(3), "the snapshot term is the term at the snapshot index");
    }

    @Test
    void staleSnapshotDoesNotChangeTheLog() {
        RaftLog log = new RaftLog(3, 1,
                List.of(entry(4, 2), entry(5, 2)), store());

        log.resetFromSnapshot(2, 1);

        assertEquals(3, log.snapshotIndex());
        assertEquals(List.of(entry(4, 2), entry(5, 2)), log.all());
    }
}
