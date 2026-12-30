# RaftDB API Contract

This contract is taken from the current source code:
`StatusController`, `KvController`, `KvClient`, `RaftRpcController`,
`PeerClient`, the request/response records, and `WebConfig`.

The project is called RaftDB in the code (not RaftX). There is no API version
prefix, no authentication, and no OpenAPI file. Every request and response is
JSON unless noted.

## Conventions

- Each node is reachable on its own base URL, by default
  `http://localhost:8081`, `http://localhost:8082`, `http://localhost:8083`.
  In the single-container deployment the browser uses the public gateway:
  `https://<backend>/nodes/1`, `https://<backend>/nodes/2`, `https://<backend>/nodes/3`.
- "Any node" means the endpoints can be called on a leader or a follower.
  The KV endpoints forward where needed. Internal `/raft/*` endpoints are for
  nodes, not for the frontend.
- Request bodies must be valid JSON with `Content-Type: application/json`.
- CORS: `WebConfig` allows origin patterns from
  `raftx.cors.allowed-origin-patterns` / `CORS_ALLOWED_ORIGINS` (default
  `http://localhost:*`, `http://127.0.0.1:*`) on every path, for methods GET,
  POST, PUT, DELETE, OPTIONS, with any headers.
  Preflight `OPTIONS` requests are handled by Spring, or by the public gateway
  when requests go through `/nodes/{id}/...`.
- KV safety limits: keys are at most 256 characters, values at most 8192
  characters. Limits are checked before anything is appended to the Raft log.
- Public gateway limits: request bodies at most 65536 bytes by default and a
  best-effort per-client limit of 240 requests per 10 seconds by default.
  Internal `/raft/*` endpoints are not routed through the gateway.
- Error reply bodies written by the controllers use the shape `{"error":"..."}`,
  sometimes with extra fields (`leaderId`, `key`). Errors raised earlier by
  Spring (malformed JSON, missing required field, validation, wrong method)
  use Spring Boot's default error JSON (`timestamp`, `status`, `error`, `path`)
  or a 405/400 status with an empty or default body. There is no custom
  exception handler.
- No cookies, tokens, API keys or auth headers are required or read.
- JSON field names are case-sensitive.

---

## 1. Client-Facing Endpoints

### 1.1 GET /status

- **Purpose:** Return the live state of the node that receives the request.
- **Method / path:** `GET /status`
- **Auth:** None.
- **Parameters:** None.
- **Request body:** None.
- **Success:** HTTP 200, `application/json`.

```json
{
  "nodeId": 1,
  "host": "localhost",
  "port": 8081,
  "dataDir": "data/node-1",
  "role": "LEADER",
  "currentTerm": 7,
  "votedFor": 1,
  "leaderId": 1,
  "lastLogIndex": 3,
  "commitIndex": 3,
  "snapshotIndex": 0,
  "lastHeartbeatTime": 1798263939327,
  "uptimeMs": 5435,
  "peers": [
    { "id": 1, "address": "localhost:8081", "matchIndex": -1, "nextIndex": -1 },
    { "id": 2, "address": "localhost:8082", "matchIndex": 3, "nextIndex": 4 },
    { "id": 3, "address": "localhost:8083", "matchIndex": 3, "nextIndex": 4 }
  ],
  "bootId": "3f2d3f0f-8c62-4f55-a2f2-5f8a2e0a6b1a",
  "events": [
    {
      "seq": 12,
      "timestampMs": 1798263939327,
      "nodeId": 1,
      "type": "LOG_REPLICATION_PROGRESS",
      "term": 7,
      "details": {
        "leaderId": 1,
        "peerId": 2,
        "previousMatchIndex": 2,
        "matchIndex": 3,
        "entries": 1
      }
    }
  ]
}
```

