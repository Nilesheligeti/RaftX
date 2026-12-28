package com.raftdb.kv;

import com.raftdb.config.NodeProperties;
import com.raftdb.raft.Command;
import com.raftdb.raft.LogEntry;
import com.raftdb.raft.RaftNode;
import com.raftdb.raft.ReadTimeoutException;
import com.raftdb.raft.StateMachine;
import com.raftdb.raft.WriteTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Map;
import java.util.concurrent.ExecutionException;

/**
 * Key-value endpoints.
 * - PUT and DELETE are writes: the leader adds them to the log, waits for
 *   commit and apply, then replies. A follower forwards the write to the leader.
 * - GET reads from the local state machine by default (see ARCHITECTURE section 8).
 * - GET with ?consistent=true is a linearizable read: the leader confirms with
 *   a majority (ReadIndex), waits for the read index to be applied, then reads.
 *   A follower forwards this read to the leader.
 */
@RestController
@RequestMapping("/kv")
public class KvController {

    /** Public demo safety limits. They protect the cluster from huge log entries. */
    static final int MAX_KEY_LENGTH = 256;
    static final int MAX_VALUE_LENGTH = 8192;

    private final RaftNode node;
    private final StateMachine stateMachine;
    private final NodeProperties properties;
    private final KvClient kvClient;

    public KvController(RaftNode node, StateMachine stateMachine, NodeProperties properties, KvClient kvClient) {
        this.node = node;
        this.stateMachine = stateMachine;
        this.properties = properties;
        this.kvClient = kvClient;
    }

    @PutMapping("/{key}")
    public ResponseEntity<?> put(@PathVariable("key") String key, @RequestBody PutRequest request) {
        String keyProblem = keyProblem(key);
        if (keyProblem != null) {
            return badRequest(keyProblem);
        }
        if (request == null || request.value() == null) {
            return badRequest("PUT needs a JSON body with a value");
        }
        if (request.value().length() > MAX_VALUE_LENGTH) {
            return badRequest("Value must be at most " + MAX_VALUE_LENGTH + " characters");
        }
        return write(Command.put(key, request.value()));
    }

    @DeleteMapping("/{key}")
    public ResponseEntity<?> delete(@PathVariable("key") String key) {
        String keyProblem = keyProblem(key);
        if (keyProblem != null) {
            return badRequest(keyProblem);
        }
        return write(Command.delete(key));
    }

    @GetMapping("/{key}")
    public ResponseEntity<?> get(@PathVariable("key") String key,
                                 @RequestParam(name = "consistent", defaultValue = "false") boolean consistent) {
        String keyProblem = keyProblem(key);
        if (keyProblem != null) {
            return badRequest(keyProblem);
        }
        if (consistent) {
            return consistentRead(key);
        }
        String value = stateMachine.get(key);
        if (value == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Key not found", "key", key));
        }
        return ResponseEntity.ok(new KvValueResponse(key, value));
    }

    /** Linearizable read: ReadIndex on the leader, or forward to the leader. */
    private ResponseEntity<?> consistentRead(String key) {
        try {
            node.readIndex().get();
        } catch (NotLeaderException notLeader) {
            return forwardRead(key, notLeader.leaderId());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Read was interrupted"));
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof NotLeaderException notLeader) {
                return forwardRead(key, notLeader.leaderId());
            }
            if (cause instanceof ReadTimeoutException) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(Map.of("error", "Read timed out before a majority confirmed leadership",
                                "leaderId", node.state().getLeaderId()));
            }
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Read failed: " + String.valueOf(cause)));
        }
        // Every entry up to the read index is applied, so a missing key is truly absent there.
        String value = stateMachine.get(key);
        if (value == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Key not found", "key", key));
        }
        return ResponseEntity.ok(new KvValueResponse(key, value));
    }

    /** This node cannot answer the linearizable read: forward it to the known leader. */
    private ResponseEntity<?> forwardRead(String key, int leaderId) {
        if (leaderId == -1 || leaderId == properties.getId()) {
            return noLeader(leaderId);
        }
        String address = properties.peerAddresses().get(leaderId);
        if (address == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Leader node " + leaderId + " is not in node.peers",
                            "leaderId", leaderId));
        }
        try {
            return ResponseEntity.ok(kvClient.get(address, key));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                // Pass the leader's 404 body through: the key was absent at the read index.
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(e.getResponseBodyAsString());
            }
            return forwardReadFailed(leaderId);
        } catch (RestClientException e) {
            return forwardReadFailed(leaderId);
        }
    }

    private static ResponseEntity<?> forwardReadFailed(int leaderId) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "Could not forward read to leader node " + leaderId,
                        "leaderId", leaderId));
    }

    private static ResponseEntity<?> noLeader(int leaderId) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "This node is not the leader and no leader is known yet",
                        "leaderId", leaderId));
    }

    private ResponseEntity<?> write(Command command) {
        LogEntry entry;
        try {
            entry = node.propose(command).get();
        } catch (NotLeaderException notLeader) {
            return forwardOrReject(command, notLeader.leaderId());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Write was interrupted"));
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof NotLeaderException notLeader) {
                return forwardOrReject(command, notLeader.leaderId());
            }
            if (cause instanceof WriteTimeoutException) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(Map.of("error", "Write timed out before commit",
                                "leaderId", node.state().getLeaderId()));
            }
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Write failed: " + String.valueOf(cause)));
        }
        return ResponseEntity.ok(new KvWriteResponse(entry.index(), entry.term()));
    }

    /** This node is not the leader: forward the write if the leader is known. */
    private ResponseEntity<?> forwardOrReject(Command command, int leaderId) {
        if (leaderId == -1 || leaderId == properties.getId()) {
            return noLeader(leaderId);
        }
        String address = properties.peerAddresses().get(leaderId);
        if (address == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Leader node " + leaderId + " is not in node.peers",
                            "leaderId", leaderId));
        }
        try {
            KvWriteResponse response;
            if (command.type() == Command.Type.PUT) {
                response = kvClient.put(address, command.key(), command.value());
            } else {
                response = kvClient.delete(address, command.key());
            }
            return ResponseEntity.ok(response);
        } catch (RestClientException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Could not forward write to leader node " + leaderId,
                            "leaderId", leaderId));
        }
    }

    private static String keyProblem(String key) {
        if (key == null || key.isBlank()) {
            return "Key must not be blank";
        }
        if (key.length() > MAX_KEY_LENGTH) {
            return "Key must be at most " + MAX_KEY_LENGTH + " characters";
        }
        return null;
    }

    private static ResponseEntity<?> badRequest(String message) {
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }
}
