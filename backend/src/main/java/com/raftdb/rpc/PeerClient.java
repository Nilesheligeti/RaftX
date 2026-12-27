package com.raftdb.rpc;

import com.raftdb.config.NodeProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * Calls the Raft RPC endpoints on other nodes.
 * Every call has a connect timeout and a read timeout (node.raft.rpc-timeout-ms).
 * When a peer is down or slow, the call throws a RestClientException.
 * The caller (RaftNode) treats that as "no reply" and carries on.
 */
@Component
public class PeerClient {

    public static final String REQUEST_VOTE_PATH = "/raft/request-vote";
    public static final String APPEND_ENTRIES_PATH = "/raft/append-entries";
    public static final String INSTALL_SNAPSHOT_PATH = "/raft/install-snapshot";

    private final RestClient client;

    public PeerClient(NodeProperties properties) {
        long timeoutMs = properties.getRaft().getRpcTimeoutMs();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(timeoutMs));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
        this.client = RestClient.builder()
                .requestFactory(factory)
                .build();
    }

    /** Send RequestVote to the node at address ("host:port"). */
    public RequestVoteResponse requestVote(String address, RequestVoteRequest request) {
        return post(address, REQUEST_VOTE_PATH, request, RequestVoteResponse.class);
    }

    /** Send AppendEntries (entries or heartbeat) to the node at address ("host:port"). */
    public AppendEntriesResponse appendEntries(String address, AppendEntriesRequest request) {
        return post(address, APPEND_ENTRIES_PATH, request, AppendEntriesResponse.class);
    }

    /** Send a snapshot to the node at address ("host:port"). */
    public InstallSnapshotResponse installSnapshot(String address, InstallSnapshotRequest request) {
        return post(address, INSTALL_SNAPSHOT_PATH, request, InstallSnapshotResponse.class);
    }

    private <T> T post(String address, String path, Object body, Class<T> responseType) {
        T response = client.post()
                .uri("http://" + address + path)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(responseType);
        if (response == null) {
            throw new IllegalStateException("Node at " + address + " sent an empty reply for " + path);
        }
        return response;
    }
}
