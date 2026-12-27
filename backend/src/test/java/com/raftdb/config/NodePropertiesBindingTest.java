package com.raftdb.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Proves that node.* and the nested node.raft.* properties really reach NodeProperties.
 * Election timeouts are set very long so the test node never starts an election.
 */
@SpringBootTest(properties = {
        "node.id=2",
        "node.port=8082",
        "node.host=localhost",
        "node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083",
        "node.raft.heartbeat-ms=111",
        "node.raft.election-timeout-min-ms=222000",
        "node.raft.election-timeout-max-ms=333000",
        "node.raft.rpc-timeout-ms=44",
        "node.raft.write-timeout-ms=55"
})
class NodePropertiesBindingTest {

    @Autowired
    private NodeProperties properties;

    @Test
    void bindsNodeValues() {
        assertEquals(2, properties.getId());
        assertEquals(8082, properties.getPort());
        assertEquals("localhost", properties.getHost());
        assertEquals(3, properties.peerAddresses().size());
        assertEquals("localhost:8082", properties.peerAddresses().get(2));
        assertEquals("localhost:8082", properties.selfAddress());
    }

    @Test
    void bindsNestedRaftValues() {
        assertEquals(111, properties.getRaft().getHeartbeatMs());
        assertEquals(222000, properties.getRaft().getElectionTimeoutMinMs());
        assertEquals(333000, properties.getRaft().getElectionTimeoutMaxMs());
        assertEquals(44, properties.getRaft().getRpcTimeoutMs());
        assertEquals(55, properties.getRaft().getWriteTimeoutMs());
    }
}
