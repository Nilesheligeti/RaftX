# RaftDB Backend Analysis

This document describes the repository as it exists now. It is based on the
source files, configuration, scripts and tests, not on README text alone.

Note on the name: the request calls the project "RaftX". The code, Maven
artifact, package names and documents use **RaftDB** (`com.raftdb`,
`artifactId=raftdb`, version `0.1.0`). This document uses RaftDB.

---

## 1. Programming Languages and Frameworks

| Layer | Technology | Source |
| --- | --- | --- |
| Backend language | Java 17 | `backend/pom.xml` (`java.version=17`) |
| Backend framework | Spring Boot 3.3.5 (`spring-boot-starter-web`) | `backend/pom.xml` |
| HTTP server | Embedded Tomcat (from Spring Boot web starter) | runtime |
| JSON | Jackson (`ObjectMapper`, Spring Boot default) | records and stores |
| Persistence | Local filesystem only, no database | `storage/` |
| Tests | JUnit 5 + Spring Boot Test (`MockMvc`, Mockito) | `backend/src/test` |
| Build tool | Maven, Spring Boot Maven plugin, final jar `raftdb-0.1.0.jar` | `backend/pom.xml` |
| Frontend (already present) | Vite 8, React 19, TypeScript 7, Tailwind CSS 4 | `frontend/package.json` |
| Frontend build | `tsc --noEmit && vite build` | `frontend/package.json` |
| Scripts | Bash (Git Bash on Windows) | `scripts/*.sh` |

No Raft library, database driver, Spring Security, Spring Data, WebSocket
starter, Actuator, Micrometer, WebFlux, or Docker is used.

---

## 2. Architecture and Folder Structure

```
RaftDB/
  ARCHITECTURE.md, DEVELOPMENT_PLAN.md, TASKS.md, PROGRESS.md, README.md
  backend/
    pom.xml
    src/main/java/com/raftdb/
      RaftDbApplication.java      Spring Boot main class
      config/                     NodeProperties, RaftConfig, WebConfig (CORS)
      raft/                       RaftNode, RaftState, RaftLog, StateMachine,
                                  Command, LogEntry, Snapshot, role, exceptions
      rpc/                        RPC records, RaftRpcController, RaftRpcHandler, PeerClient
      storage/                    MetadataStore, LogStore, StateMachineStore,
                                  SnapshotStore, AtomicFiles
      kv/                         KvController, KvClient, request/response records
      status/                     StatusController
    src/main/resources/application.properties
    src/test/java/com/raftdb/    unit + cluster integration tests
  frontend/                       existing React dashboard (Vite project)
    src/App.tsx, api.ts, types.ts, format.ts, components/
    package.json, vite.config.ts, index.html
  scripts/
    start-cluster.sh              starts nodes 1..3 on 8081..8083
    stop-cluster.sh               stops them by pid file
  docs/frontend/                  this analysis set (new)
```

Runtime folders `data/node-<id>/` and `logs/` are created when nodes run and
are ignored by git. `backend/data/node-1` and `node-2` exist from earlier
manual runs; they are runtime artifacts, not source.

The architecture is one Spring Boot app started three times, once per node.
Nodes talk to each other only over HTTP. Each node has its own port, state,
timers and data folder. There is no shared database.

---

## 3. Existing Backend Implementation

- `RaftDbApplication`: starts Spring Boot with `@EnableConfigurationProperties(NodeProperties.class)`.
- `RaftConfig`: creates the per-node beans:
  - `RaftState` (validates that `node.id` is in `node.peers` and that its address equals `node.host:node.port`),
  - `MetadataStore`, `LogStore`, `StateMachineStore`, `SnapshotStore` in the node data folder,
  - `RaftLog` loaded on top of the saved snapshot base,
  - `StateMachine` loaded from `state.json`.
