# RaftDB Tasks

Legend:
- [ ] Pending
- [~] In progress
- [x] Completed
- [!] Blocked

## Phase 0: Planning

- [x] P0-1 Inspect the workspace and tools
- [x] P0-2 Write DEVELOPMENT_PLAN.md
- [x] P0-3 Write ARCHITECTURE.md
- [x] P0-4 Write TASKS.md
- [x] P0-5 Write PROGRESS.md

## Phase 1: Backend Skeleton

- [x] P1-1 Create `backend/` Maven project (Java 17, Spring Boot 3)
- [x] P1-2 Add `NodeProperties` and `RaftConfig` (node id, port, peers, timings)
- [x] P1-3 Add `/status` endpoint with real node fields
- [x] P1-4 Enable CORS for the dashboard dev server
- [x] P1-5 Build the jar and start 3 nodes on 8081, 8082, 8083; check `/status` on each

## Phase 2: Persistent Storage

- [x] P2-1 `MetadataStore` (currentTerm, votedFor, commitIndex) with atomic file replace
- [x] P2-2 `LogStore` (append entry, rewrite on truncate, load on start)
- [x] P2-3 `StateMachineStore` (save and load key-value map)
- [x] P2-4 Unit tests for all three stores

## Phase 3: RPC Layer

- [x] P3-1 RPC request/response records
- [x] P3-2 `RaftRpcController` with `/raft/request-vote` and `/raft/append-entries`
- [x] P3-3 `PeerClient` HTTP client with timeout
- [x] P3-4 Tests for controller contract

## Phase 4: Leader Election

- [x] P4-1 `RaftRole`, `RaftLog`, `StateMachine` core classes
- [x] P4-2 Randomized election timer with reset rules
- [x] P4-3 `RequestVote` handler with term, vote and log checks
- [x] P4-4 Candidate vote counting and leader promotion
- [x] P4-5 Unit tests for vote rules
- [x] P4-6 Run 3 nodes and confirm one leader is elected

## Phase 5: Heartbeats

- [x] P5-1 Leader sends periodic `AppendEntries` heartbeats
- [x] P5-2 Follower resets election timer only on valid leader RPCs
- [x] P5-3 Higher term causes step-down to follower
- [x] P5-4 Run 3 nodes and confirm stable leader

## Phase 6: Log Replication and KV Operations

- [x] P6-1 Log matching check with `prevLogIndex` and `prevLogTerm`
- [x] P6-2 Conflict truncation and `nextIndex` backtracking
- [x] P6-3 Match index tracking and commit index rule
- [x] P6-4 Apply committed entries to state machine
- [x] P6-5 Pending write futures: reply after apply or timeout
- [x] P6-6 `PUT`, `GET`, `DELETE` endpoints with leader forwarding
- [x] P6-7 Unit tests for replication logic
- [x] P6-8 Run 3 nodes and verify write, read and delete

## Phase 7: Persistence and Restart

- [x] P7-1 Save term, vote, log and commit index before replies
- [x] P7-2 Reload state on startup and replay committed entries
- [x] P7-3 Test: stop a node, restart it, confirm state is restored

## Phase 8: Failure Recovery

- [x] P8-1 Test: kill the leader, confirm a new leader is elected
- [x] P8-2 Test: writes work after failover and no committed data is lost
- [x] P8-3 Test: restart the old leader, confirm it catches up
- [x] P8-4 Test: two nodes down, cluster stops committing writes
- [x] P8-5 Document actual observed results in PROGRESS.md

## Follow-up: Leader No-op and Check-Quorum

- [x] F1-1 Add a NOOP command that changes nothing in the state machine
- [x] F1-2 New leader appends one no-op entry in its own term
- [x] F1-3 Leader steps down to follower when it has no majority contact within an election timeout
- [x] F1-4 Add tests for both behaviors and run a live 3-node check

## Phase 9: React Dashboard

