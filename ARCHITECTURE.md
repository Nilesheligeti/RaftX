# RaftDB Architecture

## 1. Overview

RaftDB has one backend application and three server nodes.
Each node is a separate Java process with its own port, its own state and its own data folder.
The nodes talk to each other only over HTTP.

```
                 +---------------------------+
   RaftX Console |  Node 1  :8081            |
   (Next.js, --->|  Node 2  :8082  (REST)    |
    port 3000)   |  Node 3  :8083            |
                 +---------------------------+
                        |  HTTP RPCs between nodes
                        v
              data/node-1/, node-2/, node-3/
```

One node is the leader. The other two are followers.
All writes pass through the leader. The leader copies each write to a majority (quorum) before it counts as committed.
Plain reads use the local state machine. A read with `?consistent=true` goes through the leader and uses the ReadIndex method (Section 4.5).
Nodes take snapshots and trim old log entries (Section 4.6).

## 2. Backend Packages

```
com.raftdb
  RaftDbApplication.java        Spring Boot start class
  config/
    NodeProperties.java         node id, port, peer list, timings
    RaftConfig.java             builds the node beans
  raft/
    RaftRole.java               FOLLOWER, CANDIDATE, LEADER
    LogEntry.java               record: index, term, Command
    Command.java                record: type (PUT/DELETE/NOOP), key, value
    RaftNode.java               core state + timers + Raft rules (implements RaftRpcHandler)
    RaftState.java              shared state of a node (role, term, vote, leader, indexes)
    RaftLog.java                log with snapshot base, index helpers, mergeFromLeader, compact
    StateMachine.java           key-value map, applies committed entries, restore from snapshot
    Snapshot.java               record: lastIncludedIndex, lastIncludedTerm, state
    WriteTimeoutException.java  a client write did not commit in time
    ReadTimeoutException.java   a consistent read did not get majority confirmation in time
  rpc/
    RequestVoteRequest.java     vote request: term, candidateId, lastLogIndex, lastLogTerm
    RequestVoteResponse.java    vote reply: term, voteGranted
    AppendEntriesRequest.java   entries or heartbeat: term, leaderId, prevLogIndex, prevLogTerm, entries, leaderCommit
    AppendEntriesResponse.java  reply: term, success, conflictIndex (-1 when success)
    InstallSnapshotRequest.java snapshot: term, leaderId, lastIncludedIndex, lastIncludedTerm, state
    InstallSnapshotResponse.java reply: term, success
    RaftRpcHandler.java         interface implemented by RaftNode (the Raft rules)
    RaftRpcController.java      POST /raft/request-vote, /raft/append-entries, /raft/install-snapshot
    PeerClient.java             HTTP client with connect/read timeout that calls other nodes
  storage/
    MetadataStore.java          currentTerm, votedFor, commitIndex
    LogStore.java               log file (appends, rewrite on truncate or compaction)
    StateMachineStore.java      key-value state file
    SnapshotStore.java          snapshot file (lastIncludedIndex, lastIncludedTerm, state)
    AtomicFiles.java            write temp file, force to disk, atomic move
  kv/
    KvController.java           PUT/GET/DELETE /kv/{key}; ?consistent=true read
    KvClient.java               forwards a follower's write or consistent read to the leader
    NotLeaderException.java     carries the known leader id
    PutRequest.java, KvWriteResponse.java, KvValueResponse.java  JSON bodies
  status/
    StatusController.java       GET /status for the dashboard (includes snapshotIndex)
```

## 3. Node State (per node)

### Volatile state (in memory)

- `role`: FOLLOWER, CANDIDATE or LEADER.
- `leaderId`: the node we believe is leader, or -1.
- `lastHeartbeatTime`: used by followers and candidates for the election timer.
- `snapshotIndex`: last log index covered by the newest snapshot on disk (shown in `/status`).

### Persistent state (survives restart, Raft paper Figure 2)

