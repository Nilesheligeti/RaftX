# RaftDB Feature Matrix

Three categories, based on the current source:

- **A. Already implemented and accessible through APIs** (a frontend can use it now).
- **B. Implemented internally but not exposed through APIs** (no direct UI action).
- **C. Not implemented** (must not be shown as a working feature).

Internal implementation is not counted as a frontend feature.

---

## A. Implemented and Accessible Through APIs

| # | Feature | API / Detail | Notes for the frontend |
| --- | --- | --- | --- |
| A1 | Node status | `GET /status` on any node | Role, term, vote, leader, log/commit/snapshot indexes, heartbeat time, uptime, data dir, host/port |
| A2 | Cluster leader view | `GET /status` from each node | Client can poll all 3 nodes and compare role/term/leaderId |
| A3 | Leader peer progress | `status.peers[].matchIndex` / `nextIndex` | Non-`-1` only on the leader; `-1` for all rows otherwise |
| A4 | Leader lag calculation | Derived from `lastLogIndex - matchIndex` | Computed by client, not a backend field |
| A5 | Heartbeat age | `status.lastHeartbeatTime` | Epoch ms; `0` means no heartbeat yet. Client computes age. |
| A6 | Snapshot progress visibility | `status.snapshotIndex` | Value available; existing frontend does not show it yet |
| A7 | Uptime | `status.uptimeMs` | Per process |
| A8 | Node identity/config display | `status.nodeId/host/port/dataDir`, `status.peers[]` | Real configured values |
| A9 | Write (PUT) | `PUT /kv/{key}` with `{"value":"..."}` | Returns `{index,term}` after commit; follower forwards |
| A10 | Delete | `DELETE /kv/{key}` | Returns `{index,term}` after commit; follower forwards |
| A11 | Local read | `GET /kv/{key}` | Reads state of the selected node; may be stale on a follower |
| A12 | Linearizable read | `GET /kv/{key}?consistent=true` | ReadIndex through leader; follower forwards; may return 503 if no majority |
| A13 | Missing-key signal | HTTP 404 on `GET /kv/{key}` | `{error,key}`; for consistent read, 404 is authoritative at read index |
| A14 | Follower forwarding for writes | Any node's `PUT`/`DELETE` | Transparent to frontend; errors surfaced as 503 |
| A15 | Follower forwarding for consistent reads | Any node's `GET ...?consistent=true` | Transparent; 404 from leader is passed through |
| A16 | Write failure/timeout reporting | 503 JSON `{error,leaderId}` | Shows that commit/leadership confirmation failed; no fake success |
| A17 | Not-leader / no-leader signaling | 503 `{error,leaderId}` | Frontend can tell the user which node to try or that no leader is known |
| A18 | Reachability detection | Any request timeout/connection error | Existing frontend treats `/status` timeout as unreachable |
| A19 | CORS for local dashboards | `WebConfig` | Any localhost/127.0.0.1 port can call all endpoints |
| A20 | Raft internal RPCs | `POST /raft/request-vote`, `/raft/append-entries`, `/raft/install-snapshot` | Not for frontend use; documented for contract only |

Frontend-visible operations that are **not** available through these APIs:
starting/stopping nodes, forcing elections, triggering snapshots, viewing logs,
listing keys, viewing all key-value pairs, changing settings, health checks
other than `/status`, metrics, history, authentication.

---

## B. Implemented Internally but Not Exposed Through APIs

These exist inside the backend code, but no endpoint returns or controls them.
The frontend cannot show or trigger them.

