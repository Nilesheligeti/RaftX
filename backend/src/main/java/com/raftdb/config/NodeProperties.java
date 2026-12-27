package com.raftdb.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * All settings for one node. Values come from application.properties,
 * environment variables or command line arguments (for example --node.id=2).
 */
@ConfigurationProperties(prefix = "node")
public class NodeProperties {

    /** Unique id of this node (1, 2 or 3). */
    private int id = 1;

    /** HTTP port of this node. */
    private int port = 8081;

    /** Host name other nodes use to reach this node. */
    private String host = "localhost";

    /** All nodes in the cluster, including this node. Format: id@host:port,id@host:port,... */
    private String peers = "1@localhost:8081,2@localhost:8082,3@localhost:8083";

    /** Folder for this node's files. Empty means data/node-<id>. */
    private String dataDir = "";

    private Raft raft = new Raft();

    /**
     * Parse the peers string into a map: node id -> "host:port".
     * The order in the string is kept.
     */
    public Map<Integer, String> peerAddresses() {
        Map<Integer, String> result = new LinkedHashMap<>();
        if (peers == null) {
            return result;
        }
        for (String rawPart : peers.split(",")) {
            String part = rawPart.trim();
            if (part.isEmpty()) {
                continue;
            }
            String[] idAndAddress = part.split("@", 2);
            if (idAndAddress.length != 2 || idAndAddress[1].isBlank()) {
                throw new IllegalArgumentException(
                        "Bad peer entry '" + part + "'. Expected id@host:port");
            }
            int peerId;
            try {
                peerId = Integer.parseInt(idAndAddress[0].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "Bad node id in peer entry '" + part + "'. Expected a number");
            }
            result.put(peerId, idAndAddress[1].trim());
        }
        return result;
    }

    /** Address of this node, for example "localhost:8081". */
    public String selfAddress() {
        return host + ":" + port;
    }

    /** Data folder of this node. */
    public String resolvedDataDir() {
        return (dataDir == null || dataDir.isBlank()) ? "data/node-" + id : dataDir;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public String getPeers() {
        return peers;
    }

    public void setPeers(String peers) {
        this.peers = peers;
    }

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public Raft getRaft() {
        return raft;
    }

    public void setRaft(Raft raft) {
        this.raft = raft;
    }

    /** Raft timing settings (milliseconds) and the snapshot interval (entries). */
    public static class Raft {

        /** How often the leader sends a heartbeat. */
        private long heartbeatMs = 150;

        /** Lower bound of the random election timeout. */
        private long electionTimeoutMinMs = 500;

        /** Upper bound of the random election timeout. */
        private long electionTimeoutMaxMs = 800;

        /** HTTP timeout for calls between nodes. */
        private long rpcTimeoutMs = 300;

        /** How long a client write waits for commit. */
        private long writeTimeoutMs = 3000;

        /** Applied entries after which a node writes a snapshot and trims the log. */
        private long snapshotInterval = 100;

        /** Fixed random seed for tests. Null means use a normal random source. */
        private Long randomSeed;

        public long getHeartbeatMs() {
            return heartbeatMs;
        }

        public void setHeartbeatMs(long heartbeatMs) {
            this.heartbeatMs = heartbeatMs;
        }

        public long getElectionTimeoutMinMs() {
            return electionTimeoutMinMs;
        }

        public void setElectionTimeoutMinMs(long electionTimeoutMinMs) {
            this.electionTimeoutMinMs = electionTimeoutMinMs;
        }

        public long getElectionTimeoutMaxMs() {
            return electionTimeoutMaxMs;
        }

        public void setElectionTimeoutMaxMs(long electionTimeoutMaxMs) {
            this.electionTimeoutMaxMs = electionTimeoutMaxMs;
        }

        public long getRpcTimeoutMs() {
            return rpcTimeoutMs;
        }

        public void setRpcTimeoutMs(long rpcTimeoutMs) {
            this.rpcTimeoutMs = rpcTimeoutMs;
        }

        public long getWriteTimeoutMs() {
            return writeTimeoutMs;
        }

        public void setWriteTimeoutMs(long writeTimeoutMs) {
            this.writeTimeoutMs = writeTimeoutMs;
        }

        public long getSnapshotInterval() {
            return snapshotInterval;
        }

        public void setSnapshotInterval(long snapshotInterval) {
            this.snapshotInterval = snapshotInterval;
        }

        public Long getRandomSeed() {
            return randomSeed;
        }

        public void setRandomSeed(Long randomSeed) {
            this.randomSeed = randomSeed;
        }
    }
}