| Field | Meaning | File |
| --- | --- | --- |
| `currentTerm` | Latest term this node has seen | `meta.properties` |
| `votedFor` | Candidate id we voted for in this term, or -1 | `meta.properties` |
| `log[]` | Entries: index, term, command. After compaction it starts at the snapshot index + 1 | `log.jsonl` |
| `commitIndex` | Highest index known to be committed (saved only when it grows) | `meta.properties` |
| snapshot | Key-value state and log position (`lastIncludedIndex`, `lastIncludedTerm`) that stands for every entry up to that index | `snapshot.json` |

Rule: `currentTerm`, `votedFor` and the log are written to disk **before** we reply to any RPC that changes them.
A snapshot is saved before the log is trimmed. Startup restores the snapshot state, then replays the committed log entries after the snapshot index.

### Leader-only volatile state

- `nextIndex[peer]`: next log index to send to that peer.
- `matchIndex[peer]`: highest index known to be copied on that peer.
- `leaderNoopIndex`: index of the no-op entry added when this node became leader.
- `lastPeerContactNanos[peer]`: last time each peer replied in this term (for check-quorum).
- `heartbeatRound` and `peerAckRound[peer]`: round number and the highest round each peer answered, used by ReadIndex.
- `pendingReads`: consistent reads waiting for their heartbeat round to get a majority.
- `pendingWrites`: client writes waiting for their log index to commit and apply.

## 4. Raft Rules We Implement

### 4.1 Leader election

1. Every follower and candidate has an election timer with a **random** timeout (500-800 ms).
2. If the timer fires, the node becomes CANDIDATE: `currentTerm++`, votes for itself, resets its timer.
3. It sends `RequestVote` to all peers.
4. A node grants a vote only if:
   - the request term is `>=` its `currentTerm`, and
   - it has not voted in that term, and
   - the candidate's log is at least as up-to-date (last term, then last index).
5. The receiver saves `votedFor` to disk before it replies.
6. A candidate that gets votes from a majority (2 of 3) becomes LEADER.
7. A candidate that sees a higher term, or an `AppendEntries` from a valid leader, becomes FOLLOWER.
8. A new leader appends one `NOOP` entry in its term at once. When that entry commits, entries from older terms before it commit too.
9. A leader that gets no reply from a majority within one election timeout (the election timeout maximum, 800 ms by default) steps down to FOLLOWER. This is the check-quorum rule.

### 4.2 Heartbeats and log replication

- The leader sends `AppendEntries` to every peer every 150 ms.
- An empty `AppendEntries` is a heartbeat. It tells followers: "I am still leader".
- Each request carries `prevLogIndex` and `prevLogTerm` (the entry just before the new ones).
- The follower rejects if its log does not match at `prevLogIndex`. Then the leader decreases `nextIndex[peer]` and retries.
- When the log matches, the follower appends new entries and saves them to disk.
- The follower sets `commitIndex = min(leaderCommit, lastNewIndex)` and applies newly committed entries to the state machine.
- The leader advances its own `commitIndex` to N when N is copied on a majority **and** `log[N].term == currentTerm`.

### 4.3 Quorum

- With 3 nodes, a quorum is 2.
- The cluster works with one node down: 2 of 3 still form a majority.
- With 2 nodes down, no leader can be elected and no write can commit. Plain local reads still work on any reachable node, but they may be old. A consistent read (`?consistent=true`) needs a majority reply, so it returns 503 when 2 nodes are down (Section 4.5).

### 4.4 State machine

- Commands are `PUT key value`, `DELETE key` and `NOOP` (changes nothing).
- The state machine applies only **committed** entries, in index order.
- All nodes apply the same entries in the same order, so all states match.
- After each apply, the state file is saved. `state.json` is only a cache: startup rebuilds the state from `snapshot.json` and the log.

### 4.5 Linearizable reads (ReadIndex)

A plain `GET` reads the local state machine and can be old on a follower.
A read with `?consistent=true` must return the newest committed value.
The leader does this (Raft dissertation section 6.4, ReadIndex):

