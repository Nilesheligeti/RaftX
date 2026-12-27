package com.raftdb.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.raftdb.storage.MetadataStore.Metadata;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MetadataStoreTest {

    @TempDir
    Path dataDir;

    @Test
    void loadReturnsStartingValuesWhenFileIsMissing() {
        MetadataStore store = new MetadataStore(dataDir);

        Metadata loaded = store.load();

        assertEquals(new Metadata(0, -1, 0), loaded);
        assertFalse(Files.exists(store.file()));
    }

    @Test
    void saveAndLoadRoundTrip() {
        MetadataStore store = new MetadataStore(dataDir);
        Metadata saved = new Metadata(5, 2, 17);

        store.save(saved);

        assertEquals(saved, new MetadataStore(dataDir).load());
    }

    @Test
    void saveOverwritesPreviousValues() {
        MetadataStore store = new MetadataStore(dataDir);
        store.save(new Metadata(1, 1, 3));
        store.save(new Metadata(4, -1, 9));

        assertEquals(new Metadata(4, -1, 9), store.load());
    }

    @Test
    void saveCreatesMissingDataFolder() {
        Path nested = dataDir.resolve("node-2").resolve("nested");
        MetadataStore store = new MetadataStore(nested);

        store.save(new Metadata(2, 1, 0));

        assertEquals(new Metadata(2, 1, 0), store.load());
    }

    @Test
    void saveLeavesNoTempFilesBehind() throws IOException {
        MetadataStore store = new MetadataStore(dataDir);

        store.save(new Metadata(3, 1, 2));

        try (Stream<Path> files = Files.list(dataDir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertEquals(List.of(MetadataStore.FILE_NAME), names);
        }
    }

    @Test
    void loadFailsOnBadNumber() throws IOException {
        MetadataStore store = new MetadataStore(dataDir);
        Files.writeString(store.file(), "currentTerm=abc\nvotedFor=1\ncommitIndex=0\n");

        assertThrows(IllegalStateException.class, store::load);
    }

    @Test
    void metadataRejectsInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> new Metadata(-1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new Metadata(0, -2, 0));
        assertThrows(IllegalArgumentException.class, () -> new Metadata(0, 1, -1));
    }
}
