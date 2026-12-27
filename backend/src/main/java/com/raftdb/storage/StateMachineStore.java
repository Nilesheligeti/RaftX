package com.raftdb.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

/**
 * Saves the key-value state (the result of applying committed log entries).
 * File: <dataDir>/state.json
 * Keys are sorted, so the file text is stable.
 */
public class StateMachineStore {

    public static final String FILE_NAME = "state.json";

    private static final TypeReference<TreeMap<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final Path file;
    private final ObjectMapper mapper;

    public StateMachineStore(Path dataDir, ObjectMapper mapper) {
        this.file = dataDir.resolve(FILE_NAME);
        this.mapper = mapper;
    }

    /** Load the saved key-value map. A missing file means empty state. */
    public Map<String, String> load() {
        if (!Files.exists(file)) {
            return new TreeMap<>();
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (text.isBlank()) {
                return new TreeMap<>();
            }
            TreeMap<String, String> state = mapper.readValue(text, MAP_TYPE);
            return state == null ? new TreeMap<>() : new TreeMap<>(state);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read state file " + file + ": " + e.getMessage(), e);
        }
    }

    /** Save the whole key-value map as one complete file. */
    public void save(Map<String, String> state) {
        TreeMap<String, String> sorted = new TreeMap<>(state);
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (entry.getValue() == null) {
                throw new IllegalArgumentException("State value for key '" + entry.getKey() + "' is null");
            }
        }
        try {
            String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(sorted);
            AtomicFiles.write(file, json + "\n");
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not convert state to JSON: " + e.getMessage(), e);
        }
    }

    public Path file() {
        return file;
    }
}