1. If this node is not the leader, it answers `NotLeaderException` (the KV endpoint forwards the read to the known leader).
2. The leader starts a new heartbeat round (`heartbeatRound + 1`) and sends heartbeats at once. It writes no log entry for the read.
3. It waits until a majority of peers reply to that round (or a later one) in the current term. The leader counts itself, so 1 of 2 peers is enough in a 3-node cluster.
4. It also waits until the `NOOP` entry of its own term is committed. Until then it may not know every entry committed by older leaders.
5. Commit and apply run under the same lock, so when the `NOOP` is committed, every entry up to `commitIndex` is already applied. The read can then read the state machine.

Notes:
- Each read uses its own round number, so an old reply cannot confirm a newer read. `peerAckRound` is cleared when a node becomes leader.
- If the node loses leadership while waiting, the read fails with `NotLeaderException`.
- If no majority confirms within `write-timeout-ms`, the read fails with `ReadTimeoutException` (HTTP 503 from the KV endpoint).
- A follower forwards the read to the leader and passes the leader's reply back, including 404 for a missing key.
- Reads change no disk state, so ReadIndex needs no extra persistence.

### 4.6 Snapshots and log compaction

Without compaction the log grows forever. Each node saves its state and trims old log entries:

- After `snapshot-interval` applied entries (`node.raft.snapshot-interval`, default 100), `commitAndApply` calls `maybeTakeSnapshot`. The condition is `commitIndex - snapshotIndex >= snapshot-interval`.
- A snapshot is `Snapshot(lastIncludedIndex, lastIncludedTerm, state)`. The state is the whole key-value map after applying all entries up to `lastIncludedIndex`. It stands for every log entry up to that index.
- Order on the leader and follower: save `snapshot.json` first (atomic move), then `raftLog.compact(index)` rewrites `log.jsonl` without the covered entries, then update `snapshotIndex` in memory. If the node stops between the two writes, startup drops the log entries the snapshot already covers.
- `RaftLog` keeps the snapshot index and term as its base. The oldest kept entry is `snapshotIndex + 1`. `termAt(snapshotIndex)` returns the snapshot term, so log matching still works at the boundary. Indexes below the snapshot are gone; asking for one is an error.
- Log matching, `mergeFromLeader`, `truncateFrom` and `entriesFrom` respect the base. Leader entries at or below the snapshot index are skipped because the snapshot already has them.
- On startup the node loads `snapshot.json` and `log.jsonl`, drops log entries at or below the snapshot index (left over after a stop between save and trim), checks the term at the snapshot index and checks that the kept entries have no gaps. Then it restores the state machine from the snapshot and replays committed entries from `snapshotIndex + 1` to `commitIndex`.

Follower behind the trimmed log (`InstallSnapshot`):

- The leader sends `InstallSnapshot` instead of `AppendEntries` when `nextIndex[peer] <= snapshotIndex`. The request carries the leader's `lastIncludedIndex`, `lastIncludedTerm` and state.
- A follower that rejects an `AppendEntries` because `prevLogIndex` is below its snapshot uses `conflictIndex = snapshotIndex + 1`. It also tells the leader its last index + 1 when the leader asks past the end of its log.
- On `InstallSnapshot`, the follower first applies the normal term and leader rules: an older term is rejected with its current term, and a term that is equal or higher makes the sender the leader for this term.
- A snapshot at or below `max(follower snapshotIndex, commitIndex)` is ignored and answered with success. Committed state never rolls back.
- Otherwise the follower saves `snapshot.json`, resets the log base with `resetFromSnapshot`, sets `snapshotIndex` and `commitIndex` to the snapshot index, saves metadata, then restores the state machine from the snapshot state. Later entries stay uncommitted until `AppendEntries` confirms them.
- `resetFromSnapshot` keeps later log entries only when the follower has an entry at `lastIncludedIndex` with the same term. Otherwise it drops the whole log, since those entries conflict with the leader.
- A successful `InstallSnapshot` reply sets the peer's `matchIndex` to the snapshot index and its `nextIndex` to index + 1. The leader only moves them forward, so a late duplicate reply does not undo progress.

## 5. RPCs

HTTP 400 means a bad request body (Spring rejects it before the Raft rules run).
HTTP 503 means the node has no Raft core wired yet. This cannot happen in a normal build; the handler bean always exists.

