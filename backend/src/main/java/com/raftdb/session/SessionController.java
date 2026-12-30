package com.raftdb.session;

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
 * User session workload endpoints.
 *
 * Sessions live in isolated state-machine keys under {@code session:<id>}.
 * Create, update, delete and explicit expire are replicated Raft commands.
 *
 * Expiration: the Raft state machine has no native TTL command, so TTL is
 * stored in the session value as {@code expiresAt} (epoch milliseconds).
 * Expired sessions are removed lazily on read or update with a normal DELETE
 * command through Raft, and clients can also request immediate expiration
 * with {@code POST /sessions/{id}/expire} (also a replicated DELETE). There is
 * no non-replicated background expiry timer.
 */
@RestController
@RequestMapping("/sessions")
public class SessionController extends WorkloadControllerSupport {

    static final long DEFAULT_TTL_MS = 1_800_000L; // 30 minutes

    public SessionController(RaftNode node, StateMachine stateMachine,
                             NodeProperties properties, KvClient kvClient) {
        super(node, stateMachine, properties, kvClient);
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody SessionCreateRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        ResponseEntity<?> forwarded = forwardIfFollower("POST", "/sessions", request);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("sessionId", request.sessionId());
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        String userProblem = identifierProblem("userId", request.userId());
        if (userProblem != null) {
            return badRequest(userProblem);
        }
        String data = request.data() == null ? "" : request.data();
        String dataProblem = textProblem("data", data);
        if (dataProblem != null) {
            return badRequest(dataProblem);
        }
        Long ttlMs = request.ttlMs() == null ? DEFAULT_TTL_MS : request.ttlMs();
        String ttlProblem = ttlProblem(ttlMs);
        if (ttlProblem != null) {
            return badRequest(ttlProblem);
        }
        long now = System.currentTimeMillis();
        long expiresAt = now + ttlMs;
        String key = sessionKey(request.sessionId());
        synchronized (operationLock) {
            String raw = store.read(key);
            if (raw != null) {
                SessionState existing = parseSession(raw);
                if (!isExpired(existing.expiresAt(), now)) {
                    return badRequest("Session already exists");
                }
                // The old session is already expired: a single PUT replaces it.
            }
            SessionState state = new SessionState(
                    request.sessionId(), request.userId(), data, now, now, expiresAt);
            LogEntry entry = store.write(Command.put(key, serialize(state)));
            return ok(new SessionMutationResponse(
                    entry.index(), entry.term(), state.sessionId(), state.expiresAt()));
        }
    }

    @GetMapping("/{sessionId}")
    public ResponseEntity<?> retrieve(@PathVariable("sessionId") String sessionId) {
        ResponseEntity<?> forwarded = forwardIfFollower(
                "GET", "/sessions/" + sessionId, null);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("sessionId", sessionId);
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        String key = sessionKey(sessionId);
        String raw = store.read(key);
        if (raw == null) {
            return notFound("Session not found");
        }
        SessionState state = parseSession(raw);
        long now = System.currentTimeMillis();
        if (!isExpired(state.expiresAt(), now)) {
            return ok(state);
        }
        synchronized (operationLock) {
            String currentRaw = store.read(key);
            if (currentRaw == null) {
                return notFound("Session expired");
            }
            SessionState current = parseSession(currentRaw);
            if (!isExpired(current.expiresAt(), System.currentTimeMillis())) {
                return ok(current);
            }
            store.write(Command.delete(key));
            return notFound("Session expired");
        }
    }