- `RaftNode` is a `@Component` that owns all Raft rules. `@PostConstruct start()`
  loads metadata, snapshot and log, restores the state machine, sets the node
  to FOLLOWER and starts the election timer. `@PreDestroy stop()` cancels timers
  and fails pending reads.
- `RaftState` holds volatile fields shared with `/status`.
- `KvController` serves the key-value API, forwards writes and consistent reads
  from a follower to the leader through `KvClient`.
- `StatusController` returns the current node status as JSON.
- `RaftRpcController` serves the three Raft RPCs and fails with 503 when no
  `RaftRpcHandler` exists (a pre-Phase-4 guard; in the built app `RaftNode` is
  always present).
- `WebConfig` opens CORS for any origin matching `http://localhost:*` or
  `http://127.0.0.1:*`, methods GET, POST, PUT, DELETE, OPTIONS, all headers.

---

## 4. Raft Consensus Implementation

Implemented from scratch in `RaftNode`, `RaftLog`, `RaftState`, `StateMachine`,
`Command`, `LogEntry`, `Snapshot`. Rules implemented:

- Terms, roles (FOLLOWER, CANDIDATE, LEADER), one vote per term, persistent
  term/vote/log/commit index.
- Log matching with `prevLogIndex`/`prevLogTerm`.
- Conflict backtracking with a `conflictIndex` hint:
  - `snapshotIndex + 1` if `prevLogIndex` is covered by the follower snapshot,
  - `lastIndex + 1` if `prevLogIndex` is past the follower log end,
  - `prevLogIndex` otherwise.
- Commit rule: highest index `N` above `commitIndex` with `log[N].term == currentTerm`
  and copies on a majority. Quorum is `peers.size() / 2 + 1` (2 of 3).
- New leader appends one `NOOP` entry in its term; a one-node cluster commits it at once.
- Leader check-quorum: a leader with no reply from a majority within the
  election timeout maximum (`node.raft.election-timeout-max-ms`, default 800 ms)
  steps down to FOLLOWER (`hasMajorityContact`, `lastPeerContactNanos`).
- Leader sends heartbeats every `heartbeat-ms`.
- Linearizable reads with ReadIndex: a fresh heartbeat round, majority ack for
  that round in the current term, wait for the term no-op to commit, then read.
  Commit and apply run under the same lock, so there is no separate applied-index
  field. Each read has its own round (`peerAckRound`); lost leadership fails the
  read with `NotLeaderException`; no majority within `write-timeout-ms` fails it
  with `ReadTimeoutException`.
- Snapshots and log compaction: after `snapshot-interval` applied entries
  (`commitIndex - snapshotIndex >= snapshot-interval`), the node writes
  `snapshot.json` and then compacts `log.jsonl`. `RaftLog` keeps the snapshot
  index and term as its base.
- `InstallSnapshot`: the leader sends its snapshot when a peer's `nextIndex <= snapshotIndex`.
  The follower ignores snapshots at or below `max(snapshotIndex, commitIndex)`,
  saves the snapshot, resets the log base, sets commit index to the snapshot
  index, saves metadata, restores the state machine, and keeps later entries
  only when its entry at `lastIncludedIndex` has the same term.
- Startup handles crash windows: drops log entries at or below the snapshot
  index; clamps a saved `commitIndex` behind the snapshot index up to the
  snapshot index and persists it; rejects a saved `commitIndex` beyond the last log index.
- All state changes hold one `synchronized (lock)` monitor. Calls to peers run
  outside the lock on cached thread pools. Three executors per node: timer,
  heartbeat, RPC.

Not implemented: pre-vote, leader leases, membership changes, request
deduplication, batching/pipelining, chunked snapshots, read batching, TLS.

---

## 5. Leader Election Implementation

- Randomized election timeout between `election-timeout-min-ms` (500) and
  `election-timeout-max-ms` (800), optional fixed `node.raft.random-seed`.
- On timeout: become CANDIDATE, `term++`, `votedFor = self`, save metadata,
  reset timer, send `RequestVote` to all other peers in parallel.