### POST /raft/request-vote

```json
{ "term": 2, "candidateId": 2, "lastLogIndex": 7, "lastLogTerm": 1 }
{ "term": 2, "voteGranted": true }
```

### POST /raft/append-entries

```json
{ "term": 2, "leaderId": 1, "prevLogIndex": 6, "prevLogTerm": 1,
  "entries": [ { "index": 7, "term": 2, "command": { "type": "PUT", "key": "a", "value": "1" } } ],
  "leaderCommit": 6 }
{ "term": 2, "success": true, "conflictIndex": -1 }
```

`conflictIndex` is used to speed up the backtracking. It is -1 when `success` is true.
It is `snapshotIndex + 1` when `prevLogIndex` is below the follower's snapshot, and `lastIndex + 1` when `prevLogIndex` is past the end of the follower's log.

### POST /raft/install-snapshot

```json
{ "term": 5, "leaderId": 1, "lastIncludedIndex": 10, "lastIncludedTerm": 3,
  "state": { "a": "1", "b": "2" } }
{ "term": 5, "success": true }
```

`success` is true when the follower now holds this snapshot or one that already covers it, and false when the request term is older than the follower's term (the reply carries the follower's current term).

## 6. Client API (any node)

| Method | Path | Behavior |
| --- | --- | --- |
| PUT | `/kv/{key}` body `{"value":"..."}` | Leader appends, waits for commit, then replies 200. Follower forwards to the leader. If leader is unknown, returns 503 with a hint. |
| GET | `/kv/{key}` | Served from the local state machine. Returns 200 with value, or 404 if the key is absent. Add `?consistent=true` for a linearizable read. |
| GET | `/kv/{key}?consistent=true` | Linearizable read (ReadIndex). Leader confirms with a fresh majority reply, waits for its no-op and the read index to be applied, then reads. Follower forwards to the leader. Returns 404 for a missing key, 503 when leadership is not confirmed. |
| DELETE | `/kv/{key}` | Same path as PUT: leader appends a DELETE, waits for commit, replies 200. |
| GET | `/status` | Node status for the dashboard: nodeId, port, role, term, leaderId, lastLogIndex, commitIndex, snapshotIndex, peer match index, last heartbeat time. |

Write flow on the leader:

1. Leader appends the entry to its own log and saves it.
2. Leader returns a future (pending write) to the HTTP handler.
3. Replication loop sends the entry to peers and collects results.
4. When a majority has the entry and its term is current, `commitIndex` advances.
5. State machine applies the entry; the save completes.
6. Pending write completes; HTTP replies 200.
7. If no majority answers within the request timeout (for example the node lost leadership), it replies 503. The entry may still be committed later by a new leader. This is normal Raft behavior.

Consistent read flow:

1. Any node receives `GET /kv/{key}?consistent=true`. A follower forwards it to the known leader.
2. The leader starts a new heartbeat round and asks the peers at once.
3. It waits for a majority reply in the current term and for its own no-op entry to commit.
4. It reads its state machine and returns the value, or 404 if the key is absent.
5. If it loses leadership, it returns 503 and the caller can retry on the new leader. If no majority replies within the write timeout, it returns 503.

## 7. Persistence Format

Data folder: `data/node-<id>/`

**meta.properties** (written whole file, then atomic move):

```
currentTerm=3
votedFor=1
commitIndex=12
```

**log.jsonl** (one JSON object per line, in index order with no gaps; normally index 1..N, after compaction index `snapshotIndex+1`..N):

```
{"index":1,"term":1,"command":{"type":"PUT","key":"name","value":"raft"}}
```

**snapshot.json** (the whole state at one log position, saved when a snapshot is taken or installed):

```
{
  "lastIncludedIndex": 100,
  "lastIncludedTerm": 4,
  "state": { "name": "raft" }
}
```

**state.json** (cache of the key-value map):

```
{"name":"raft"}
```

