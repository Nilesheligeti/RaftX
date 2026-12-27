package com.raftdb.rpc;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * HTTP endpoints for the Raft RPCs. Other nodes call these.
 * Bad request bodies (missing fields, wrong values) get HTTP 400 from Spring
 * before the Raft logic runs.
 */
@RestController
@RequestMapping("/raft")
public class RaftRpcController {

    private final ObjectProvider<RaftRpcHandler> handlers;

    public RaftRpcController(ObjectProvider<RaftRpcHandler> handlers) {
        this.handlers = handlers;
    }

    @PostMapping("/request-vote")
    public ResponseEntity<?> requestVote(@RequestBody RequestVoteRequest request) {
        RaftRpcHandler handler = handlers.getIfAvailable();
        if (handler == null) {
            return coreNotReady();
        }
        return ResponseEntity.ok(handler.handleRequestVote(request));
    }

    @PostMapping("/append-entries")
    public ResponseEntity<?> appendEntries(@RequestBody AppendEntriesRequest request) {
        RaftRpcHandler handler = handlers.getIfAvailable();
        if (handler == null) {
            return coreNotReady();
        }
        return ResponseEntity.ok(handler.handleAppendEntries(request));
    }

    @PostMapping("/install-snapshot")
    public ResponseEntity<?> installSnapshot(@RequestBody InstallSnapshotRequest request) {
        RaftRpcHandler handler = handlers.getIfAvailable();
        if (handler == null) {
            return coreNotReady();
        }
        return ResponseEntity.ok(handler.handleInstallSnapshot(request));
    }

    /**
     * Defensive reply when no Raft handler bean exists (not possible in a
     * normal build). The node is running, but it cannot take part in consensus.
     */
    private ResponseEntity<Map<String, String>> coreNotReady() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "Raft core is not ready on this node"));
    }
}
