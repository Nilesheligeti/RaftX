# RaftDB Development Plan

RaftDB is a distributed key-value database with three independent server nodes.
The nodes agree on one shared log with the Raft consensus algorithm.
We implement Raft ourselves with Java 17 and Spring Boot 3.

## 1. Goals

- Three independent nodes on ports 8081, 8082 and 8083.
- Leader election with a randomized election timeout.
- `RequestVote` and `AppendEntries` RPCs over HTTP REST.
- Heartbeats, log replication, quorum and commit index.
- A state machine with `PUT`, `GET` and `DELETE`.
- Persistent storage on the local filesystem.
- Leader failure recovery and follower recovery.
- A new leader adds one no-op entry, and a leader without majority contact steps down (check-quorum).
- Linearizable reads with the ReadIndex method (`GET /kv/{key}?consistent=true`).
- Snapshots and log compaction: nodes save their state and log position, trim old log entries, and restore from the snapshot on restart. A leader sends its snapshot to a follower behind the trimmed log (`InstallSnapshot`).
- A React monitoring dashboard.
- Automated tests with JUnit 5.

## 2. Rules We Follow

- Use only free and open-source tools.
- Write all Raft logic ourselves. No etcd, Ratis, Hazelcast, ZooKeeper or Raft library.
- Keep the code simple and readable. One node runs the same code with different configuration.
- No fake features and no placeholder methods.
- No fake test results. Report only what we ran and saw.
- Fix errors before we start the next phase.

## 3. Environment (checked)

| Tool | Status |
| --- | --- |
| Java | OpenJDK 17.0.20 (Temurin) |
| Maven | 3.9.11 |
| Node.js / npm | Not found on the Git Bash PATH. Must be checked or installed in Phase 9. |
| OS | Windows, Git Bash terminal |

## 4. Project Layout (target)

```
RaftDB/
  DEVELOPMENT_PLAN.md
  ARCHITECTURE.md
  TASKS.md
  PROGRESS.md
  backend/          Spring Boot 3 + Java 17 + Maven
  frontend/         React + TypeScript + Tailwind (Vite)
  scripts/          Helper scripts to run the 3 nodes (later phase)
  data/             Node data files created at runtime (not committed)
```

## 5. Conventions

- One backend application. Node identity comes from arguments or environment variables.
- Start command (after build):
  `java -jar backend/target/raftdb-0.1.0.jar --node.id=1 --node.port=8081 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083`
- Data folder per node: `data/node-<id>/`.
- Package root: `com.raftdb`.
- Time units in milliseconds unless stated.
- Default timings: heartbeat 150 ms, election timeout random between 500 and 800 ms.
  (These are configurable. Raft only requires: heartbeat << election timeout, and randomness in the timeout.)
- Snapshot interval: 100 applied entries (`node.raft.snapshot-interval`).
- Each node saves a snapshot and trims the log after `snapshot-interval` applied entries. Startup restores the snapshot, then replays committed log entries after the snapshot index.

## 6. Implementation Phases

Each phase is small. Each phase ends with a compile and the tests that cover it.

| Phase | Name | Main Deliverable | Exit Check |
| --- | --- | --- | --- |
| 0 | Planning | This file, ARCHITECTURE.md, TASKS.md, PROGRESS.md | Files exist and match the request |
| 1 | Backend skeleton | Maven project, node config, `/status` endpoint | `mvn test` passes; 3 nodes start on 8081-8083 |
| 2 | Persistent storage | `MetadataStore`, `LogStore`, `StateMachineStore` | Unit tests for save/load/truncate pass |
| 3 | RPC layer | RPC request/response records, REST controllers, `PeerClient` | Controller tests pass |
| 4 | Leader election | Roles, election timer, `RequestVote` | 3 nodes elect one leader; unit tests pass |
| 5 | Heartbeats | `AppendEntries` with empty entries, leader authority | Followers reset timer on heartbeat; old leader steps down |
| 6 | Log replication and KV | Log matching, append, commit index, apply, PUT/GET/DELETE | 3-node cluster stores and returns data |
| 7 | Persistence and restart | Save term/vote/log/commit index; reload on start | Killed node restarts and catches up |
| 8 | Failure recovery | Kill leader, failover, rejoin, catch-up | New leader elected; data kept; old leader catches up |
| 9 | React dashboard | Node status, log view, KV operations | Dashboard shows 3 nodes and real state |
| 10 | Final tests and docs | Integration tests, failure tests, README | Full test run passes; results recorded in PROGRESS.md |

## 6.1 Follow-up Phases (completed)

These came after Phase 10. Each one is recorded in TASKS.md (F1, F2, F3) and PROGRESS.md.

| Phase | Name | Main Deliverable | Exit Check |
| --- | --- | --- | --- |
| F1 | Leader no-op and check-quorum | New leader appends a `NOOP` entry; leader steps down without majority contact for one election timeout | Tests pass; live 3-node check recorded |
| F2 | Linearizable reads (ReadIndex) | Leader confirms leadership with a fresh heartbeat round, waits for its no-op and the read index to be applied; follower forwards `?consistent=true` reads | Unit tests, cluster test, live 3-node check; read timeout and step-down return 503 |
| F3 | Snapshots and log compaction | `Snapshot` + `SnapshotStore` (`snapshot.json`), `RaftLog` snapshot base and `compact`, snapshot trigger in `commitAndApply`, restore on startup, `InstallSnapshot` RPC for followers behind the trimmed log | Unit and cluster tests; live 3-node check with a stopped follower catching up through a snapshot |

## 7. Definition of Done for Each Task

1. Code compiles with `mvn -q compile` (backend) or `npm run build` (frontend).
2. Relevant tests pass, or we state that we could not run them and why.
3. TASKS.md is updated.
4. PROGRESS.md is updated with what we did, what we ran, and what is next.

## 8. Known Risks

- **Node.js missing:** frontend work needs Node.js and npm. We must check or install them before Phase 9.
- **Timing on Windows:** timeout values must be well above scheduling jitter. We keep heartbeat <= 150 ms and election timeout >= 500 ms. A pause longer than the election timeout maximum (the check-quorum window) makes a healthy leader step down and adds a no-op entry.
- **Tests with time:** randomized timeouts make tests slow or flaky. We allow tests to set short, fixed timings and a seeded random source. Snapshot tests use `snapshot-interval=3` and exact indexes, so a pause that causes an extra election can shift them.
- **Snapshot size:** a snapshot is the whole key-value state in one JSON file and one RPC message. `node.raft.rpc-timeout-ms` limits how large it can be in practice. Large states need a larger timeout and a larger write timeout for consistent reads.
- **Snapshot crash windows:** a node can stop between saving `snapshot.json` and trimming `log.jsonl`, or during `InstallSnapshot` before metadata is saved. Startup handles both cases: it drops log entries the snapshot covers, checks the term at the snapshot index, and moves a saved `commitIndex` that is behind the snapshot index up to the snapshot index.