Rules:
- Every file is written whole through a temp file, forced to disk and moved into place (`AtomicFiles`).
- `log.jsonl` appends force the data to disk. On load, a broken line or an index gap is an error.
- On startup: load meta, load snapshot, load log on top of the snapshot base, restore the state machine from the snapshot state, replay committed entries from `snapshotIndex+1` to `commitIndex`, then start as FOLLOWER. A stale or missing `state.json` cannot change the result.
- If the saved `commitIndex` is behind the snapshot index (a stop during `InstallSnapshot` after saving `snapshot.json` but before metadata), startup uses the snapshot index as the commit index and saves the corrected metadata. A saved `commitIndex` beyond the last log index is an error.
- On truncate or compaction: rewrite `log.jsonl` with only the kept entries.
- Snapshot save order: on a local snapshot, `meta.properties` with the new commit index is already saved; the node then saves `snapshot.json` and trims `log.jsonl`. On `InstallSnapshot`, the node saves `snapshot.json`, resets the log base, saves metadata, then restores the state machine. A stop at any point leaves files that startup can restore.
- All four files are per node. Nodes never share a file.

## 8. Read Behavior

There are two read modes:

- Plain `GET /kv/{key}`: reads the local state machine and needs no quorum. This is simple and fast. A follower can return old data right after a write commits on the leader. The dashboard uses the local state and shows the leader.
- Consistent `GET /kv/{key}?consistent=true`: linearizable read with ReadIndex (Section 4.5). It costs one heartbeat round and a majority reply. A follower forwards it to the leader. If the leader cannot confirm leadership (for example 2 nodes are down), it steps down and returns 503 instead of an old value.

Writes and deletes always go through the leader and wait for commit, so a write followed by a consistent read sees the write.

## 9. Data Flows

### 9.1 Election

```
Follower timer fires
  -> role = CANDIDATE, term++, votedFor = self (save to disk)
  -> POST /raft/request-vote to both peers
  -> Peer: term ok? votedFor free (or same candidate)? log up-to-date?
     -> yes: save votedFor, reply granted=true
  -> Candidate counts votes
     -> 2 or more: role = LEADER, nextIndex = lastIndex+1, matchIndex = 0
     -> higher term seen: role = FOLLOWER
     -> split vote / timeout: new random timer, try again
```

### 9.2 Heartbeat and replication

```
Leader every 150 ms
  -> for each peer:
       if nextIndex <= snapshotIndex:
         POST /raft/install-snapshot(term, lastIncludedIndex, lastIncludedTerm, state)
         -> success: matchIndex = snapshotIndex; nextIndex = snapshotIndex + 1
       else:
         entries = log[nextIndex .. end]
         POST /raft/append-entries(term, prevLogIndex, prevLogTerm, entries, commitIndex)
         -> success: matchIndex = prevLogIndex + entries.size(); nextIndex = matchIndex + 1
         -> fail: nextIndex = max(1, conflictIndex) and retry on next tick
  -> commitIndex = highest N with majority matchIndex >= N and log[N].term == currentTerm
  -> save metadata with commitIndex
  -> apply entries oldCommit+1 .. commitIndex to state machine
  -> if commitIndex - snapshotIndex >= snapshot-interval:
       save snapshot.json, trim log.jsonl up to commitIndex
```

### 9.3 Write: PUT "a" = "1"

```
Client -> Node 3 (follower): PUT /kv/a
  Node 3: leaderId = 1 -> forward to Node 1
Node 1 (leader):
  append entry(index=7, term=2, PUT a=1) -> save log
  replicate to Node 2 and Node 3
  Node 2 ok, Node 3 ok -> matchIndex majority >= 7, term == 2
  commitIndex = 7 -> save meta -> apply to state -> save state
  reply 200 {"index":7,"term":2}
```

### 9.4 Leader failure

```
Node 1 (leader) stops.
Node 2 and Node 3: no heartbeat for 500-800 ms
  -> one of them starts an election with term+1
  -> wins (2 votes) -> becomes leader
  -> replicates its log and commits new entries with the new term
Old leader restarts:
  -> loads term and log, starts as FOLLOWER
  -> new leader backtracks nextIndex, sends missing entries
  -> old leader truncates conflicting uncommitted entries and catches up
```

