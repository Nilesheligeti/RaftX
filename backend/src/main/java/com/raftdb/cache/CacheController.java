package com.raftdb.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.raftdb.config.NodeProperties;
import com.raftdb.kv.KvClient;
import com.raftdb.raft.Command;
import com.raftdb.raft.LogEntry;
import com.raftdb.raft.RaftNode;
import com.raftdb.raft.StateMachine;
import com.raftdb.workload.WorkloadControllerSupport;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Distributed cache workload endpoints.
 *
 * Cache entries live in isolated state-machine keys under
 * {@code cache:<key>}. Every insert, update and delete is a Raft command.
 *
 * Expiration: the existing Raft state machine has no native TTL or timer
 * command (only PUT, DELETE and NOOP). Expiration is therefore implemented at
 * this API layer: the stored JSON value carries an {@code expiresAt}
 * timestamp, and an expired entry is removed lazily when it is observed by a
 * read or update. The removal itself is a normal DELETE command proposed
 * through Raft, so all replicas delete the key at the same log index. There is
 * no background sweeper because that would need a non-replicated scan.
 */
@RestController
@RequestMapping("/cache")
public class CacheController extends WorkloadControllerSupport {

    public CacheController(RaftNode node, StateMachine stateMachine,
                           NodeProperties properties, KvClient kvClient) {
        super(node, stateMachine, properties, kvClient);
    }

    @PostMapping("/entries")
    public ResponseEntity<?> insert(@RequestBody CacheInsertRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        ResponseEntity<?> forwarded = forwardIfFollower("POST", "/cache/entries", request);
        if (forwarded != null) {
            return forwarded;
        }
        String keyProblem = identifierProblem("key", request.key());
        if (keyProblem != null) {
            return badRequest(keyProblem);
        }
        String valueProblem = textProblem("value", request.value());
        if (valueProblem != null) {
            return badRequest(valueProblem);
        }
        String ttlProblem = ttlProblem(request.ttlMs());
        if (ttlProblem != null) {
            return badRequest(ttlProblem);
        }
        String key = cacheKey(request.key());
        synchronized (operationLock) {
            long now = System.currentTimeMillis();
            String raw = store.read(key);
            if (raw != null) {
                CacheEntry existing = parseEntry(raw);
                if (!isExpired(existing.expiresAt(), now)) {
                    return badRequest("Key already exists");
                }
                // The old entry is already expired: a single PUT replaces it.
            }
            long expiresAt = request.ttlMs() == null ? 0L : now + request.ttlMs();
            CacheEntry entry = new CacheEntry(request.value(), expiresAt);
            LogEntry written = store.write(Command.put(key, serialize(entry)));
            return ok(new CacheMutationResponse(written.index(), written.term(),
                    request.key(), expiresAt));
        }
    }

    @GetMapping("/entries/{key}")
    public ResponseEntity<?> read(@PathVariable("key") String key) {
        ResponseEntity<?> forwarded = forwardIfFollower("GET", "/cache/entries/" + key, null);
        if (forwarded != null) {
            return forwarded;
        }
        String keyProblem = identifierProblem("key", key);
        if (keyProblem != null) {
            return badRequest(keyProblem);
        }
        String storageKey = cacheKey(key);
        String raw = store.read(storageKey);
        if (raw == null) {
            return notFound("Key not found");
        }
        CacheEntry entry = parseEntry(raw);
        long now = System.currentTimeMillis();
        if (!isExpired(entry.expiresAt(), now)) {
            return ok(new CacheEntryResponse(key, entry.value(), entry.expiresAt()));
        }
        // Expired: remove it with a replicated DELETE. Re-check under the lock
        // so a concurrent update cannot be deleted by mistake.
        synchronized (operationLock) {
            String currentRaw = store.read(storageKey);
            if (currentRaw == null) {
                return notFound("Key expired");
            }
            CacheEntry current = parseEntry(currentRaw);
            if (!isExpired(current.expiresAt(), System.currentTimeMillis())) {
                return ok(new CacheEntryResponse(key, current.value(), current.expiresAt()));
            }
            store.write(Command.delete(storageKey));
            return notFound("Key expired");
        }
    }

    @PutMapping("/entries/{key}")
    public ResponseEntity<?> update(@PathVariable("key") String key,
                                    @RequestBody CacheUpdateRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        ResponseEntity<?> forwarded = forwardIfFollower(
                "PUT", "/cache/entries/" + key, request);
        if (forwarded != null) {
            return forwarded;
        }
        String keyProblem = identifierProblem("key", key);
        if (keyProblem != null) {
            return badRequest(keyProblem);
        }
        String valueProblem = textProblem("value", request.value());
        if (valueProblem != null) {
            return badRequest(valueProblem);
        }
        String ttlProblem = ttlProblem(request.ttlMs());
        if (ttlProblem != null) {
            return badRequest(ttlProblem);
        }
        String storageKey = cacheKey(key);
        synchronized (operationLock) {
            String raw = store.read(storageKey);
            if (raw == null) {
                return notFound("Key not found");
            }
            CacheEntry existing = parseEntry(raw);
            long now = System.currentTimeMillis();
            if (isExpired(existing.expiresAt(), now)) {
                store.write(Command.delete(storageKey));
                return notFound("Key expired");
            }
            long expiresAt = request.ttlMs() == null
                    ? existing.expiresAt()
                    : now + request.ttlMs();
            CacheEntry updated = new CacheEntry(request.value(), expiresAt);
            LogEntry entry = store.write(Command.put(storageKey, serialize(updated)));
            return ok(new CacheMutationResponse(entry.index(), entry.term(),
                    key, expiresAt));
        }
    }

    @DeleteMapping("/entries/{key}")
    public ResponseEntity<?> delete(@PathVariable("key") String key) {
        ResponseEntity<?> forwarded = forwardIfFollower("DELETE", "/cache/entries/" + key, null);
        if (forwarded != null) {
            return forwarded;
        }
        String keyProblem = identifierProblem("key", key);
        if (keyProblem != null) {
            return badRequest(keyProblem);
        }
        String storageKey = cacheKey(key);
        synchronized (operationLock) {
            if (store.read(storageKey) == null) {
                return notFound("Key not found");
            }
            LogEntry entry = store.write(Command.delete(storageKey));
            return ok(new CacheDeleteResponse(entry.index(), entry.term(), key));
        }
    }

    private static String ttlProblem(Long ttlMs) {
        if (ttlMs == null) {
            return null;
        }
        if (ttlMs <= 0) {
            return "ttlMs must be positive when provided";
        }
        if (ttlMs > Long.MAX_VALUE - System.currentTimeMillis()) {
            return "ttlMs is too large";
        }
        return null;
    }

    private CacheEntry parseEntry(String raw) {
        try {
            return mapper.readValue(raw, CacheEntry.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Stored cache entry is not valid JSON", error);
        }
    }

    private String serialize(CacheEntry entry) {
        try {
            return mapper.writeValueAsString(entry);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize cache entry", error);
        }
    }

    private static String cacheKey(String key) {
        return "cache:" + key;
    }

    public record CacheEntry(String value, long expiresAt) {
    }

    public record CacheInsertRequest(String key, String value, Long ttlMs) {
    }

    public record CacheUpdateRequest(String value, Long ttlMs) {
    }

    public record CacheEntryResponse(String key, String value, long expiresAt) {
    }

    public record CacheMutationResponse(long index, long term, String key, long expiresAt) {
    }

    public record CacheDeleteResponse(long index, long term, String key) {
    }
}
