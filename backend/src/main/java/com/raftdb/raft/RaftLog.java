package com.raftdb.raft;

import com.raftdb.storage.LogStore;

import java.util.ArrayList;
import java.util.List;

/**
 * The Raft log in memory, with a LogStore behind it so every change is saved.
 * Entry indexes start at 1. Index 0 means "no entry" and has term 0.
 *
 * A snapshot stands for every entry up to snapshotIndex. Those entries are
 * removed from the log: the oldest entry kept is snapshotIndex + 1, and
 * snapshotIndex/snapshotTerm is still known for log matching.
 */
public class RaftLog {

    private final List<LogEntry> entries = new ArrayList<>();
    private final LogStore store;
    private long snapshotIndex;
    private long snapshotTerm;

    /** A log with no snapshot (entries start at index 1). */
    public RaftLog(List<LogEntry> initialEntries, LogStore store) {
        this(0, 0, initialEntries, store);
    }

    /**
     * Build the log on top of a snapshot at snapshotIndex/snapshotTerm.
     * Loaded entries at or below the snapshot index are dropped. This also
     * cleans up a node that stopped after saving its snapshot but before
     * trimming log.jsonl. The kept entries must continue right after the
     * snapshot index with no gaps.
     */
    public RaftLog(long snapshotIndex, long snapshotTerm, List<LogEntry> initialEntries, LogStore store) {
        if (snapshotIndex < 0) {
            throw new IllegalArgumentException("snapshotIndex must be 0 or more, got " + snapshotIndex);
        }
        if (snapshotIndex == 0 && snapshotTerm != 0) {
            throw new IllegalArgumentException("snapshotTerm must be 0 when snapshotIndex is 0, got " + snapshotTerm);
        }
        if (snapshotTerm < 0) {
            throw new IllegalArgumentException("snapshotTerm must be 0 or more, got " + snapshotTerm);
        }
        this.store = store;
        this.snapshotIndex = snapshotIndex;
        this.snapshotTerm = snapshotTerm;

        List<LogEntry> kept = new ArrayList<>();
        for (LogEntry entry : initialEntries) {
            if (entry.index() <= snapshotIndex) {
                if (entry.index() == snapshotIndex && entry.term() != snapshotTerm) {
                    throw new IllegalArgumentException(
                            "Log entry " + snapshotIndex + " has term " + entry.term()
                                    + " but the snapshot has term " + snapshotTerm);
                }
                continue;
            }
            kept.add(entry);
        }
        for (int i = 0; i < kept.size(); i++) {
            long expectedIndex = snapshotIndex + 1 + i;
            if (kept.get(i).index() != expectedIndex) {
                throw new IllegalArgumentException(
                        "Initial log entries must be in order with no gaps after the snapshot: expected index "
                                + expectedIndex + " but got " + kept.get(i).index());
            }
        }
        this.entries.addAll(kept);
    }

    /** Last log index included in the snapshot, or 0 when there is no snapshot. */
    public synchronized long snapshotIndex() {
        return snapshotIndex;
    }

    /** Term of the snapshot entry, or 0 when there is no snapshot. */
    public synchronized long snapshotTerm() {
        return snapshotTerm;
    }

    /** Index of the last entry, or the snapshot index when the log has no entries. */
    public synchronized long lastIndex() {
        return snapshotIndex + entries.size();
    }

    /** Term of the last entry, or the snapshot term when the log has no entries. */
    public synchronized long lastTerm() {
        return entries.isEmpty() ? snapshotTerm : entries.get(entries.size() - 1).term();
    }

    /**
     * Term of the entry at the given index.
     * Index 0 has term 0. The snapshot index has the snapshot term.
     */
    public synchronized long termAt(long index) {
        if (index < snapshotIndex) {
            throw new IllegalArgumentException(
                    "No log entry at index " + index + " (covered by snapshot up to index " + snapshotIndex + ")");
        }
        if (index == snapshotIndex) {
            return snapshotTerm;
        }
        return get(index).term();
    }

    /** Get the entry at the given index (snapshotIndex + 1 or more). */
    public synchronized LogEntry get(long index) {
        if (index <= snapshotIndex) {
            throw new IllegalArgumentException(
                    "No log entry at index " + index + " (covered by snapshot up to index " + snapshotIndex + ")");
        }
        if (index > lastIndex()) {
            throw new IllegalArgumentException(
                    "No log entry at index " + index
                            + " (log has indexes " + (snapshotIndex + 1) + ".." + lastIndex() + ")");
        }
        return entries.get((int) (index - snapshotIndex - 1));
    }

    /**
     * True when our entry at index has the given term.
     * Index 0 matches only term 0. An index below the snapshot index cannot
     * be checked, so it does not match.
     */
    public synchronized boolean matches(long index, long term) {
        if (index < 0 || index < snapshotIndex) {
            return false;
        }
        if (index > lastIndex()) {
            return false;
        }
        return termAt(index) == term;
    }

