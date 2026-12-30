package com.raftdb.status;

import com.raftdb.config.NodeProperties;
import com.raftdb.raft.RaftEvent;
import com.raftdb.raft.RaftEventLog;
import com.raftdb.raft.RaftState;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * GET /status returns the real current state of this node.
 * The dashboard uses it to show the cluster.
 */
@RestController
public class StatusController {

    private final NodeProperties properties;
    private final RaftState state;
    private final long startedAt = System.currentTimeMillis();

    public StatusController(NodeProperties properties, RaftState state) {
        this.properties = properties;
        this.state = state;
    }

    @GetMapping("/status")
    public StatusResponse status() {
        Map<Integer, Long> matchIndex = state.getLeaderMatchIndex();
        Map<Integer, Long> nextIndex = state.getLeaderNextIndex();
        List<PeerInfo> peers = properties.peerAddresses().entrySet().stream()
                .map(entry -> new PeerInfo(
                        entry.getKey(),
                        entry.getValue(),
                        matchIndex.getOrDefault(entry.getKey(), -1L),
                        nextIndex.getOrDefault(entry.getKey(), -1L)))
                .toList();

        return new StatusResponse(
                properties.getId(),
                properties.getHost(),
                properties.getPort(),
                properties.resolvedDataDir(),
                state.getRole().name(),
                state.getCurrentTerm(),
                state.getVotedFor(),
                state.getLeaderId(),
                state.getLastLogIndex(),
                state.getCommitIndex(),
                state.getSnapshotIndex(),
                state.getLastHeartbeatTime(),
                System.currentTimeMillis() - startedAt,
                peers,
                state.getBootId(),
                state.getEventLog().recent(RaftEventLog.RECENT_LIMIT)
        );
    }

    public record StatusResponse(
            int nodeId,
            String host,
            int port,
            String dataDir,
            String role,
            long currentTerm,
            int votedFor,
            int leaderId,
            long lastLogIndex,
            long commitIndex,
            long snapshotIndex,
            long lastHeartbeatTime,
            long uptimeMs,
            List<PeerInfo> peers,
            String bootId,
            List<RaftEvent> events
    ) {
    }

    /** matchIndex and nextIndex are -1 when this node is not the leader. */
    public record PeerInfo(int id, String address, long matchIndex, long nextIndex) {
    }
}