| # | Internal feature | Where | Why it cannot be used by the frontend |
| --- | --- | --- | --- |
| B1 | Raft log entries and their content | `RaftLog`, `LogStore` | No endpoint lists log entries; `/status` only gives indexes |
| B2 | Key-value map listing / all keys | `StateMachine.state` | No list/scan endpoint; client needs a key to read |
| B3 | Snapshot contents | `Snapshot`, `SnapshotStore` | Only `snapshotIndex` is in `/status`; state map is not exposed |
| B4 | Manual snapshot creation | `maybeTakeSnapshot` is automatic only | No endpoint to trigger a snapshot |
| B5 | Pending writes and pending reads | `pendingWrites`, `pendingReads` | Counts/status not in `/status` |
| B6 | Heartbeat round and per-peer ack round | `heartbeatRound`, `peerAckRound` | Timing detail, not returned |
| B7 | Last peer contact times / check-quorum state | `lastPeerContactNanos`, `hasMajorityContact` | No "quorum healthy" field; frontend can only infer from roles and reachability |
| B8 | Election timer state and remaining time | `electionTimer`, `nextElectionTimeoutMs` | Not returned |
| B9 | Per-node config including timings | `NodeProperties` | `/status` returns host/port/dataDir but not heartbeat/election/RPC/write timeouts or snapshot interval |
| B10 | Log compaction details (kept entry count) | `RaftLog` base/delta, log file | Not returned; client can only compare `lastLogIndex` and `snapshotIndex` |
| B11 | Startup/restore and crash-recovery behavior | `RaftNode.start` | Only observable indirectly through index values after restart |
| B12 | Internal Java exceptions and stack traces | `WriteTimeoutException`, `ReadTimeoutException`, etc. | Mapped to generic 503/500 JSON messages; no log endpoint |
| B13 | Server log output | SLF4J to stdout, `logs/node-<id>.log` | No API to read logs |
| B14 | Data file persistence | `meta.properties`, `log.jsonl`, `snapshot.json`, `state.json` | Files on disk only; no browser access |
| B15 | Round-based leadership confirmation for consistent reads | `readIndex`, `completeReadyReads` | Only observable as request latency/status code |

---

## C. Not Implemented

| # | Feature | Status |
| --- | --- | --- |
| C1 | Authentication, login, users, roles, tokens | Not implemented |
| C2 | Authorization / access control | Not implemented |
| C3 | TLS / HTTPS | Not implemented |
| C4 | WebSocket or Server-Sent Events (live push) | Not implemented; polling only |
| C5 | Health-check endpoint (e.g. `/health`) | Not implemented; `/status` doubles as a reachability check |
| C6 | Metrics endpoint (Actuator, Prometheus, Micrometer) | Not implemented |
| C7 | Historical metrics or event history | Not implemented; only current values in `/status` |
| C8 | Server log viewer API | Not implemented |
| C9 | Key listing, prefix search, state dump | Not implemented |
| C10 | Log entry viewer API | Not implemented |
| C11 | Snapshot viewer or manual snapshot trigger | Not implemented |
| C12 | Cluster start/stop/restart, kill node, force leader | Not implemented; scripts/manual only |
| C13 | Cluster membership change (add/remove node) | Not implemented; `node.peers` fixed at startup |
| C14 | Runtime configuration changes | Not implemented; startup only |
| C15 | Write deduplication / idempotency keys | Not implemented; retries may duplicate log entries |
| C16 | Bulk or multi-key operations, transactions | Not implemented |
| C17 | Non-string values, TTL, versions, CAS | Not implemented; only string keys/values |
| C18 | Pre-vote elections | Not implemented |
| C19 | Batched consistent reads | Not implemented; each read is its own round |
| C20 | Chunked/streaming snapshot transfer | Not implemented; one JSON request per snapshot |
| C21 | Docker / Docker Compose | Not implemented |
| C22 | Partition simulation or fault-injection API | Not implemented |
| C23 | Dark mode, multiple pages, URL routing in dashboard | Not implemented in existing frontend |
| C24 | `snapshotIndex` display and consistent-read toggle in existing frontend | Backend supports both; existing frontend does not use them yet |

---

## Quick Classification Rule for the Frontend

A control may exist only if it maps to A1-A19. Specifically:

- **Allowed buttons:** refresh nodes (re-poll `/status`), PUT, GET (local),
  GET (consistent), DELETE, select node, enter key/value, clear form.
- **Disallowed buttons/panels (no backend):** "Start node", "Stop node",
  "Restart node", "Force election", "Take snapshot", "View logs", "List all
  keys", "View log entries", "Metrics", "Login", "Add node", "Edit timings",
  "Reset cluster", "Bulk import".
- **Future enhancements** may add backend APIs first, but must not be faked in
  the UI now.
