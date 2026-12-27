package com.raftdb.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.raft.Snapshot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Saves the newest snapshot (state machine plus log position).
 * File: <dataDir>/snapshot.json
 * The file is written whole through a temp file and an atomic move.
 */
public class SnapshotStore {

    public static final String FILE_NAME = "snapshot.json";

    private final Path file;
    private final ObjectMapper mapper;

    public SnapshotStore(Path dataDir, ObjectMapper mapper) {
        this.file = dataDir.resolve(FILE_NAME);
        this.mapper = mapper;
    }

    /** Load the saved snapshot, or null when this node has no snapshot yet. */
    public Snapshot load() {
        if (!Files.exists(file)) {
            return null;
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (text.isBlank()) {
                return null;
            }
            Snapshot snapshot = mapper.readValue(text, Snapshot.class);
            if (snapshot == null) {
                return null;
            }
            return snapshot;
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Could not read snapshot file " + file + ": " + e.getMessage(), e);
        }
    }

    /** Save the whole snapshot as one complete file. */
    public void save(Snapshot snapshot) {
        try {
            String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(snapshot);
            AtomicFiles.write(file, json + "\n");
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not convert snapshot to JSON: " + e.getMessage(), e);
        }
    }

    public Path file() {
        return file;
    }
}
