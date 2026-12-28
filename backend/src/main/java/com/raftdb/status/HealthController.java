package com.raftdb.status;

import com.raftdb.config.NodeProperties;
import com.raftdb.raft.RaftState;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lightweight liveness check used by container platforms and the gateway.
 * It only proves that this node's Spring Boot process is up; the real Raft
 * state is reported by GET /status.
 */
@RestController
public class HealthController {

    private final NodeProperties properties;
    private final RaftState state;

    public HealthController(NodeProperties properties, RaftState state) {
        this.properties = properties;
        this.state = state;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("service", "raftdb");
        body.put("nodeId", properties.getId());
        body.put("role", state.getRole().name());
        return body;
    }
}
