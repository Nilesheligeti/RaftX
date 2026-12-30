package com.raftdb.raft;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RaftEventLogTest {

    @Test
    void recordsOrderedEventsAndReturnsNewestFirstLimitAsOldestFirst() {
        RaftEventLog log = new RaftEventLog(2);
        log.record(RaftEventType.NODE_STARTED, 0, Map.of("role", "FOLLOWER"));
        log.record(RaftEventType.ELECTION_TIMEOUT, 0, Map.of("previousRole", "FOLLOWER"));
        log.record(RaftEventType.ELECTION_STARTED, 1, Map.of("quorum", 2));

        List<RaftEvent> recent = log.recent(2);
        assertEquals(2, recent.size());
        assertEquals(2, recent.get(0).seq());
        assertEquals(RaftEventType.ELECTION_TIMEOUT, recent.get(0).type());
        assertEquals(3, recent.get(1).seq());
        assertEquals(RaftEventType.ELECTION_STARTED, recent.get(1).type());
        assertEquals(1, recent.get(1).term());
        assertEquals(2, recent.get(1).nodeId());
        assertEquals(Map.of("quorum", 2), recent.get(1).details());
    }

    @Test
    void copiesDetailsAndKeepsOnlyBoundedNewestEvents() {
        RaftEventLog log = new RaftEventLog(1);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("peerId", 2);
        RaftEvent first = log.record(RaftEventType.VOTE_REQUEST_SENT, 1, details);
        details.put("peerId", 3);
        assertEquals(2, first.details().get("peerId"));
        assertThrows(UnsupportedOperationException.class, () -> first.details().put("x", 1));

        for (int i = 0; i < RaftEventLog.CAPACITY + 4; i++) {
            log.record(RaftEventType.COMMIT_INDEX_ADVANCED, 1, Map.of("n", i));
        }

        List<RaftEvent> all = log.recent(RaftEventLog.CAPACITY + 100);
        assertEquals(RaftEventLog.CAPACITY, all.size());
        assertEquals(6L, all.get(0).seq());
        assertEquals((long) RaftEventLog.CAPACITY + 5, all.get(all.size() - 1).seq());
        assertEquals(Map.of("n", 4), all.get(0).details());
    }

    @Test
    void recentReturnsEmptyForNonPositiveLimitOrEmptyJournal() {
        RaftEventLog log = new RaftEventLog(1);
        assertEquals(List.of(), log.recent(10));
        log.record(RaftEventType.NODE_STARTED, 0, Map.of());
        assertEquals(List.of(), log.recent(0));
        assertEquals(1, log.recent(10).size());
    }
}
