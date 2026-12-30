package com.raftdb.workload;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.config.NodeProperties;
import com.raftdb.kv.KvClient;
import com.raftdb.raft.RaftNode;
import com.raftdb.raft.RaftRole;
import com.raftdb.raft.StateMachine;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.util.regex.Pattern;

/**
 * Shared plumbing for the workload controllers: leader forwarding, consensus
 * read/write helper, validation and JSON error/response helpers.
 */
public abstract class WorkloadControllerSupport {

    protected static final int MAX_IDENTIFIER_LENGTH = 128;
    protected static final int MAX_TEXT_LENGTH = 4096;
    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z0-9._-]+$");

    protected final RaftNode node;
    protected final StateMachine stateMachine;
    protected final NodeProperties properties;
    protected final ReplicatedStore store;
    protected final ObjectMapper mapper = new ObjectMapper();
    protected final WorkloadForwarder forwarder;

    /** Serializes read -> validate -> propose sequences on the leader. */
    protected final Object operationLock = new Object();

    protected WorkloadControllerSupport(RaftNode node, StateMachine stateMachine,
                                        NodeProperties properties, KvClient kvClient) {
        this.node = node;
        this.stateMachine = stateMachine;
        this.properties = properties;
        this.store = new ReplicatedStore(node, stateMachine, properties, kvClient);
        this.forwarder = new WorkloadForwarder(properties, mapper);
    }

    /**
     * If this node is not the leader, forward the whole request to the leader
     * and return its response. Returns null when this node is the leader and
     * should handle the request itself.
     */
    protected ResponseEntity<?> forwardIfFollower(String method, String path, Object body) {
        if (node.state().getRole() == RaftRole.LEADER) {
            return null;
        }
        int leaderId = node.state().getLeaderId();
        if (leaderId <= 0 || leaderId == properties.getId()) {
            return unavailable("This node is not the leader and no leader is known yet");
        }
        String address = properties.peerAddresses().get(leaderId);
        if (address == null) {
            return unavailable("Leader node " + leaderId + " is not in node.peers");
        }
        return forwarder.forward(address, method, path, body);
    }

    protected static ResponseEntity<?> ok(Object body) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    protected static ResponseEntity<?> badRequest(String message) {
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(new WorkloadErrorResponse(message));
    }

    protected static ResponseEntity<?> notFound(String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new WorkloadErrorResponse(message));
    }

    protected static ResponseEntity<?> unavailable(String message) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new WorkloadErrorResponse(message));
    }

    /** Validation for IDs that are used as key suffixes and in URL paths. */
    protected static String identifierProblem(String field, String value) {
        if (value == null || value.isBlank()) {
            return field + " must not be blank";
        }
        if (value.length() > MAX_IDENTIFIER_LENGTH) {
            return field + " must be at most " + MAX_IDENTIFIER_LENGTH + " characters";
        }
        if (!IDENTIFIER.matcher(value).matches()) {
            return field + " may contain only letters, digits, '.', '_' and '-'";
        }
        return null;
    }

    protected static String textProblem(String field, String value) {
        if (value == null) {
            return field + " is required";
        }
        if (value.length() > MAX_TEXT_LENGTH) {
            return field + " must be at most " + MAX_TEXT_LENGTH + " characters";
        }
        return null;
    }

    /** expiresAt == 0 means the entry does not expire. */
    protected static boolean isExpired(long expiresAt, long now) {
        return expiresAt > 0 && now >= expiresAt;
    }

    protected static String jsonError(String message) {
        String escaped = message.replace("\\", "\\\\").replace("\"", "\\\"");
        return "{\"error\":\"" + escaped + "\"}";
    }

    @ExceptionHandler(ReplicatedStore.UnavailableException.class)
    public ResponseEntity<?> handleUnavailable(ReplicatedStore.UnavailableException error) {
        return unavailable(error.getMessage());
    }
}