    @PutMapping("/{sessionId}")
    public ResponseEntity<?> update(@PathVariable("sessionId") String sessionId,
                                    @RequestBody SessionUpdateRequest request) {
        if (request == null) {
            return badRequest("Request body is required");
        }
        ResponseEntity<?> forwarded = forwardIfFollower(
                "PUT", "/sessions/" + sessionId, request);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("sessionId", sessionId);
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        if (request.userId() == null && request.data() == null && request.ttlMs() == null) {
            return badRequest("At least one of userId, data or ttlMs is required");
        }
        if (request.userId() != null) {
            String userProblem = identifierProblem("userId", request.userId());
            if (userProblem != null) {
                return badRequest(userProblem);
            }
        }
        if (request.data() != null) {
            String dataProblem = textProblem("data", request.data());
            if (dataProblem != null) {
                return badRequest(dataProblem);
            }
        }
        if (request.ttlMs() != null) {
            String ttlProblem = ttlProblem(request.ttlMs());
            if (ttlProblem != null) {
                return badRequest(ttlProblem);
            }
        }
        String key = sessionKey(sessionId);
        synchronized (operationLock) {
            String raw = store.read(key);
            if (raw == null) {
                return notFound("Session not found");
            }
            SessionState existing = parseSession(raw);
            long now = System.currentTimeMillis();
            if (isExpired(existing.expiresAt(), now)) {
                store.write(Command.delete(key));
                return notFound("Session expired");
            }
            String userId = request.userId() == null ? existing.userId() : request.userId();
            String data = request.data() == null ? existing.data() : request.data();
            long expiresAt = request.ttlMs() == null
                    ? existing.expiresAt()
                    : now + request.ttlMs();
            SessionState updated = new SessionState(
                    sessionId, userId, data, existing.createdAt(), now, expiresAt);
            LogEntry entry = store.write(Command.put(key, serialize(updated)));
            return ok(new SessionMutationResponse(
                    entry.index(), entry.term(), sessionId, expiresAt));
        }
    }

    @DeleteMapping("/{sessionId}")
    public ResponseEntity<?> delete(@PathVariable("sessionId") String sessionId) {
        ResponseEntity<?> forwarded = forwardIfFollower(
                "DELETE", "/sessions/" + sessionId, null);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("sessionId", sessionId);
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        String key = sessionKey(sessionId);
        synchronized (operationLock) {
            if (store.read(key) == null) {
                return notFound("Session not found");
            }
            LogEntry entry = store.write(Command.delete(key));
            return ok(new SessionDeleteResponse(entry.index(), entry.term(), sessionId));
        }
    }

    @PostMapping("/{sessionId}/expire")
    public ResponseEntity<?> expire(@PathVariable("sessionId") String sessionId) {
        ResponseEntity<?> forwarded = forwardIfFollower(
                "POST", "/sessions/" + sessionId + "/expire", null);
        if (forwarded != null) {
            return forwarded;
        }
        String idProblem = identifierProblem("sessionId", sessionId);
        if (idProblem != null) {
            return badRequest(idProblem);
        }
        String key = sessionKey(sessionId);
        synchronized (operationLock) {
            if (store.read(key) == null) {
                return notFound("Session not found");
            }
            LogEntry entry = store.write(Command.delete(key));
            return ok(new SessionExpireResponse(
                    entry.index(), entry.term(), sessionId, true));
        }
    }

    private static String ttlProblem(long ttlMs) {
        if (ttlMs <= 0) {
            return "ttlMs must be positive";
        }
        if (ttlMs > Long.MAX_VALUE - System.currentTimeMillis()) {
            return "ttlMs is too large";
        }
        return null;
    }

    private SessionState parseSession(String raw) {
        try {
            return mapper.readValue(raw, SessionState.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Stored session is not valid JSON", error);
        }
    }

    private String serialize(SessionState state) {
        try {
            return mapper.writeValueAsString(state);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize session", error);
        }
    }

    private static String sessionKey(String sessionId) {
        return "session:" + sessionId;
    }

    public record SessionState(String sessionId, String userId, String data,
                               long createdAt, long updatedAt, long expiresAt) {
    }

    public record SessionCreateRequest(String sessionId, String userId,
                                       String data, Long ttlMs) {
    }

    public record SessionUpdateRequest(String userId, String data, Long ttlMs) {
    }

    public record SessionMutationResponse(long index, long term,
                                          String sessionId, long expiresAt) {
    }

    public record SessionDeleteResponse(long index, long term, String sessionId) {
    }

    public record SessionExpireResponse(long index, long term,
                                        String sessionId, boolean expired) {
    }
}
