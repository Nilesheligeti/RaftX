package com.raftdb.kv;

/** Body of PUT /kv/{key}: {"value":"..."} */
public record PutRequest(String value) {
}
