package com.raftdb.raft;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One real Raft event. seq is ordered per node process; details carries only
 * values observed by the emitting node for that event.
 */
public record RaftEvent(
        long seq,
        long timestampMs,
        int nodeId,
        RaftEventType type,
        long term,
        Map<String, Object> details
) {

    public RaftEvent {
        details = details == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }
}