| Field | Type | Meaning |
| --- | --- | --- |
| `nodeId` | int | `node.id` of this node |
| `host` | string | `node.host` |
| `port` | int | `node.port` |
| `dataDir` | string | Resolved data folder (`node.data-dir` or `data/node-<id>`) |
| `role` | string | `FOLLOWER`, `CANDIDATE` or `LEADER` |
| `currentTerm` | long | Current Raft term |
| `votedFor` | int | Candidate id voted for in this term, or `-1` |
| `leaderId` | int | Known leader id, or `-1` if none |
| `lastLogIndex` | long | Last log index, including the snapshot base (`0` when empty) |
| `commitIndex` | long | Highest committed log index (`0` when none) |
| `snapshotIndex` | long | Last index covered by the newest snapshot; `0` means no snapshot |
| `lastHeartbeatTime` | long | Epoch milliseconds. For a follower, time of last heartbeat from the leader. For a leader, time of its last heartbeat send. `0` means never. |
| `uptimeMs` | long | Milliseconds since this process started |
| `peers` | array | One entry per configured peer, including this node, in `node.peers` order. Empty maps are replaced with `-1`. |
| `peers[].id` | int | Peer node id |
| `peers[].address` | string | `host:port` from `node.peers` |
| `peers[].matchIndex` | long | Highest index known copied on this peer. `-1` for every row when this node is not the leader, including the leader's own row. |
| `peers[].nextIndex` | long | Next index to send to this peer. `-1` when not leader, including the leader's own row. |
| `bootId` | string | UUID generated when this node process starts. A restart gets a new id, so event sequences from different processes do not collide. |
| `events` | array | Real consensus events emitted by this node process, oldest first. Bounded: the node keeps the newest 500 events and each `/status` reply includes the newest 160. |
| `events[].seq` | long | Per-process sequence number, starting at 1 and increasing by 1 for each event. |
| `events[].timestampMs` | long | Epoch milliseconds when the node emitted the event. |
| `events[].nodeId` | int | Node that emitted the event. |
| `events[].type` | string | One of `NODE_STARTED`, `ELECTION_TIMEOUT`, `ELECTION_STARTED`, `VOTE_REQUEST_SENT`, `VOTE_REQUEST_RESPONSE`, `VOTE_COUNT_UPDATED`, `ELECTION_FAILED`, `LEADER_ELECTED`, `LEADER_STEPPED_DOWN`, `APPEND_ENTRIES_SENT`, `APPEND_ENTRIES_RECEIVED`, `APPEND_ENTRIES_RESPONSE`, `LOG_REPLICATION_PROGRESS`, `FOLLOWER_LOG_SYNCED`, `COMMIT_INDEX_ADVANCED`, `SNAPSHOT_SENT`, `SNAPSHOT_INSTALLED`. |
| `events[].term` | long | Raft term the event belongs to (for a timeout or failed election, the term that ended). |
| `events[].details` | object | Event-specific scalar values observed by the emitting node (ids, terms, log/commit/snapshot indexes, counts, outcome or reason strings, booleans). Field presence depends on the event type. |

- **Error responses:** No controller-level errors. If the node is down the
  client gets a connection error/timeout. HTTP 500 can only come from an
  unexpected server error.
- **Notes:** Polled by the console and used by the start script. `snapshotIndex`
  is part of the frontend status schema and is shown on the Cluster, Nodes and
  Consensus pages.
- **Event journal:** Events are recorded at the existing Raft transition and
  RPC points without changing the consensus algorithm. Publishing a snapshot
  never invents a state change; the event only reports what the node actually
  observed. Entry-carrying AppendEntries, vote attempts and replies, election
  timeouts/results, role changes, replication progress and commit advances are
  journaled; steady-state empty heartbeats are summarized (first contact,
  failure/recovery, heartbeat gap) so the journal stays readable. The
  visualization reads these events from the same one-second `/status` poll and
  orders them chronologically by node timestamp, then node id and sequence.

### 1.1a GET /health

- **Purpose:** Lightweight liveness reply for container platforms and start
  checks. It does not prove a Raft majority exists; use `GET /status` for real
  node state.
- **Success:** HTTP 200:
  `{"status":"UP","service":"raftdb","nodeId":1,"role":"FOLLOWER"}`.
- **Gateway liveness:** In the single-container deployment `GET /healthz` on
  the public gateway returns `{"status":"UP","service":"raftx-gateway"}`.

---

### 1.2 PUT /kv/{key}

- **Purpose:** Commit a write that sets `key` to a string value.
- **Method / path:** `PUT /kv/{key}`
- **Auth:** None.
- **Path parameter:** `key` — non-empty, non-blank string, at most 256
  characters, URL-encoded in the path. A key containing `/` or a blank key is
  not supported cleanly through this path.
- **Query parameters:** None.
- **Request body:**

```json
{ "value": "raft" }
```

  `value` must be present and must be a JSON string of at most 8192 characters.
  An empty string is accepted. `null`, a missing `value`, or an oversized value
  is rejected with 400.
