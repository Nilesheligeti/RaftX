package com.raftdb.kv;

/** Reply to GET /kv/{key} when the key exists. */
public record KvValueResponse(String key, String value) {
}
