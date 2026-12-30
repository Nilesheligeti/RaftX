package com.raftdb.workload;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.raftdb.config.NodeProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Forwards a whole workload HTTP request from a follower to the leader.
 *
 * The read-modify-write logic (for example checking stock and deducting it)
 * runs on the leader under its operation lock. This makes concurrent
 * requests that arrive at different nodes serialize on the same node instead
 * of racing in separate follower-local locks.
 *
 * Uses the JDK HttpClient so the leader's status code and body (including
 * 400/404/503 error JSON) are passed through unchanged.
 */
public class WorkloadForwarder {

    private final HttpClient client;
    private final ObjectMapper mapper;
    private final Duration requestTimeout;

    public WorkloadForwarder(NodeProperties properties, ObjectMapper mapper) {
        long connectTimeoutMs = properties.getRaft().getRpcTimeoutMs();
        long readTimeoutMs = properties.getRaft().getWriteTimeoutMs() + 2000;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        this.requestTimeout = Duration.ofMillis(readTimeoutMs);
        this.mapper = mapper;
    }

    public ResponseEntity<?> forward(String address, String method, String path, Object body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://" + address + path))
                    .timeout(requestTimeout)
                    .header("Accept", MediaType.APPLICATION_JSON_VALUE);
            if (body == null) {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                builder.header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .method(method, HttpRequest.BodyPublishers.ofString(
                                mapper.writeValueAsString(body), StandardCharsets.UTF_8));
            }
            HttpResponse<String> response = client.send(
                    builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return jsonResponse(response.statusCode(), response.body());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return jsonResponse(HttpStatus.SERVICE_UNAVAILABLE.value(),
                    errorBody("Request forwarding was interrupted"));
        } catch (JsonProcessingException error) {
            return jsonResponse(HttpStatus.BAD_REQUEST.value(),
                    errorBody("Could not serialize forwarded request"));
        } catch (IOException error) {
            return jsonResponse(HttpStatus.SERVICE_UNAVAILABLE.value(),
                    errorBody("Could not forward request to the leader: " + error.getMessage()));
        }
    }

    private String errorBody(String message) {
        try {
            return mapper.writeValueAsString(new WorkloadErrorResponse(message));
        } catch (Exception ignored) {
            return "{\"error\":\"Could not forward request to the leader\"}";
        }
    }

    private static ResponseEntity<?> jsonResponse(int status, String body) {
        String payload = body == null ? "" : body;
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload);
    }
}