- **Success:** HTTP 200, reply from the leader after the entry is committed and
  applied to the state machine:

```json
{ "index": 7, "term": 2 }
```

  `index >= 1` is the log index of the write. `term >= 0` is its term.
- **Behavior:** The leader appends the command, saves the log, waits for a
  majority to copy it, commits and applies it. A follower forwards the PUT to
  its known leader with `KvClient` (connect timeout `rpc-timeout-ms`, read
  timeout `write-timeout-ms + 1000`), and returns the leader's success reply.
- **Errors:**

| Status | When | Body |
| --- | --- | --- |
| 400 | Blank key | `{"error":"Key must not be blank"}` |
| 400 | Key longer than 256 characters | `{"error":"Key must be at most 256 characters"}` |
| 400 | Value longer than 8192 characters | `{"error":"Value must be at most 8192 characters"}` |
| 400 | Body missing, `value` null, malformed JSON (Spring) | Controller message `{"error":"PUT needs a JSON body with a value"}` or Spring default error JSON |
| 503 | Not leader and no leader known, or known leader is self or not in `node.peers` | `{"error":"This node is not the leader and no leader is known yet","leaderId":-1}` or leader-not-in-peers message |
| 503 | Write timeout before commit | `{"error":"Write timed out before commit","leaderId":<id or -1>}` |
| 503 | Forward to leader failed (network, non-2xx, timeout) | `{"error":"Could not forward write to leader node <id>","leaderId":<id>}` |
| 503 | Interrupted while waiting | `{"error":"Write was interrupted"}` |
| 500 | Other failure | `{"error":"Write failed: <cause>"}` |

- **Important:** A 503 "Write timed out" does not guarantee the entry was not
  committed. A new leader may commit it later. Retrying the same PUT can create
  a second log entry. There is no idempotency key.
- **Not supported:** Conditional writes, CAS, multiple keys, non-string values.

---

### 1.3 GET /kv/{key}

- **Purpose:** Read a key. Two modes:
  - **Local read** (default): read this node's local state machine immediately.
  - **Linearizable read** (`?consistent=true`): ReadIndex through the leader.
- **Method / path:** `GET /kv/{key}`
- **Auth:** None.
- **Path parameter:** `key` — non-blank string, at most 256 characters. The
  controller validates GET keys the same way as writes.
- **Query parameter:** `consistent` — boolean, default `false`. Spring accepts
  `true`/`false` (case-insensitive); other values give 400 from Spring type
  conversion. Any other query parameter is ignored.
- **Request body:** None.
- **Success:** HTTP 200:

```json
{ "key": "name", "value": "raft" }
```

- **Local read behavior:** Reads this node's `StateMachine` map. May return old
  data on a follower right after a write commits on the leader. A follower does
  not ask the leader. If this node is not the leader, nothing is forwarded.
- **Consistent read behavior:** If called on the leader, it runs ReadIndex: a
  new heartbeat round, waits for a majority ack in the current term and for the
  leader's no-op to commit, then reads. If called on a follower, it forwards
  `GET /kv/{key}?consistent=true` to the known leader and passes the reply back.
- **Errors:**

