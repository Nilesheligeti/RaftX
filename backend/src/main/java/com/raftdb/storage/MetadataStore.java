package com.raftdb.storage;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Saves the small set of values that must survive a restart:
 * currentTerm, votedFor and commitIndex.
 * File: <dataDir>/meta.properties
 */
public class MetadataStore {

    public static final String FILE_NAME = "meta.properties";

    private final Path file;

    public MetadataStore(Path dataDir) {
        this.file = dataDir.resolve(FILE_NAME);
    }

    /** Load saved values, or the starting values if the file does not exist yet. */
    public Metadata load() {
        if (!Files.exists(file)) {
            return Metadata.initial();
        }
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + file, e);
        }
        try {
            long currentTerm = Long.parseLong(properties.getProperty("currentTerm", "0").trim());
            int votedFor = Integer.parseInt(properties.getProperty("votedFor", "-1").trim());
            long commitIndex = Long.parseLong(properties.getProperty("commitIndex", "0").trim());
            return new Metadata(currentTerm, votedFor, commitIndex);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Bad value in " + file + ": " + e.getMessage(), e);
        }
    }

    /** Save all values as one complete file. */
    public void save(Metadata metadata) {
        Properties properties = new Properties();
        properties.setProperty("currentTerm", Long.toString(metadata.currentTerm()));
        properties.setProperty("votedFor", Integer.toString(metadata.votedFor()));
        properties.setProperty("commitIndex", Long.toString(metadata.commitIndex()));
        StringWriter text = new StringWriter();
        try {
            properties.store(text, "RaftDB node metadata");
        } catch (IOException e) {
            // StringWriter does not throw IOException.
            throw new UncheckedIOException(e);
        }
        AtomicFiles.write(file, text.toString());
    }

    public Path file() {
        return file;
    }

    /** Values saved on disk. */
    public record Metadata(long currentTerm, int votedFor, long commitIndex) {

        public Metadata {
            if (currentTerm < 0) {
                throw new IllegalArgumentException("currentTerm must be 0 or more, got " + currentTerm);
            }
            if (votedFor < -1) {
                throw new IllegalArgumentException("votedFor must be -1 or a node id, got " + votedFor);
            }
            if (commitIndex < 0) {
                throw new IllegalArgumentException("commitIndex must be 0 or more, got " + commitIndex);
            }
        }

        public static Metadata initial() {
            return new Metadata(0, -1, 0);
        }
    }
}
