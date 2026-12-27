package com.raftdb.config;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NodePropertiesTest {

    @Test
    void parsesPeerListInOrder() {
        NodeProperties properties = new NodeProperties();
        properties.setPeers("1@localhost:8081, 2@localhost:8082 ,3@localhost:8083");

        Map<Integer, String> peers = properties.peerAddresses();

        assertEquals(3, peers.size());
        assertEquals("localhost:8081", peers.get(1));
        assertEquals("localhost:8082", peers.get(2));
        assertEquals("localhost:8083", peers.get(3));
        assertEquals(Map.of(1, "localhost:8081", 2, "localhost:8082", 3, "localhost:8083"), peers);
    }

    @Test
    void rejectsPeerEntryWithoutAtSign() {
        NodeProperties properties = new NodeProperties();
        properties.setPeers("1@localhost:8081,bad-entry");

        IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, properties::peerAddresses);
        assertEquals(true, error.getMessage().contains("bad-entry"));
    }

    @Test
    void rejectsPeerEntryWithNonNumericId() {
        NodeProperties properties = new NodeProperties();
        properties.setPeers("one@localhost:8081");

        assertThrows(IllegalArgumentException.class, properties::peerAddresses);
    }

    @Test
    void defaultDataDirUsesNodeId() {
        NodeProperties properties = new NodeProperties();
        properties.setId(2);

        assertEquals("data/node-2", properties.resolvedDataDir());
    }

    @Test
    void explicitDataDirIsKept() {
        NodeProperties properties = new NodeProperties();
        properties.setId(2);
        properties.setDataDir("C:/raftdb-data/n2");

        assertEquals("C:/raftdb-data/n2", properties.resolvedDataDir());
    }

    @Test
    void selfAddressUsesHostAndPort() {
        NodeProperties properties = new NodeProperties();
        properties.setHost("localhost");
        properties.setPort(8082);

        assertEquals("localhost:8082", properties.selfAddress());
    }
}
