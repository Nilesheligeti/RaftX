package com.raftdb.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.raft.LogEntry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Saves the Raft log as one JSON object per line.
 * File: <dataDir>/log.jsonl
 * Entries are stored in order with no gaps. The first stored entry is index 1
 * at first. After log compaction it is the entry right after the snapshot.
 */
public class LogStore {

    public static final String FILE_NAME = "log.jsonl";

    private final Path file;
    private final ObjectMapper mapper;

    public LogStore(Path dataDir, ObjectMapper mapper) {
        this.file = dataDir.resolve(FILE_NAME);
        this.mapper = mapper;
    }

    /**
     * Read all entries from disk, in index order.
     * A missing file means an empty log.
     * A broken line or a gap in the indexes is an error, not silently fixed.
     */
    public List<LogEntry> load() {
        if (!Files.exists(file)) {
            return new ArrayList<>();
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + file, e);
        }
        List<LogEntry> entries = new ArrayList<>();
        int lineNumber = 0;
        for (String line : lines) {
            lineNumber++;
            if (line.isBlank()) {
                continue;
            }
            LogEntry entry;
            try {
                entry = mapper.readValue(line, LogEntry.class);
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException(
                        "Bad log entry on line " + lineNumber + " of " + file + ": " + e.getMessage(), e);
            }
            long expectedIndex = entries.isEmpty() ? entry.index() : entries.get(entries.size() - 1).index() + 1;
            if (entry.index() != expectedIndex) {
                throw new IllegalStateException(
                        "Log index gap in " + file + ": expected index " + expectedIndex
                                + " but line " + lineNumber + " has index " + entry.index());
            }
            entries.add(entry);
        }
        return entries;
    }

    /** Add one entry at the end of the log file and force it to disk. */
    public void append(LogEntry entry) {
        String line = toJson(entry) + "\n";
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            try (FileChannel channel = FileChannel.open(file,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ByteBuffer buffer = ByteBuffer.wrap(line.getBytes(StandardCharsets.UTF_8));
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not append to " + file, e);
        }
    }

    /**
     * Remove entry at fromIndex and all entries after it.
     * Example: log has 1..5, truncateFrom(4) keeps 1, 2, 3.
     * Returns the entries that are kept.
     */
    public List<LogEntry> truncateFrom(long fromIndex) {
        if (fromIndex < 1) {
            throw new IllegalArgumentException("fromIndex must be 1 or more, got " + fromIndex);
        }
        List<LogEntry> kept = new ArrayList<>();
        for (LogEntry entry : load()) {
            if (entry.index() < fromIndex) {
                kept.add(entry);
            }
        }
        rewrite(kept);
        return kept;
    }

    /** Replace the whole log file with the given entries. Indexes must go up by one. */
    public void rewrite(List<LogEntry> entries) {
        StringBuilder text = new StringBuilder();
        long expectedIndex = -1;
        for (LogEntry entry : entries) {
            if (expectedIndex != -1 && entry.index() != expectedIndex) {
                throw new IllegalArgumentException(
                        "Log entries must be in order with no gaps: expected index "
                                + expectedIndex + " but got " + entry.index());
            }
            expectedIndex = entry.index() + 1;
            text.append(toJson(entry)).append('\n');
        }
        AtomicFiles.write(file, text.toString());
    }

    public Path file() {
        return file;
    }

    private String toJson(LogEntry entry) {
        try {
            return mapper.writeValueAsString(entry);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not convert log entry to JSON: " + e.getMessage(), e);
        }
    }
}
