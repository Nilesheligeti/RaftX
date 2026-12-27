package com.raftdb.kv;

import com.raftdb.config.NodeProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * Forwards a write or a linearizable read from a follower to the leader over HTTP.
 * The connect timeout is node.raft.rpc-timeout-ms.
 * The read timeout is longer: the leader answers a write only after commit, and a
 * linearizable read only after a majority confirms leadership. Both can take up
 * to node.raft.write-timeout-ms.
 */
@Component
public class KvClient {

    private final RestClient client;

    public KvClient(NodeProperties properties) {
        long connectTimeoutMs = properties.getRaft().getRpcTimeoutMs();
        long readTimeoutMs = properties.getRaft().getWriteTimeoutMs() + 1000;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        this.client = RestClient.builder()
                .requestFactory(factory)
                .build();
    }

    /** Send PUT /kv/{key} to the leader at address ("host:port"). */
    public KvWriteResponse put(String address, String key, String value) {
        KvWriteResponse response = client.put()
                .uri("http://" + address + "/kv/{key}", key)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(new PutRequest(value))
                .retrieve()
                .body(KvWriteResponse.class);
        if (response == null) {
            throw new IllegalStateException("Leader at " + address + " sent an empty reply for PUT /kv/" + key);
        }
        return response;
    }

    /** Send GET /kv/{key}?consistent=true to the leader at address ("host:port"). */
    public KvValueResponse get(String address, String key) {
        KvValueResponse response = client.get()
                .uri("http://" + address + "/kv/{key}?consistent=true", key)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(KvValueResponse.class);
        if (response == null) {
            throw new IllegalStateException("Leader at " + address + " sent an empty reply for GET /kv/" + key);
        }
        return response;
    }

    /** Send DELETE /kv/{key} to the leader at address ("host:port"). */
    public KvWriteResponse delete(String address, String key) {
        KvWriteResponse response = client.delete()
                .uri("http://" + address + "/kv/{key}", key)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(KvWriteResponse.class);
        if (response == null) {
            throw new IllegalStateException("Leader at " + address + " sent an empty reply for DELETE /kv/" + key);
        }
        return response;
    }
}