- `handleRequestVote`: reject lower term; advance term and step down on higher
  term; grant only if vote is free or same candidate and candidate log is at
  least as up to date (last term, then last index); save `votedFor` before
  replying; restart election timer on grant or higher term.
- On majority votes: become LEADER, append NOOP, initialize `nextIndex = lastIndex+1`,
  `matchIndex = 0`, reset leader read tracking, start heartbeat task.
- A leader steps down on a higher term in any reply, on the check-quorum rule,
  or when an `AppendEntries`/`InstallSnapshot` with equal or higher term arrives.

---

## 6. Heartbeat Mechanism

- The leader runs `sendHeartbeats` on a scheduled task every `heartbeat-ms`
  (default 150 ms), and also right away on a new write or consistent read.
- An empty `AppendEntries` is a heartbeat. It carries term, leader id,
  `prevLogIndex`/`prevLogTerm`, entries (possibly empty) and `leaderCommit`.
- Followers reset their election timer only on a valid RPC from the current
  leader (`AppendEntries` with term >= current, or `InstallSnapshot`).
- Followers record `lastHeartbeatTime`; leaders record it when they send.
- Every peer reply in the current term updates `lastPeerContactNanos` for
  check-quorum and `peerAckRound` for ReadIndex.

---

## 7. Log Replication Implementation

- Leader builds one request per peer from `nextIndex`:
  - snapshot request if `nextIndex <= snapshotIndex`,
  - otherwise `AppendEntries` with `entriesFrom(nextIndex)` and
    `prevLogIndex = nextIndex - 1`, `prevLogTerm = termAt(prevLogIndex)`.
- Follower merges entries: skips indexes at or below the snapshot, skips
  duplicate indexes with the same term, truncates on a term conflict above
  committed index (a conflict at or below committed index is an error), appends
  new entries, saves the log to disk.
- Follower advances commit to `min(leaderCommit, lastNewIndex)` and applies.
- Leader updates `matchIndex` only upward, then `nextIndex = match + 1`, and
  tries to advance commit. Failed replies move `nextIndex` back only when the
  reply belongs to the current `nextIndex` attempt.
- Successful `InstallSnapshot` updates `matchIndex`/`nextIndex` only when the
  snapshot index is above the current match, so late duplicates do not regress.
- The leader replicates one request per peer per heartbeat tick. There is no
  batching of multiple in-flight requests beyond that.

---

## 8. Key-Value Storage Implementation

- `StateMachine` is a `TreeMap<String, String>` protected by `synchronized`.
- Commands: `PUT key value`, `DELETE key`, `NOOP`. Values are strings only.
- Entries apply only after commit, in index order.
- After each apply the whole map is saved to `state.json`.
- `restore(snapshotState, committedAfter)` clears the map, loads snapshot state,
  replays later entries, then saves `state.json` once.
- `snapshot()` returns an unmodifiable sorted copy; used for snapshots and
  install-snapshot messages.
- No key listing, prefix scan, TTL, version, CAS, watch or multi-key operation.
  A key must be non-blank; an empty string value is accepted; there is no key or
  value length limit in code.

---

## 9. Persistence Mechanism

Per-node folder `data/node-<id>/` (default), overridable with `node.data-dir`.

| File | Content | Write method |
| --- | --- | --- |
| `meta.properties` | `currentTerm`, `votedFor`, `commitIndex` | whole file via temp + fsync + atomic move |
| `log.jsonl` | One JSON `LogEntry` per line, indexes in order with no gaps; starts at 1 before compaction and at `snapshotIndex + 1` after | append + fsync; rewrite via atomic move on truncate/compaction |
| `snapshot.json` | `lastIncludedIndex`, `lastIncludedTerm`, `state` map | whole file via atomic move |
| `state.json` | Key-value map, a cache | whole file via atomic move |

