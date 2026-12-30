package com.raftdb.raft;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Bounded in-memory event journal of one running node.
 *
 * The journal is exposed through GET /status so the console can read events
 * with the existing one-second status poll, without a second request loop.
 * A node restart creates a new RaftState and therefore a new journal; the
 * status reply also carries a boot id so the console can keep events from an
 * earlier process separate.
 */
public final class RaftEventLog {

    /** Events kept in memory per node. */
    public static final int CAPACITY = 500;
    /** Newest events included in one GET /status reply. */
    public static final int RECENT_LIMIT = 160;

    private final int nodeId;
    private final ArrayDeque<RaftEvent> events = new ArrayDeque<>();
    private long nextSeq = 1;

    public RaftEventLog(int nodeId) {
        this.nodeId = nodeId;
    }

    public synchronized RaftEvent record(RaftEventType type, long term, Map<String, Object> details) {
        RaftEvent event = new RaftEvent(
                nextSeq++,
                System.currentTimeMillis(),
                nodeId,
                type,
                term,
                details
        );
        if (events.size() >= CAPACITY) {
            events.removeFirst();
        }
        events.addLast(event);
        return event;
    }

    /** Up to limit newest events, oldest first. */
    public synchronized List<RaftEvent> recent(int limit) {
        if (limit <= 0 || events.isEmpty()) {
            return List.of();
        }
        int skip = Math.max(0, events.size() - limit);
        List<RaftEvent> result = new ArrayList<>(Math.min(limit, events.size()));
        int index = 0;
        for (RaftEvent event : events) {
            if (index++ >= skip) {
                result.add(event);
            }
        }
        return List.copyOf(result);
    }
}
