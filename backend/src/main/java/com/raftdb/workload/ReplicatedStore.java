package com.raftdb.workload;

import com.raftdb.config.NodeProperties;
import com.raftdb.kv.KvClient;
import com.raftdb.kv.KvValueResponse;
import com.raftdb.kv.KvWriteResponse;
import com.raftdb.kv.NotLeaderException;
import com.raftdb.raft.Command;
import com.raftdb.raft.LogEntry;
import com.raftdb.raft.RaftNode;
import com.raftdb.raft.ReadTimeoutException;
import com.raftdb.raft.StateMachine;
import com.raftdb.raft.WriteTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.concurrent.ExecutionException;

/**
 * Small consensus-only helper shared by the workload controllers.
 *
 * Reads are linearizable: ReadIndex on this node, forwarded to the leader
 * over the KV API when this node is not the leader.
 * Writes are proposed through {@link RaftNode#propose(Command)} and forwarded
 * to the leader over the KV API when this node is not the leader.
 * No controller ever reads or writes node storage directly.
 */
public class ReplicatedStore {

    private final RaftNode node;
    private final StateMachine stateMachine;
    private final NodeProperties properties;
    private final KvClient kvClient;

    public ReplicatedStore(RaftNode node, StateMachine stateMachine,
                           NodeProperties properties, KvClient kvClient) {
        this.node = node;
        this.stateMachine = stateMachine;
        this.properties = properties;
        this.kvClient = kvClient;
    }

    /**
     * Linearizable read of the value stored under key. Returns null when the
     * key is absent at the confirmed read index.
     */
    public String read(String key) {
        try {
            node.readIndex().get();
        } catch (NotLeaderException notLeader) {
            return forwardRead(key, notLeader.leaderId());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new UnavailableException("Read was interrupted");
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof NotLeaderException notLeader) {
                return forwardRead(key, notLeader.leaderId());
            }
            if (cause instanceof ReadTimeoutException) {
                throw new UnavailableException(
                        "Read timed out before a majority confirmed leadership");
            }
            throw new UnavailableException("Read failed: " + String.valueOf(cause));
        }
        return stateMachine.get(key);
    }

    /** Propose a command as leader and wait for it to commit and apply. */
    public LogEntry write(Command command) {
        try {
            return node.propose(command).get();
        } catch (NotLeaderException notLeader) {
            return forwardWrite(command, notLeader.leaderId());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new UnavailableException("Write was interrupted");
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof NotLeaderException notLeader) {
                return forwardWrite(command, notLeader.leaderId());
            }
            if (cause instanceof WriteTimeoutException) {
                throw new UnavailableException("Write timed out before commit");
            }
            throw new UnavailableException("Write failed: " + String.valueOf(cause));
        }
    }

    private String forwardRead(String key, int leaderId) {
        String address = leaderAddress(leaderId, "read " + key);
        try {
            KvValueResponse value = kvClient.get(address, key);
            return value == null ? null : value.value();
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                return null; // The key is absent at the leader's read index.
            }
            throw new UnavailableException(
                    "Could not read " + key + " from leader node " + leaderId);
        } catch (RestClientException error) {
            throw new UnavailableException(
                    "Could not read " + key + " from leader node " + leaderId);
        }
    }

    private LogEntry forwardWrite(Command command, int leaderId) {
        String address = leaderAddress(leaderId, "write " + command.key());
        try {
            KvWriteResponse response;
            if (command.type() == Command.Type.PUT) {
                response = kvClient.put(address, command.key(), command.value());
            } else if (command.type() == Command.Type.DELETE) {
                response = kvClient.delete(address, command.key());
            } else {
                throw new UnavailableException("NOOP cannot be forwarded");
            }
            return new LogEntry(response.index(), response.term(), command);
        } catch (RestClientException error) {
            throw new UnavailableException(
                    "Could not forward write for " + command.key()
                            + " to leader node " + leaderId);
        }
    }

    private String leaderAddress(int leaderId, String action) {
        if (leaderId <= 0 || leaderId == properties.getId()) {
            throw new UnavailableException(
                    "This node is not the leader and no leader is known to " + action);
        }
        String address = properties.peerAddresses().get(leaderId);
        if (address == null) {
            throw new UnavailableException(
                    "Leader node " + leaderId + " is not in node.peers");
        }
        return address;
    }

    /** Consensus read/write failed or no leader was available. Maps to 503. */
    public static class UnavailableException extends RuntimeException {
        public UnavailableException(String message) {
            super(message);
        }
    }
}