| Status | When | Body |
| --- | --- | --- |
| 400 | Blank key or key longer than 256 characters | `{"error":"Key must not be blank"}` or `{"error":"Key must be at most 256 characters"}` |
| 400 | Non-boolean `consistent` value (Spring) | Spring default error JSON |
| 404 | Key absent | `{"error":"Key not found","key":"<key>"}` (from local read or leader; follower passes the leader's 404 body through as a JSON string) |
| 503 | Consistent read: not leader and no known leader, or known leader is self or not in `node.peers` | `{"error":"This node is not the leader and no leader is known yet","leaderId":-1}` or leader-not-in-peers message |
| 503 | Consistent read timeout: no majority confirmed within `write-timeout-ms` | `{"error":"Read timed out before a majority confirmed leadership","leaderId":<id>}` |
| 503 | Consistent read: forward failed (network, non-404 error from leader) | `{"error":"Could not forward read to leader node <id>","leaderId":<id>}` |
| 503 | Consistent read interrupted | `{"error":"Read was interrupted"}` |
| 500 | Consistent read other failure | `{"error":"Read failed: <cause>"}` |
| 503/other | Leader lost leadership while the forwarded read was waiting | The follower sees a non-404 error from the leader and returns 503 "Could not forward read to leader" |

- **Important:** If a leader steps down during a consistent read, its
  `readIndex()` fails with `NotLeaderException`; the leader's own HTTP handler
  tries to forward to the new leader if it knows one, else returns 503. No old
  value is returned in the failure path.
- **Use of 404:** For a consistent read, 404 means "absent at the confirmed read
  index", not a stale local view.

---

### 1.4 DELETE /kv/{key}

- **Purpose:** Commit a write that removes `key`.
- **Method / path:** `DELETE /kv/{key}`
- **Auth:** None.
- **Path parameter:** `key` — non-empty, non-blank, at most 256 characters.
- **Request body:** None (ignored if sent).
- **Success:** HTTP 200, after commit and apply:

```json
{ "index": 8, "term": 2 }
```

  Deleting a missing key still appends a committed entry and returns 200; the
  state machine simply removes nothing.
- **Errors:** Same as PUT, except the 400 body is
  `{"error":"Key must not be blank"}` and there is no body validation. Forwarding
  failure uses `Could not forward write to leader node <id>`.
- **Important:** Same retry caveat as PUT: a timed-out delete may commit later;
  repeating it is usually harmless for a single key, but it creates extra log
  entries.

---

## 2. Internal Raft RPC Endpoints

These are used by nodes through `PeerClient`. They are reachable over HTTP like
all other endpoints and have no auth, but the frontend must not call them: a
manual call with a high term or a bad snapshot can disrupt the cluster or
corrupt fenced state. They are documented for completeness and contract tests.

Common behavior:

- Content-Type `application/json`.
- Lower-term requests are rejected inside the handler with HTTP 200 and
  `success=false` / `voteGranted=false` (Raft RPCs use JSON outcomes, not HTTP
  error codes).
- Invalid bodies are rejected by Spring with HTTP 400 before the handler runs.
- If no `RaftRpcHandler` bean exists (not true in a normal build), reply 503
  `{"error":"Raft core is not ready on this node"}`.
- Wrong method gives 405.

### 2.1 POST /raft/request-vote

- **Method / path:** `POST /raft/request-vote`
- **Purpose:** A candidate asks this node for a vote.
- **Request body:**

```json
{ "term": 2, "candidateId": 2, "lastLogIndex": 7, "lastLogTerm": 1 }
```

| Field | Type | Constraint |
| --- | --- | --- |
| `term` | long | `>= 0` |
| `candidateId` | int | `>= 1` |
| `lastLogIndex` | long | `>= 0` |
| `lastLogTerm` | long | `>= 0` |

  All four fields are required; a missing field or a violation gives 400.
- **Response:** HTTP 200:

```json
{ "term": 2, "voteGranted": true }
```

  `term` is the responder's current term (may be higher than the request term).
  `voteGranted` is true only when the responder did not vote for another node in
  that term and the candidate's log is at least as up to date. `votedFor` and
  any new term are saved before the reply.
- **Errors:** 400 invalid JSON/body/type; 405 wrong method; 503 core not ready.

### 2.2 POST /raft/append-entries

- **Method / path:** `POST /raft/append-entries`
- **Purpose:** Leader sends a heartbeat and/or log entries, and its commit index.
- **Request body:**

```json
{
  "term": 2,
  "leaderId": 1,
  "prevLogIndex": 6,
  "prevLogTerm": 1,
  "entries": [
    { "index": 7, "term": 2, "command": { "type": "PUT", "key": "a", "value": "1" } }
  ],
  "leaderCommit": 6
}
```

| Field | Type | Constraint |
| --- | --- | --- |
| `term` | long | `>= 0` |
| `leaderId` | int | `>= 1` |
| `prevLogIndex` | long | `>= 0` |
| `prevLogTerm` | long | `>= 0` |
| `entries` | array | Optional; missing/null becomes empty. An empty array is a heartbeat. |
| `entries[].index` | long | `>= 1` |
| `entries[].term` | long | `>= 0` |
| `entries[].command` | object | required |
| `command.type` | string | `PUT`, `DELETE` or `NOOP` |
| `command.key` | string | required and non-blank for PUT/DELETE; must be null/absent for NOOP |
| `command.value` | string | required (non-null) for PUT; null/absent for DELETE and NOOP is fine; DELETE ignores a value in `Command` |
| `leaderCommit` | long | `>= 0` |

  A bad command or missing field gives 400 from record validation in Spring.
- **Response:** HTTP 200:

```json
{ "term": 2, "success": true, "conflictIndex": -1 }
```

  - `success=true`: log matched at `prevLogIndex`/`prevLogTerm`, entries were
    stored (or already present/deduped), and commit was advanced if possible.
    `conflictIndex` is always `-1`.
  - `success=false`: log did not match or a merge error occurred. `conflictIndex`
    is a hint: `snapshotIndex + 1` if `prevLogIndex` is below this node's
    snapshot, `lastIndex + 1` if past the end, or `prevLogIndex` (at least 1)
    otherwise. For an older term, the early rejection returns `conflictIndex = 0`.
  - `term` is the responder's current term.
- **Errors:** 400, 405, 503 as above. No other HTTP errors from the handler.

### 2.3 POST /raft/install-snapshot

- **Method / path:** `POST /raft/install-snapshot`
- **Purpose:** Leader sends its snapshot to a follower behind the leader's
  compacted log.
- **Request body:**

```json
{
  "term": 5,
  "leaderId": 1,
  "lastIncludedIndex": 10,
  "lastIncludedTerm": 3,
  "state": { "a": "1", "b": "2" }
}
```

| Field | Type | Constraint |
| --- | --- | --- |
| `term` | long | `>= 0` |
| `leaderId` | int | `>= 1` |
| `lastIncludedIndex` | long | `>= 1` |
| `lastIncludedTerm` | long | `>= 0` |
| `state` | object (string values) | required, not null, no null values |

  Missing fields, wrong types, or a null value in `state` give 400.
- **Response:** HTTP 200:

```json
{ "term": 5, "success": true }
```

  - `success=true` means the follower now holds this snapshot, or already held a
    snapshot/commit state at or above `lastIncludedIndex` so the request was
    ignored without a rollback.
  - `success=false` means the request term was older than the follower's term;
    `term` carries the follower's term.
- **Side effects:** A higher or equal term makes the sender leader for that
  term. An accepted snapshot saves `snapshot.json`, resets the log base, sets
  `commitIndex` to `lastIncludedIndex`, saves metadata, and replaces the state
  machine with `state`.
- **Errors:** 400, 405, 503 as above.

---

## 3. Error Model Summary

- `400 Bad Request`: caller data problem. Two forms:
  - controller JSON `{"error":"..."}` for KV blank key / missing value,
  - Spring default error JSON for malformed JSON, wrong types, missing required
    RPC fields, record validation failures, bad `consistent` boolean.
- `404 Not Found`: only for `GET /kv/{key}` when the key is absent.
  Body `{"error":"Key not found","key":"..."}`.
- Gateway-only errors (through `/nodes/{id}/...`): `403` for a disallowed
  `Origin`, a non-public path such as `/raft/*`, or a KV key that is not a
  single safe path segment (extra slashes, dot segments, encoded slashes);
  `405` for unsupported methods; `413` for a request body over 65536 bytes;
  `429` when the per-client rate limit is exceeded; `503` with
  `{"error":"Node <id> is starting or unavailable","nodeId":<id>}` while a node
  process is still starting or down.
- `405 Method Not Allowed`: for example `GET /raft/request-vote`.
- `500 Internal Server Error`: unexpected failures in KV; body
  `{"error":"Write failed: ..."}` or `{"error":"Read failed: ..."}`.
- `503 Service Unavailable`:
  - KV write/read cannot be handled here and no usable leader is known,
  - forwarding to the leader failed,
  - write timeout before commit,
  - consistent read timeout waiting for majority confirmation,
  - interrupted request,
  - Raft core not wired (only in partial setups/tests).
  KV 503 bodies contain `error`; most also contain `leaderId`.
- Network failure / timeout is not an HTTP error; the caller sees no response.
  The existing frontend treats an aborted request as "no reply within N ms".

## 4. What Is Not in the API

- No endpoint to list keys, get all keys, dump the state, view snapshot
  contents, or view log entries.
- No endpoint to trigger a snapshot, force an election, start/stop/restart a
  node, add/remove a node, or reset data.
- No `/metrics`, `/actuator`, `/api`, versioned route, OpenAPI file,
  WebSocket or SSE stream. `GET /health` is only a liveness check; the public
  gateway exposes `GET /healthz`.
- No user, login, token or role endpoints.
- No endpoint to configure timings at runtime. All configuration is read at
  node startup.
