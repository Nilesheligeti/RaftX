package com.raftdb.kv;

/**
 * Reply to a committed PUT or DELETE: the log position of the entry.
 * body of 200 from PUT /kv/{key} and DELETE /kv/{key}.
 */
public record KvWriteResponse(long index, long term) {

    public KvWriteResponse {
        if (index < 1) {
            throw new IllegalArgumentException("index must be 1 or more, got " + index);
        }
        if (term < 0) {
            throw new IllegalArgumentException("term must be 0 or more, got " + term);
        }
    }
}