- [x] P9-0 Check or install Node.js and npm (installed Node.js v26.15.1 LTS with npm 11.21.3 to `C:\Users\91888\tools\node`)
- [x] P9-1 Create Vite React TypeScript project in `frontend/`
- [x] P9-2 Add Tailwind CSS
- [x] P9-3 Node status cards (role, term, leader, log length, commit index)
- [x] P9-4 Peer match index table and heartbeat indicator
- [x] P9-5 Key-value panel (PUT, GET, DELETE, node selector)
- [x] P9-6 Build check and run against 3 live nodes

## Phase 10: Final Tests and Docs

- [x] P10-1 Integration test: 3 nodes elect leader and commit a write
- [x] P10-2 Integration test: leader failover keeps data
- [x] P10-3 Scripts to start and stop a 3-node cluster
- [x] P10-4 README with run instructions
- [x] P10-5 Full test run; record real results in PROGRESS.md

## Follow-up: Linearizable Reads (ReadIndex)

- [x] F2-1 Track heartbeat rounds and per-peer round replies in `RaftNode`
- [x] F2-2 Leader ReadIndex: fresh heartbeat round, majority confirmation, wait for the term no-op and the read index to be applied
- [x] F2-3 Followers forward `GET /kv/{key}?consistent=true` to the leader
- [x] F2-4 Unit tests for ReadIndex rules and the KV endpoint (`RaftNodeTest` 35, `KvControllerTest` 6)
- [x] F2-5 Live 3-node check and results in PROGRESS.md
- [x] F2-6 Review: remove unused state, fail waiting reads on stop, add read-timeout test, repeat runs for flake check

## Follow-up: Snapshots and Log Compaction

- [x] F3-1 `Snapshot` record and `SnapshotStore` (`snapshot.json`) with atomic save and load
- [x] F3-2 `RaftLog` snapshot base: trimmed log keeps the snapshot index and term, and log matching, merges, truncate and replay respect it
- [x] F3-3 Nodes write a snapshot and trim the log after `snapshot-interval` applied entries; startup restores the snapshot then replays later committed entries
- [x] F3-4 `InstallSnapshot` RPC: the leader sends its snapshot to a follower behind the trimmed log; the follower installs it without rolling committed state back
- [x] F3-5 Tests for snapshot store, log compaction, `RaftNode` snapshot rules, RPC, status and 3-node restore (full suite 139 tests)
- [x] F3-6 Live 3-node check and real results in PROGRESS.md

## Feature 4: Workload Simulator (E-commerce, Cache, Sessions)

- [x] F4-1 Shared consensus-only workload support (`ReplicatedStore`, leader forwarding, controller base)
- [x] F4-2 E-commerce inventory endpoints with atomic purchase and concurrent no-oversell protection
- [x] F4-3 Distributed cache endpoints with lazy replicated TTL expiration
- [x] F4-4 User session endpoints with TTL and explicit lazy replicated expiry
- [x] F4-5 `/workloads` frontend simulator with four profiles, config, Start/Pause/Stop, live logs, counters, duration and throughput chart
- [x] F4-6 Backend tests (`WorkloadControllersTest` 6 tests; full suite 161 pass) and frontend typecheck/lint/build
- [x] F4-7 Live 3-node test covering concurrent operations, follower forwarding, lazy expiry, banking regression, leader kill and recovery

## Follow-up: Benchmark Debugging and Verification

- [x] F5-1 Fix benchmark configuration validation, add key-size input, fix read-only/mixed write counts and read-key seeding
- [x] F5-2 Rewrite benchmark engine with bounded worker pool, per-request timeout, cancellation, leader rediscovery and live progress
- [x] F5-3 Correct lifecycle statuses, latency/accounting/rate metrics, unavailable-value display, replication-delay matching and throughput chart bucketing
- [x] F5-4 Add dependency-free benchmark regression suite (`npm run test:benchmark`, 13 tests)
- [x] F5-5 Live browser verification on 3-node cluster: 100/1,000 requests, read-only, write-only, mixed, stop/reset/rerun, invalid config, leader failure and recovery, data preservation
- [x] F5-6 Frontend typecheck/lint/build, backend tests and `docs/BENCHMARK_DEBUGGING_REPORT.md`