- Saves happen before replies: term/vote before vote replies; log append before
  write replies/commit; commit index before apply; snapshot file before log trim;
  on `InstallSnapshot`, snapshot, then log base reset, then metadata, then state.
- On startup `RaftConfig` reads the snapshot and loads the log on top of it;
  `RaftNode.start()` restores state from the snapshot and replays committed
  entries from `snapshotIndex+1` to `commitIndex`, then saves state.
- Startup validates: log snapshot base equals snapshot file index; no index gaps;
  term at snapshot index matches; commit index not beyond last log index.
- A stop between snapshot save and log trim is repaired on startup by dropping
  covered entries. A stop during `InstallSnapshot` before metadata save is
  repaired by clamping the saved commit index up to the snapshot index.
- Broken log lines, index gaps, corrupt snapshot or bad numeric metadata are
  startup errors, not auto-repaired.

---

## 10. Cluster Configuration

- Fixed membership from `node.peers`: `id@host:port` entries separated by commas.
  Must include the node itself and its address must equal `node.host:node.port`.
- Node id, port, host, peer list, data dir and all Raft timings come from
  `NodeProperties` (`node.*` in `application.properties`, environment variables,
  or command-line arguments).
- A peer that is unknown in `node.peers` cannot be a leader target: writes and
  reads return 503 with `leaderId`.
- No runtime add/remove node, no joint consensus, no discovery service.

---

## 11. Existing REST APIs

All endpoints are plain JSON over HTTP. There is no API version prefix.

| Method | Path | Implemented in | Purpose |
| --- | --- | --- | --- |
| GET | `/status` | `StatusController` | Current state of one node |
| PUT | `/kv/{key}` | `KvController` | Write a key (leader; follower forwards) |
| GET | `/kv/{key}` | `KvController` | Local read, or linearizable read with `?consistent=true` |
| DELETE | `/kv/{key}` | `KvController` | Delete a key (leader; follower forwards) |
| POST | `/raft/request-vote` | `RaftRpcController` | Internal Raft RPC |
| POST | `/raft/append-entries` | `RaftRpcController` | Internal Raft RPC (heartbeat or entries) |
| POST | `/raft/install-snapshot` | `RaftRpcController` | Internal Raft RPC (snapshot transfer) |
| OPTIONS | any path | Spring CORS | Browser preflight |

There are no other controllers. See `API_CONTRACT.md` for details.

---

## 12. WebSocket or Server-Sent Events Support

None. Search found no `WebSocket`, `SseEmitter`, `text/event-stream` or related
dependencies. The dashboard polls `GET /status` every 1 second.

---

## 13. Health-Check Endpoints

There is no dedicated health endpoint and no Spring Boot Actuator.
`GET /status` is the only liveness/state check. The start script waits for
`GET /status` on each node. A node that answers `/status` with HTTP 200 is
reachable; it does not prove the node has a leader or a quorum.

---

## 14. Metrics and Monitoring Endpoints

No Actuator, Micrometer, Prometheus or custom metrics endpoints. Monitoring data
exists only in the `GET /status` response of each node:

- role, term, votedFor, leaderId, log indexes, snapshot index, heartbeat time,
  uptime, and (for leaders only) per-peer `matchIndex`/`nextIndex`.
- No counters, histograms, request rates, election counts, snapshot counts,
  history, or log text. Node logs go to stdout and, with the script, to
  `logs/node-<id>.log`.

---

## 15. Authentication and Authorization

None. No Spring Security dependency, no filters, no tokens, no users, no roles.
Any client that can reach a node can read, write, delete and call internal Raft
RPCs. CORS is open to any localhost/127.0.0.1 port. The project is intended for
local use.

---

## 16. Docker and Docker Compose Configuration

None. No `Dockerfile`, `docker-compose.yml`, or container scripts exist. Nodes
run as local Java processes through scripts or manual commands.

---

## 17. Existing Tests

