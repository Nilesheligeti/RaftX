package com.raftdb.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// A very long election timeout keeps this single test node a follower with term 0
// while the test runs. Leader election is tested in RaftNodeTest.
@SpringBootTest(properties = {
        "node.raft.election-timeout-min-ms=600000",
        "node.raft.election-timeout-max-ms=600000"
})
@AutoConfigureMockMvc
class StatusControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void statusReturnsRealNodeConfigAndStartingState() throws Exception {
        mockMvc.perform(get("/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodeId").value(1))
                .andExpect(jsonPath("$.host").value("localhost"))
                .andExpect(jsonPath("$.port").value(8081))
                .andExpect(jsonPath("$.dataDir").value("data/node-1"))
                .andExpect(jsonPath("$.role").value("FOLLOWER"))
                .andExpect(jsonPath("$.currentTerm").value(0))
                .andExpect(jsonPath("$.votedFor").value(-1))
                .andExpect(jsonPath("$.leaderId").value(-1))
                .andExpect(jsonPath("$.lastLogIndex").value(0))
                .andExpect(jsonPath("$.commitIndex").value(0))
                .andExpect(jsonPath("$.snapshotIndex").value(0))
                .andExpect(jsonPath("$.peers.length()").value(3))
                .andExpect(jsonPath("$.peers[1].id").value(2))
                .andExpect(jsonPath("$.peers[1].address").value("localhost:8082"))
                .andExpect(jsonPath("$.bootId").isNotEmpty())
                .andExpect(jsonPath("$.events.length()").value(1))
                .andExpect(jsonPath("$.events[0].seq").value(1))
                .andExpect(jsonPath("$.events[0].nodeId").value(1))
                .andExpect(jsonPath("$.events[0].type").value("NODE_STARTED"))
                .andExpect(jsonPath("$.events[0].term").value(0))
                .andExpect(jsonPath("$.events[0].timestampMs").isNumber())
                .andExpect(jsonPath("$.events[0].details.role").value("FOLLOWER"))
                .andExpect(jsonPath("$.events[0].details.lastLogIndex").value(0))
                .andExpect(jsonPath("$.events[0].details.commitIndex").value(0));
    }

    @Test
    void statusAllowsDashboardOrigin() throws Exception {
        mockMvc.perform(get("/status").header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
    }
}