    /**
     * Raft Figure 2 rule: is a candidate's log at least as up-to-date as ours?
     * Compare the last term first. If the terms are equal, compare the last index.
     */
    public synchronized boolean isUpToDate(long candidateLastTerm, long candidateLastIndex) {
        long ownLastTerm = lastTerm();
        if (candidateLastTerm != ownLastTerm) {
            return candidateLastTerm > ownLastTerm;
        }
        return candidateLastIndex >= lastIndex();
    }

    /** Add one entry at the end. The index must follow the last index. */
    public synchronized void append(LogEntry entry) {
        long expectedIndex = lastIndex() + 1L;
        if (entry.index() != expectedIndex) {
            throw new IllegalArgumentException(
                    "Expected entry index " + expectedIndex + " but got " + entry.index());
        }
        store.append(entry);
        entries.add(entry);
    }

    /**
     * Remove the entry at fromIndex and all entries after it.
     * Returns the entries that are kept. The snapshot index and earlier are
     * committed and cannot be truncated.
     */
    public synchronized List<LogEntry> truncateFrom(long fromIndex) {
        if (fromIndex < 1) {
            throw new IllegalArgumentException("fromIndex must be 1 or more, got " + fromIndex);
        }
        if (fromIndex <= snapshotIndex) {
            throw new IllegalArgumentException(
                    "Cannot truncate at index " + fromIndex
                            + " (covered by snapshot up to index " + snapshotIndex + ")");
        }
        List<LogEntry> kept = new ArrayList<>();
        for (LogEntry entry : entries) {
            if (entry.index() < fromIndex) {
                kept.add(entry);
            }
        }
        store.rewrite(kept);
        entries.clear();
        entries.addAll(kept);
        return List.copyOf(kept);
    }

    /**
     * Append entries received from the leader (Raft Figure 2, receiver rules 3 and 4).
     * - An entry at or below the snapshot index is already applied and skipped.
     * - An entry that already exists with the same term is skipped (a duplicate retry).
     * - An entry that already exists with a different term removes it and every later entry.
     * - Entries past the end of the log are appended.
     * A conflict at or below committedIndex is a bug: committed entries never change.
     *
     * @return number of entries actually appended (duplicates and snapshot-covered
     *         entries are not counted)
     */
    public synchronized int mergeFromLeader(List<LogEntry> newEntries, long committedIndex) {
        int appended = 0;
        for (LogEntry entry : newEntries) {
            if (entry.index() <= snapshotIndex) {
                continue;
            }
            if (entry.index() <= lastIndex()) {
                if (termAt(entry.index()) == entry.term()) {
                    continue;
                }
                if (entry.index() <= committedIndex) {
                    throw new IllegalStateException(
                            "Entry at index " + entry.index() + " conflicts with a committed entry");
                }
                truncateFrom(entry.index());
            }
            append(entry);
            appended++;
        }
        return appended;
    }

    /** All entries with index fromIndex or higher, in order. */
    public synchronized List<LogEntry> entriesFrom(long fromIndex) {
        List<LogEntry> result = new ArrayList<>();
        for (LogEntry entry : entries) {
            if (entry.index() >= fromIndex) {
                result.add(entry);
            }
        }
        return List.copyOf(result);
    }

    /** A copy of all log entries (the entries kept after the snapshot). */
    public synchronized List<LogEntry> all() {
        return List.copyOf(entries);
    }

    /**
     * Trim the log up to lastIncludedIndex after a snapshot was saved.
     * Entries up to that index are removed from memory and from log.jsonl.
     */
    public synchronized void compact(long lastIncludedIndex) {
        if (lastIncludedIndex < snapshotIndex) {
            throw new IllegalArgumentException(
                    "Cannot compact to index " + lastIncludedIndex
                            + " which is behind the snapshot index " + snapshotIndex);
        }
        if (lastIncludedIndex == snapshotIndex) {
            return;
        }
        if (lastIncludedIndex > lastIndex()) {
            throw new IllegalArgumentException(
                    "Cannot compact to index " + lastIncludedIndex
                            + " which is beyond the last log index " + lastIndex());
        }
        long term = termAt(lastIncludedIndex);
        List<LogEntry> kept = new ArrayList<>();
        for (LogEntry entry : entries) {
            if (entry.index() > lastIncludedIndex) {
                kept.add(entry);
            }
        }
        store.rewrite(kept);
        entries.clear();
        entries.addAll(kept);
        snapshotIndex = lastIncludedIndex;
        snapshotTerm = term;
    }

    /**
     * Install a snapshot received from the leader.
     * Entries after the snapshot are kept only when our log has an entry at
     * lastIncludedIndex with the same term. Otherwise the whole log is dropped.
     */
    public synchronized void resetFromSnapshot(long lastIncludedIndex, long lastIncludedTerm) {
        if (lastIncludedIndex <= snapshotIndex) {
            return;
        }
        List<LogEntry> kept = new ArrayList<>();
        if (lastIncludedIndex <= lastIndex() && termAt(lastIncludedIndex) == lastIncludedTerm) {
            for (LogEntry entry : entries) {
                if (entry.index() > lastIncludedIndex) {
                    kept.add(entry);
                }
            }
        }
        store.rewrite(kept);
        entries.clear();
        entries.addAll(kept);
        snapshotIndex = lastIncludedIndex;
        snapshotTerm = lastIncludedTerm;
    }
}