14 test classes under `backend/src/test/java/com/raftdb/`. A source search finds
143 `@Test` methods in total. The last recorded full run in `PROGRESS.md` was 139
tests before the snapshot review; a later focused run had 114 tests pass. The
full suite was not rerun for this document.

| Test class | Tests (source) | Covers |
| --- | --- | --- |
| `RaftNodeTest` | 40 | elections, heartbeats, replication, persistence, no-op, check-quorum, ReadIndex, snapshots, install-snapshot, crash restore |
| `RaftLogTest` | 14 | log matching, merge, truncate, snapshot base, compaction, reset from snapshot |
| `LogStoreTest` | 18 | load, append, truncate, rewrite, validation |
| `StateMachineStoreTest` | 8 | save/load sorted map, errors |
| `StateMachineTest` | 10 | apply, restore, replay, snapshot copy |
| `SnapshotStoreTest` | 7 | save/load, overwrite, sorted read-only state |
| `MetadataStoreTest` | 7 | save/load, defaults, validation |
| `KvControllerTest` | 6 | PUT/GET/DELETE, forwarding writes and consistent reads, error replies |
| `RaftRpcControllerTest` | 11 | RPC contract, invalid bodies, wrong method |
| `PeerClientTest` | 7 | HTTP calls, timeouts, paths |
| `StatusControllerTest` | 3 | `/status` fields, CORS header |
| `NodePropertiesTest` | 6 | peer parsing, data dir, defaults |
| `NodePropertiesBindingTest` | 3 | Spring property binding |
| `ClusterIntegrationTest` | 3 | three real Spring nodes: election/write/consistent read/delete, leader failover and catch-up, snapshots/install-snapshot/restore |

Tests use short fixed timings and sometimes a fixed random seed. The cluster
tests use random free ports, `@TempDir` folders, heartbeat 100 ms, election
1000-1500 ms, RPC timeout 500 ms, write timeout 5000 ms.

---

## 18. Environment Variables and Application Configuration

`application.properties` (defaults):

```
spring.application.name=raftdb
server.port=${node.port:8081}
node.id=1
node.host=localhost
node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
node.data-dir=
node.raft.heartbeat-ms=150
node.raft.election-timeout-min-ms=500
node.raft.election-timeout-max-ms=800
node.raft.rpc-timeout-ms=300
node.raft.write-timeout-ms=3000
node.raft.snapshot-interval=100
```

| Setting | Default | Effect |
| --- | --- | --- |
| `node.id` | `1` | Node id, used to find self in `node.peers` and default data folder |
| `node.port` | `8081` | HTTP port; `server.port` reads it through `${node.port:8081}` |
| `node.host` | `localhost` | Host in this node's own address (`host:port`) |
| `node.peers` | 3-node local list | Cluster members, includes self |
| `node.data-dir` | empty -> `data/node-<id>` | Data folder |
| `node.raft.heartbeat-ms` | `150` | Heartbeat period |
| `node.raft.election-timeout-min-ms` | `500` | Election timeout lower bound |
| `node.raft.election-timeout-max-ms` | `800` | Election timeout upper bound; leader check-quorum window |
| `node.raft.rpc-timeout-ms` | `300` | Connect/read timeout for peer RPCs; also peer connect timeout and the bound on snapshot send time |
| `node.raft.write-timeout-ms` | `3000` | Client write wait for commit; consistent read wait for majority confirmation; follower-to-leader read timeout is this + 1000 ms |
| `node.raft.snapshot-interval` | `100` | Applied entries after which a node snapshots and trims the log |
| `node.raft.random-seed` | none | Fixed seed for tests; not in `application.properties` |

There are no custom environment-variable names in code. Spring Boot can bind
the same keys through environment variables (for example `NODE_ID`,
`NODE_PORT`, `NODE_PEERS`, `NODE_RAFT_WRITE_TIMEOUT_MS`) by relaxed binding, but
the scripts and docs use command-line arguments. The only required JS runtime
setting is the Node.js PATH for the existing frontend.