### 9.5 Linearizable read (ReadIndex)

```
Client -> Node 3 (follower): GET /kv/a?consistent=true
  Node 3: leaderId = 1 -> forward GET /kv/a?consistent=true to Node 1
Node 1 (leader):
  round = heartbeatRound + 1
  send heartbeats with this round to Node 2 and Node 3
  wait until no-op of current term is committed and a majority answered this round
  read state machine -> reply 200 {"key":"a","value":"1"} (or 404)
No majority reply within write-timeout-ms:
  read fails, HTTP 503; no value is returned
```

### 9.6 Snapshot and log compaction

```
Node applies entries up to commitIndex = 100 (snapshot-interval = 100)
  -> snapshotStore.save(Snapshot(100, 4, state))
  -> raftLog.compact(100): log.jsonl now starts at index 101
  -> snapshotIndex = 100
Node stops between saving snapshot and trimming the log:
  -> on restart the RaftLog constructor drops entries <= 100 after checking the term at 100
Follower at index 100 is stopped; leader compacts to index 200
Follower restarts; leader has nextIndex = 101 <= snapshotIndex = 200
  -> leader sends InstallSnapshot(200, term, state)
  -> follower ignores it if 200 <= its own max(snapshotIndex, commitIndex)
  -> else saves snapshot.json, resets log base to 200, commitIndex = 200,
     saves metadata, restores state machine, replies success
  -> later entries arrive through AppendEntries and commit normally
```

## 10. Configuration

| Property / arg | Default | Meaning |
| --- | --- | --- |
| `node.id` | `1` | Unique node id (1, 2 or 3) |
| `node.port` | `8081` | HTTP port (also `server.port`) |
| `node.peers` | `1@localhost:8081,2@localhost:8082,3@localhost:8083` | All nodes including self |
| `node.data-dir` | `data/node-${node.id}` | Data folder |
| `node.raft.heartbeat-ms` | `150` | Heartbeat interval |
| `node.raft.election-timeout-min-ms` | `500` | Minimum election timeout |
| `node.raft.election-timeout-max-ms` | `800` | Maximum election timeout; also the leader check-quorum window |
| `node.raft.rpc-timeout-ms` | `300` | HTTP timeout for peer calls (including a snapshot send) |
| `node.raft.write-timeout-ms` | `3000` | How long a client write waits for commit; also how long a consistent read waits for majority confirmation |
| `node.raft.snapshot-interval` | `100` | Applied entries after which a node writes a snapshot and trims the log |
| `node.raft.random-seed` | none | Fixed seed for tests |

## 11. Frontend (RaftX Console)

- Next.js (App Router), React, TypeScript and Tailwind CSS in `frontend/`.
- Polls `/status` of all three nodes every second while the tab is visible (CORS is open for localhost origins).
- Pages: Cluster (`/`), Nodes (`/nodes`), Key-Value (`/kv`) and Consensus (`/consensus`).
- The Key-Value page calls the real `PUT`, `GET` and `DELETE /kv/{key}` endpoints; reads and writes are forwarded by the backend when the selected node is a follower.
- No fake data. A node that does not reply is shown as unreachable.
- The browser never calls the internal `/raft/*` endpoints.

## 12. Tests

See `docs/RAFTX_VERIFICATION_REPORT.md` for the recorded results of the full test run.

- Unit tests: `RaftLog` (including snapshot base, compaction, reset from snapshot), `StateMachine` (including restore from snapshot), `SnapshotStore`, election vote rules, commit rule, conflict backtracking, storage round-trips, ReadIndex rules and read timeout, snapshot writing and install rules, RPC controllers and `PeerClient`.
- Integration tests: three nodes with short timings on random ports. They check: elect a leader, write, consistent read, delete, failover and catch-up; and with `snapshot-interval=3`: snapshots trim the logs, a stopped follower catches up through `InstallSnapshot`, and a restarted node restores from its snapshot and log.
- Timings in tests are short and the random seed is fixed.
