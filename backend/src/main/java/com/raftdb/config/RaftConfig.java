package com.raftdb.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.raft.RaftLog;
import com.raftdb.raft.RaftState;
import com.raftdb.raft.Snapshot;
import com.raftdb.raft.StateMachine;
import com.raftdb.storage.LogStore;
import com.raftdb.storage.MetadataStore;
import com.raftdb.storage.SnapshotStore;
import com.raftdb.storage.StateMachineStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.util.Map;

@Configuration
public class RaftConfig {

    /**
     * Create the shared state of this node, and check that the node
     * configuration makes sense before the server starts.
     */
    @Bean
    public RaftState raftState(NodeProperties properties) {
        Map<Integer, String> peers = properties.peerAddresses();
        if (!peers.containsKey(properties.getId())) {
            throw new IllegalArgumentException(
                    "node.id=" + properties.getId() + " is not in node.peers='" + properties.getPeers() + "'");
        }
        if (peers.get(properties.getId()).equals(properties.selfAddress())) {
            return new RaftState(properties.getId());
        }
        // The address in the peer list should match this node's own host and port.
        throw new IllegalArgumentException(
                "node.peers maps node " + properties.getId() + " to " + peers.get(properties.getId())
                        + " but this node runs at " + properties.selfAddress());
    }

    /** Storage beans point at this node's own data folder. */
    @Bean
    public MetadataStore metadataStore(NodeProperties properties) {
        return new MetadataStore(dataDir(properties));
    }

    @Bean
    public LogStore logStore(NodeProperties properties, ObjectMapper mapper) {
        return new LogStore(dataDir(properties), mapper);
    }

    @Bean
    public StateMachineStore stateMachineStore(NodeProperties properties, ObjectMapper mapper) {
        return new StateMachineStore(dataDir(properties), mapper);
    }

    @Bean
    public SnapshotStore snapshotStore(NodeProperties properties, ObjectMapper mapper) {
        return new SnapshotStore(dataDir(properties), mapper);
    }

    /** The log loaded from disk on top of the saved snapshot, with the store behind it for saves. */
    @Bean
    public RaftLog raftLog(LogStore logStore, SnapshotStore snapshotStore) {
        Snapshot snapshot = snapshotStore.load();
        long snapshotIndex = snapshot == null ? 0 : snapshot.lastIncludedIndex();
        long snapshotTerm = snapshot == null ? 0 : snapshot.lastIncludedTerm();
        return new RaftLog(snapshotIndex, snapshotTerm, logStore.load(), logStore);
    }

    /** The key-value state loaded from disk. */
    @Bean
    public StateMachine stateMachine(StateMachineStore store) {
        return new StateMachine(store);
    }

    private static Path dataDir(NodeProperties properties) {
        return Path.of(properties.resolvedDataDir());
    }
}