---

## 19. How Multiple Nodes Are Started

Script (from project root):

```bash
bash scripts/start-cluster.sh
```

- Builds `backend/target/raftdb-0.1.0.jar` with Maven if missing.
- Starts node `i` on port `8080 + i` for i = 1, 2, 3 with:
  `--node.id=i --node.port=8080+i --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083 --node.data-dir=data/node-i`.
- Appends stdout/stderr to `logs/node-<id>.log`, writes pid to `logs/node-<id>.pid`.
- Skips a node that already answers `/status`.
- Waits up to 60 s for all three `/status` endpoints, then prints role and term.
- Reuses `data/` folders, so a restarted cluster keeps its data.

By hand (three terminals):

```bash
java -jar backend/target/raftdb-0.1.0.jar --node.id=1 --node.port=8081 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
java -jar backend/target/raftdb-0.1.0.jar --node.id=2 --node.port=8082 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
java -jar backend/target/raftdb-0.1.0.jar --node.id=3 --node.port=8083 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
```

Stopping:

```bash
bash scripts/stop-cluster.sh
```

It kills processes from pid files, waits up to 15 s for ports to free, keeps
data and logs. The scripts assume the three default nodes and ports.

---

## 20. How the Backend Is Compiled and Executed

- Compile only: `cd backend && mvn -q compile`
- Unit and integration tests: `cd backend && mvn -B test`
- Single test class: `cd backend && mvn -B -Dtest=ClusterIntegrationTest test`
- Package: `cd backend && mvn -B -q package -DskipTests`
  -> `backend/target/raftdb-0.1.0.jar`
- Run one node: `java -jar backend/target/raftdb-0.1.0.jar --node.id=1 ...`
- Run all three: `bash scripts/start-cluster.sh`
- Tool versions seen on this machine: Java 17.0.20 (Temurin), Maven 3.9.11.
  The existing frontend needs Node.js on PATH (`/c/Users/91888/tools/node` on
  this machine). Frontend commands: `npm run build`, `npm run dev` (127.0.0.1:5173),
  `npm run preview` (127.0.0.1:4173).

---

## Existing Frontend (found during inspection)

The repository already has a working React dashboard in `frontend/`. It is not
a greenfield project. It currently:

- Polls `GET /status` of `http://localhost:8081`, `8082`, `8083` every 1 s
  with a 900 ms request timeout.
- Shows a header, three `NodeCard`s, `PeerTable` for the leader, and
  `KeyValuePanel` with node selector, key, value and PUT/GET/DELETE buttons.
- Sends writes and reads to the selected node with an 8 s timeout; GET is
  always a local read.
- Shows unreachable nodes and a response box for each KV request.
- Does not show `snapshotIndex`, does not offer `?consistent=true`, has no
  URL routing, and has no history or charts.

This matters for the plan: any frontend work should extend or replace this
dashboard, not assume the folder is empty.

---

## Final Summary of What the Backend Actually Supports

Supported through HTTP:

- One node's live status: role, term, vote, leader, log/commit/snapshot
  indexes, heartbeat time, uptime, peer tracking for leaders.
- Writes (`PUT`/`DELETE`) on any node with leader forwarding, wait for commit.
- Local reads on any node.
- Linearizable reads with `?consistent=true`, including forwarding from followers.
- Three internal Raft RPCs over HTTP.
- Three-node cluster with failure recovery, snapshots, log compaction and
  snapshot install, storing data in local files only.

Not supported:

- Any auth, TLS, user roles, audit trail.
- Key listing, full-state export, log or event inspection over HTTP.
- Cluster start/stop/restart, membership change, leader forcing, manual
  snapshot trigger or other control actions.
- WebSocket/SSE, health/metrics endpoints, charts or historical data.
- Bulk operations, TTL, non-string values, retries with deduplication, Docker.
