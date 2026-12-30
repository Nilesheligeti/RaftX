# RaftDB Progress Log

Newest entries are at the top.

## 2026-12-30 - Benchmark Debugging and Verification

### What was fixed

- Rewrote the benchmark configuration, engine, metrics, dashboard and charts under `frontend/src/features/benchmark/` without adding backend endpoints or changing Raft consensus. Full report: `docs/BENCHMARK_DEBUGGING_REPORT.md`.
- Configuration now has Key size (20–200, default 32) and Value size with full validation for all fields. Fixed `countWrites`: ratio 0 is read-only (0 writes), ratio 1 is write-only, mixed ratios distribute writes deterministically across request indices.
- Engine now uses a bounded worker pool (`min(concurrentClients, totalRequests)`) with lazy task generation, real `PUT /kv/{key}` writes and linearizable `GET /kv/{key}?consistent=true` reads through the leader. Keys are isolated as `bk_<runId>_<slot>` padded to exact key size; read keys are seeded with real PUTs before measurement (seeding excluded from metrics and reported separately).
- Added 10 s per-request timeout, `AbortController` cancellation of in-flight requests, duplicate-start guard, and leader rediscovery via `/status` across configured nodes on timeout/network/502/503/504. In-flight failed writes are not retried.
- Added lifecycle states `running/completed/cancelled/duration-exceeded` plus dashboard `failed`, live progress snapshots/charts, accurate `completed = successful + failed`, `attempted = completed + cancelled`, `unattempted = planned - attempted`, min/max/P50/P95/P99 latency, success/error rates, timeout count and success-only/completed throughput. Unavailable metrics render `—` / explicit no-data messages instead of zero.
- Replication delay now requires matched non-heartbeat leader `APPEND_ENTRIES_SENT` → follower `FOLLOWER_LOG_SYNCED` events (term, leader, peer, prevLogIndex, entry count/log index), discards negative skew and supports the run window. Throughput chart buckets successful completions by timestamp with auto-scaled bucket width.
- Added dependency-free regression suite `frontend/scripts/benchmark-regression.mjs` and `npm run test:benchmark` (13 tests). Updated README, TASKS and added `docs/BENCHMARK_DEBUGGING_REPORT.md`.

### Checks run (actual results)

- `cd frontend && npm run typecheck`: passed. `npm run lint`: passed (0 errors/warnings).
- `cd frontend && npm run test:benchmark`: 13 passed, 0 failed.
- `cd frontend && npm run build`: passed; `/benchmark` and all existing routes generated.
- `cd backend && mvn -B test`: final clean run passed — 161 tests run, 0 failures, 0 errors, 0 skipped (2m07s). Earlier runs under heavy machine load hit transient timing failures in the pre-existing `ClusterIntegrationTest` (no-op commit wait, quorum-loss assertion, snapshot-journal/restart waits); the failing snapshot test passed in isolation (1/1, 11.16 s) and the full suite passed once the local cluster and dev server were stopped. Backend/Raft code was not modified by the benchmark changes.
- Live browser checks on the 3-node cluster: 100 mixed requests (100/100 success, 11.86 ops/s), 1,000 mixed requests (1000/1000, 35.27 ops/s, live charts), 60 read-only (60/60, 43.13 ops/s, 60 seeds), reset + 10 write-only (10/10), then 60 read-only (60/60); invalid total 0 disabled Start with validation alert; Stop during 300 write-only requests produced Cancelled (239 successful, 8 cancelled in flight, 53 unattempted, 0 failed) and a rerun after Reset succeeded.
- Leader failure live test: controlled kill of leader node 3 after a +12-commit burst during 1,000 write-only requests; node 2 became leader at term 96; run completed with 959 successful, 41 failed, 0 timeouts, 95.9% success, 12.95 successful ops/s and visible throughput dip/recovery. Node 3 was restarted; all 3 nodes converged (leader node 3, term 126, commit 2618). Protected pre-existing keys `protected_benchmark_key=keep-me-unchanged-123` and `bench_par_probe=hello` survived.
- Temporary transient `/status` polling errors appeared in the browser console only while nodes were down/unreachable (and two isolated status polls during the first 1,000-request run, with all benchmark requests successful).
- Noted existing Raft behavior: under this machine's load, elections can split for several terms during leader failure/restart; Raft was not modified and the benchmark reports failures during the outage then succeeds after the new leader is elected. Gateway's 240 requests/10 s limit remains a deployment constraint.

## 2026-12-30 - Feature 4: Workload Simulator (E-commerce, Cache, Sessions)

### What was built

- Added workload controllers using the existing Raft consensus APIs:
  - `EcommerceController` (`/ecommerce`): products, stock updates, availability and atomic single-command purchases with leader-side locking.
  - `CacheController` (`/cache`): insert/read/update/delete with JSON `{value, expiresAt}` and lazy application-level expiration via replicated DELETE.
  - `SessionController` (`/sessions`): create/retrieve/update/delete plus explicit expire, default 30-minute TTL, lazy TTL removal via replicated DELETE.
- Shared `com.raftdb.workload` support: `ReplicatedStore` (ReadIndex reads and `RaftNode.propose` writes), `WorkloadControllerSupport`, `WorkloadForwarder` (whole-request forwarding to the leader via JDK `HttpClient`, preserving error bodies) and `WorkloadErrorResponse`.
- New `/workloads` frontend page with workload profile selection (Banking, E-commerce, Distributed Cache, User Sessions), operation count and concurrent client inputs, Start/Pause/Resume/Stop/Reset controls, live operation logs, success/failure counters, duration, throughput summary and per-second throughput chart.
- Existing `/banking` page and Stage 5A behavior preserved; bank transfer remains two non-atomic replicated writes.
- Full implementation and test report: `docs/FEATURE4_WORKLOAD_SIMULATOR_REPORT.md`.

### Checks run (actual results)

- `cd backend && mvn -B clean test`: BUILD SUCCESS, Tests run: 161, Failures: 0, Errors: 0, Skipped: 0 (includes 6 new `WorkloadControllersTest` tests). One earlier full run hit two timing-sensitive pre-existing `ClusterIntegrationTest` failures; immediate rerun passed all 161.
- Frontend: `npm run typecheck`, `npm run lint` and `npm run build` all passed (static routes include `/workloads`).
- Live 3-node test passed: 20 concurrent e-commerce purchases on stock 10 gave 10 OK / 10 rejected / final stock 0; cache and session CRUD/expiry via follower forwarding passed; lazy expiry verified removed via consistent `/kv` read; bank regression passed; killing the leader during 6 concurrent purchase loops produced 211 OK / 3 failures, new leader had exactly 211 committed purchases and state, restarted node converged at commitIndex 251 across all 3 nodes. Live processes/artifacts cleaned up.

## 2026-12-26 - Follow-up: Snapshots and Log Compaction Review

### What changed

- `RaftNode.start()`: no longer fails when the saved `commitIndex` is behind the snapshot index. This can happen when a node stops during `InstallSnapshot` after `snapshot.json` is saved but before metadata is saved. Startup logs a warning, uses the snapshot index as the commit index (the snapshot holds committed state), restores from the snapshot and saves the corrected metadata. A saved commit index beyond the last log index still fails.
- `handleInstallSnapshot`: saves metadata with the new commit index before it rebuilds the state machine, so a stop at any point leaves data that startup can restore.
- `installSnapshotToPeer`: changes `matchIndex`/`nextIndex` only when the snapshot index is higher than the peer's current match. A late duplicate reply can no longer move `nextIndex` back.
- `RaftNodeTest.leaderSendsSnapshotToPeerBehindCompactedLog`: election timeout 800 -> 2000 ms, so a pause in the test JVM cannot add an election and extra no-op entries.
- New test `restartRecoversWhenAnInstalledSnapshotIsAheadOfSavedMetadata` in `RaftNodeTest` (39 -> 40 tests): a node with `snapshot.json` at index 10, old log entries 1..2 and metadata commit 2 restarts with commit 10, an empty log and the snapshot state.

### Edge cases checked

- Stop after saving a local snapshot but before trimming the log: the `RaftLog` constructor drops entries at or below the snapshot index and checks the term at that index (`RaftLogTest`).
- Stop during `InstallSnapshot`: startup recovers both before and after the log reset (new test).
- Stale snapshot from an old leader: ignored when its index is at or below `max(snapshotIndex, commitIndex)`, so committed state never rolls back.
- Older-term snapshot: rejected with the current term; the leader steps down.
- Follower behind the leader's compacted log: the leader sends a snapshot when `nextIndex <= snapshotIndex`; `conflictHint` jumps to `snapshotIndex + 1` when the leader asks below the follower's snapshot. Covered by `RaftNodeTest` and `ClusterIntegrationTest`.
- Snapshot install keeps later entries only when the term at the snapshot index matches; conflicting entries are dropped.
- Test timing: the new cluster snapshot test passed 3 runs in a row (18.9 s, 17.1 s, 20.7 s). The snapshot unit tests use synchronous single-node writes or direct handler calls, so there is no timing race.

### Checks run (actual results)

- `cd backend && mvn -B -Dtest='RaftNodeTest,RaftLogTest,SnapshotStoreTest,StateMachineTest,LogStoreTest,KvControllerTest,RaftRpcControllerTest,PeerClientTest,StatusControllerTest' test`: BUILD SUCCESS, Tests run: 114, Failures: 0, Errors: 0, Skipped: 0.
- `mvn -B -Dtest='ClusterIntegrationTest#snapshotsTrimLogsAndRestartedNodesRestoreFromThem' test` 3 times: pass each time (1 test, 0 failures). The other two cluster tests were not rerun; the change does not touch their paths.

## 2026-12-26 - Follow-up: Snapshots and Log Compaction

### What was built

- New storage and RPC types:
  - `Snapshot(lastIncludedIndex, lastIncludedTerm, state)`: state machine copy at one log position.
  - `SnapshotStore`: reads and writes `snapshot.json` through the temp-file atomic move; `load()` returns null when no snapshot exists.
  - `InstallSnapshotRequest` / `InstallSnapshotResponse` and `POST /raft/install-snapshot` (plus `PeerClient.installSnapshot`).
- `RaftLog` now has a snapshot base (`snapshotIndex`, `snapshotTerm`, default 0/0 so old logs still load):
  - `lastIndex`, `lastTerm`, `termAt`, `matches`, `get`, `append` account for the snapshot index. `termAt(snapshotIndex)` returns the snapshot term; indexes below the snapshot throw.
  - `compact(index)` trims entries up to the snapshot index and rewrites `log.jsonl`.
  - `resetFromSnapshot(index, term)` keeps later entries only when our entry at that index has the same term; otherwise it drops the whole log.
  - The constructor drops loaded entries at or below the snapshot index (left over if a node stopped between saving the snapshot and trimming the log) and checks continuity after the snapshot.
  - `LogStore` accepts logs whose first entry is above index 1, while still rejecting gaps.
- `RaftNode`:
  - After `snapshot-interval` applied entries (`node.raft.snapshot-interval`, default 100), `commitAndApply` calls `maybeTakeSnapshot`: save `snapshot.json` first, then `raftLog.compact(index)`, then update `state.snapshotIndex`. If a node stops in between, startup drops the extra log entries.
  - Startup loads `snapshot.json` and `log.jsonl` on top of it, restores the snapshot state with `StateMachine.restore`, then replays committed entries after the snapshot index. A stale `state.json` no longer matters. Startup fails when the log base does not match the snapshot. (The review entry above changed startup so a saved `commitIndex` behind the snapshot index is moved up to the snapshot index instead of failing.)
  - `sendHeartbeats` sends `InstallSnapshot` instead of `AppendEntries` when a peer's `nextIndex` is at or below the snapshot index. A successful reply sets the peer's `matchIndex` to the snapshot index and `nextIndex` to index + 1.
  - `handleInstallSnapshot` rejects older terms, follows the same leader/term rules as `AppendEntries`, ignores snapshots at or below what the follower already has (so committed state is never rolled back), saves `snapshot.json`, resets the log base, replaces the state machine, sets `commitIndex` to the snapshot index and saves metadata.
  - `conflictHint` jumps to `snapshotIndex + 1` when a leader asks for a log position below the follower's snapshot.
- `GET /status` now includes `snapshotIndex`. README updated (features, settings, API, data files, tests, limits, layout).

### Tests added and changed

- New `SnapshotStoreTest` (7 tests): missing file, save/load, overwrite, sorted read-only state, bad values, broken JSON, no temp files left.
- `RaftLogTest` 9 -> 14: compaction trims but keeps the snapshot position, constructor cleanup and base checks, merge skips snapshot-covered entries, `resetFromSnapshot` keeps or drops the suffix, stale snapshot ignored.
- `LogStoreTest` 14 -> 18: rewrite/load with a start index above 1, gaps above 1 rejected, truncate after compaction.
- `StateMachineTest` 9 -> 10: `restore` starts from snapshot state and applies later entries.
- `RaftRpcControllerTest` 8 -> 10 and `PeerClientTest` 6 -> 7: `install-snapshot` endpoint and client.
- `RaftNodeTest` 35 -> 39: single node writes a snapshot and trims the log at the interval and keeps writing after it; restart restores snapshot plus log entries and ignores a stale state file; follower installs a snapshot, commits later entries, ignores a stale snapshot and rejects an older term; leader sends a snapshot to a peer behind the trimmed log.
- `ClusterIntegrationTest` 2 -> 3: 3 nodes with `snapshot-interval=3` snapshot at 6, trim their logs, a stopped follower catches up through the leader's snapshot at 9, and restarting it twice restores its snapshot and log. Also checks `snapshotIndex` in `/status` (StatusControllerTest).
- First full run found 2 test errors (not product errors): `RaftLogTest` expected term 3 instead of snapshot term 1 at the snapshot index, and the leader snapshot test read `snapshotIndex` before the snapshot was written (the write future completes during apply, before the snapshot write under the same lock); fixed with the right expected term and a wait. After the fix: `RaftLogTest` 14 and `RaftNodeTest` 39 pass.

### Checks run (actual results)

- Full suite `cd backend && mvn -B test`: BUILD SUCCESS, Tests run: 139, Failures: 0, Errors: 0, Skipped: 0 (`ClusterIntegrationTest` 3 tests in 26.11 s, `RaftNodeTest` 39 in 27.38 s, `RaftLogTest` 14 in 0.195 s).
- Live 3-node check: 3 nodes started with the manual start commands plus `--node.raft.snapshot-interval=3` (default timings):
  1. Fresh start: node 1 LEADER term 10, nodes 2 and 3 FOLLOWER term 10; all commit 2, snapshot 0 (one extra no-op from an election during the slow startup on this machine).
  2. PUT `k1=v1` via follower 8082 -> HTTP 200; PUT `k2`..`k5` via leader 8081 -> HTTP 200 each. All 3 nodes reached commit 7, snapshot 6, lastLog 7; each node log shows snapshots at index 3 and index 6. `snapshot.json` on node 1 held `lastIncludedIndex: 6`, `lastIncludedTerm: 10` and `k1`..`k4`; each `log.jsonl` had 1 line (entry 7 = `k5`).
  3. Stopped node 3 (port 8083). PUT `k6`..`k8` via leader -> HTTP 200 each. Nodes 1 and 2 reached commit 10, snapshot 9, lastLog 10; both wrote snapshot at index 9.
  4. Restarted node 3: log line `Node 3 started as FOLLOWER: term=10, votedFor=1, logEntries=1, commitIndex=7, snapshotIndex=6, replayed=1` (snapshot 6 plus log entry 7), then `Node 3 installed snapshot at index 9 (term 10) from node 1 (0 log entries kept)`. Local GET `k8` -> HTTP 200 `{"key":"k8","value":"v8"}`; consistent GET `k1` -> HTTP 200 `{"key":"k1","value":"v1"}`.
  5. Stopped node 3 again (snapshot 9, commit 11) and restarted it: log line `Node 3 started as FOLLOWER: term=15, votedFor=1, logEntries=2, commitIndex=11, snapshotIndex=9, replayed=2`. Local GET `k5` -> HTTP 200 `{"key":"k5","value":"v5"}`; GET `never-written` -> HTTP 404 `{"key":"never-written","error":"Key not found"}`. It then won an election and wrote snapshot 12 (status showed LEADER, commit 12, snapshot 12, lastLog 12).
  6. All nodes stopped; `data/` and `logs/` removed.
- First live run note: the machine was very slow at that moment (Spring Boot start 26-28 s) and pauses longer than the 800 ms check-quorum window caused extra elections (terms up to 18, commit index went 9 -> 12 -> 15 through no-op entries). The script's exact-index checks timed out, but the snapshot install and all data reads were correct. The second run above is the recorded result.

### Notes

- `state.json` is still saved on every apply, but it is only a cache: startup always rebuilds from `snapshot.json` plus the log entries after it.
- A snapshot is one JSON object inside one RPC call. The default 300 ms `rpc-timeout-ms` is fine for small states; a large state needs a larger value.
- Next possible follow-ups (not started): pre-vote before elections.

## 2026-12-26 - Follow-up: Linearizable Reads (ReadIndex) Review

### What changed

- `RaftNode`:
  - Removed the `appliedIndex` field and its check. Apply runs under the same lock as the commit index change, so `commitIndex` is always applied when a read completes. The `readIndex()` comment and `completeReadyReads()` comment now state this rule.
  - Removed redundant `peerAckRound` bookkeeping. A leader clears the map when it takes leadership (and resets the round counter to 0); the 0-fill loop and the clear on step-down were not needed. `getOrDefault(..., 0)` handles peers without a reply, and a read round is always 1 or more. Clearing only at leadership start also prevents an old ack from confirming a new read.
  - Removed the unreachable `leaderNoopIndex == 0` check in `completeReadyReads()`. While this node is leader, the no-op index is always 1 or more.
  - `stop()` now fails waiting reads at once with `NotLeaderException(-1)`. Before, shutdown cancelled the read timeout task, so a read that was waiting would never finish.
- `ReadTimeoutException`: removed the unused `timeoutMs` field and accessor. The message still gives the timeout value.
- Tests (`RaftNodeTest`, 34 -> 35):
  - Repeats found a test setup error: `readIndexIsNotAnsweredWithoutMajorityAndFailsWhenLeaderStepsDown` with a 1500 ms election timeout and the helper's 1200 ms write timeout hit the read timeout first (run 1 failed with `ReadTimeoutException` at 1200 ms, not `NotLeaderException`). The test is back to an 800 ms election timeout, which is below 1200 ms, so check-quorum steps the leader down first. Its comment says this.
  - `readIndexWaitsForNoopToCommitBeforeItAnswers` now uses a 1500 ms election timeout, so a pause in the test JVM cannot make a healthy leader step down.
  - New test `readIndexFailsWithTimeoutWhenMajorityDoesNotConfirmInTime`: election timeout 1500 ms, write timeout 500 ms, peers stopped; the read stays open 200 ms, then fails with `ReadTimeoutException` while the node is still leader. This covers the timeout path that no test touched before.
  - `buildNode` has a second form that takes `writeTimeoutMs`; the old form passes 1200 ms.

### Edge cases checked (no change needed)

- Round freshness: a request carries round R only if `sendHeartbeats` read `heartbeatRound` after the read set it, so a round counted for a read was always sent after the read arrived. A late reply from an older round cannot lower the stored round (`round > current` check).
- Step-down: both paths (higher term in a reply, check-quorum) call `becomeFollower`, which fails all waiting reads with `NotLeaderException(-1)`. A new leadership clears rounds and acks and starts with an empty pending list, so an old read can never complete in a new term.
- One-node cluster: the leader is its own majority, so a read completes at once once its no-op is committed. No heartbeat is needed.
- Follower forwarding: no known leader, known leader equal to self, leader not in `node.peers`, connection failure or a 5xx from the leader all give HTTP 503. A leader 404 is passed back with the same JSON body. Stale `leaderId` on a follower at worst gives 503 after one failed or rejected forward; it cannot loop back, because a node only follows a leader of its current term.
- Timeout vs. step-down: with the default settings (write timeout 3000 ms, election timeout 800 ms), check-quorum steps the leader down first, and the live check returned 503 through the NotLeader path. With a write timeout below the election timeout, the read returns 503 through the ReadTimeout path instead.

### Checks run (actual results)

- Repeat runs after the fixes:
  - `mvn -B -q -Dtest='RaftNodeTest#readIndex*' test` (4 tests): 8 runs, 8 passes, 0 failures. (Run 1 before the test fix failed with the timeout error described above.)
  - `mvn -B -q -Dtest=KvControllerTest test` (6 tests): 8 runs, 8 passes.
  - `mvn -B -q -Dtest=ClusterIntegrationTest test` (2 tests): 3 runs, 3 passes.
- Full suite `cd backend && mvn -B test`: BUILD SUCCESS, Tests run: 114, Failures: 0, Errors: 0, Skipped: 0 (`RaftNodeTest` 35 in 26.33 s, `ClusterIntegrationTest` 2 in 16.62 s, `KvControllerTest` 6 in 0.61 s).
- The live 3-node check from the previous entry was not repeated: the default settings and the request behaviour did not change. Only cleanup on stop and internal bookkeeping changed.

## 2026-12-26 - Follow-up: Linearizable Reads (ReadIndex)

### What was built

- `RaftNode.readIndex()` returns a future with the read index (Raft dissertation section 6.4):
  - Not the leader: throws `NotLeaderException` at once.
  - The leader starts a new heartbeat round (`heartbeatRound`). Each heartbeat request carries its round number; any reply from a peer in the current term records that round in `peerAckRound`.
  - The read completes when the leader plus one peer (2 of 3; the leader alone in a one-node cluster) answered the round, the no-op entry of the current term is committed, and `appliedIndex` is at least the commit index. The future returns the current commit index.
  - Apply already runs under the RaftNode lock with commit; `appliedIndex` is tracked to state the "wait for applied index" rule explicitly.
  - Step-down (check-quorum or a higher term) fails waiting reads with `NotLeaderException`. No majority within `write-timeout-ms` fails the read with the new `ReadTimeoutException`.
- `KvController`: `GET /kv/{key}?consistent=true` does a ReadIndex read; plain `GET` keeps the local read. A follower forwards the consistent read to the known leader through `KvClient.get`. A leader 404 is passed back with its body. No leader, failed forwarding or a read timeout gives HTTP 503.
- README updated: features, REST API, settings table (`write-timeout-ms` also covers the consistent read wait), tests, limits.

### Tests added

- `RaftNodeTest` (31 -> 34):
  - `readIndexOnFollowerThrowsNotLeaderException`.
  - `readIndexWaitsForNoopToCommitBeforeItAnswers`: peers reject AppendEntries; the read stays open 300 ms with commitIndex 0; after the peers accept, the read returns 1 and the no-op commits.
  - `readIndexIsNotAnsweredWithoutMajorityAndFailsWhenLeaderStepsDown`: peers stopped after the no-op commit; the read stays open 300 ms; check-quorum steps the leader down; the read fails with `NotLeaderException(-1)`.
- `KvControllerTest` (4 -> 6):
  - `singleNodeLeaderServesConsistentRead`: 404, PUT, consistent 200, DELETE, consistent 404.
  - `followerForwardsConsistentReadToLeader`: fake leader records `GET /kv/name?consistent=true` and `GET /kv/missing?consistent=true`; the 404 body is passed through.
  - `followerWithoutKnownLeaderReturns503` also checks a consistent read.
- `ClusterIntegrationTest`: after PUT via a follower, a consistent GET through the third node returns `raft`; after DELETE, a consistent GET returns 404.

### Checks run (actual results)

- `mvn -B -Dtest=RaftNodeTest,KvControllerTest,ClusterIntegrationTest test`: Tests run: 42, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS (`RaftNodeTest` 34 in 22.86 s, `KvControllerTest` 6 in 0.61 s, `ClusterIntegrationTest` 2 in 25.52 s).
- Full suite `cd backend && mvn -B test`: BUILD SUCCESS, Tests run: 113, Failures: 0, Errors: 0, Skipped: 0 (`ClusterIntegrationTest` 16.43 s, `RaftNodeTest` 23.74 s).
- Live 3-node check with `scripts/start-cluster.sh` (jar rebuilt with the new code):
  1. Fresh start: node 1 LEADER term 9, nodes 2 and 3 FOLLOWER term 9.
  2. PUT `a=1` via follower 8082 -> HTTP 200 `{"index":3,"term":9}`; consistent GET via follower 8083 right after -> HTTP 200 `{"key":"a","value":"1"}`; plain GET via 8083 also returned the value in this run (plain reads are local and may be old).
  3. Killed nodes 2 and 3 (ports 8082, 8083), kept node 1. Consistent GET on 8081 -> HTTP 503 `{"leaderId":-1,"error":"This node is not the leader and no leader is known yet"}` after 203 ms (it waited for the check-quorum step-down); node 1 was then FOLLOWER. Plain GET on 8081 still returned HTTP 200 `{"key":"a","value":"1"}` from local state.
  4. `start-cluster.sh` restarted nodes 2 and 3 and skipped node 1 (it was still running). Node 2 became LEADER at term 38, nodes 1 and 3 FOLLOWER. PUT `b=2` via follower 8081 -> HTTP 200 `{"index":5,"term":38}`; consistent GET `b` via follower 8083 and via leader 8082 -> HTTP 200 `{"key":"b","value":"2"}` each.
  5. `stop-cluster.sh` stopped all 3 nodes; `data/` and `logs/` removed afterwards.

### Notes

- The 203 ms wait before the 503 is the rest of the 800 ms check-quorum window after the last peer contact. The read was never answered without a majority.
- Default `GET` still reads local state, as before. Only `?consistent=true` does a ReadIndex read.
- Next possible follow-ups (not started): snapshots and log compaction, pre-vote before elections.

## 2026-12-26 - Phase 10 Review Follow-up

### What changed

- `ClusterIntegrationTest`:
  - Port choice: three `ServerSocket(0)` sockets are kept open together while their ports are read, so the three ports are always distinct. Replaced the old helper that opened and closed one socket per node.
  - Removed the custom `FailedResponse` class (about 45 lines that implemented every `HttpResponse` method). HTTP helpers now return a small `Reply(status, body)` record; status 0 means no reply. Removed the unused `freePortNotUsedYet` helper name and the unused branch in `waitForSingleLeader`.
  - Timings raised from heartbeat 80 ms, election timeout 400-600 ms, rpc timeout 300 ms, write timeout 3000 ms to heartbeat 100 ms, election timeout 1000-1500 ms, rpc timeout 500 ms, write timeout 5000 ms. The election timeout is also the leader majority-contact window, so the old 600 ms window could make a healthy leader step down during a pause in the test JVM and add an extra no-op entry. That likely caused one failure in a run before the change; the failing report was not kept.
- `scripts/start-cluster.sh`: the `java` check now runs before the jar build, so a missing Java gives a clear error before Maven runs. No other script change.
- `README.md`:
  - Quick start now reads `name` from port 8081 (the node it wrote to) after a 1 s wait. An immediate GET on a follower can be old because reads use the local state machine.
  - Data section now says `meta.properties` and `state.json` use the temp-file move, while new log lines are appended and forced to disk (the old text said all three files use the temp-file move).
  - Replaced the machine-specific Node PATH example with a generic one.
  - "Raft tests can inspect this example status reply" -> "Example `GET /status` reply from a leader".
  - Checked every README command against the scripts: jar path, ports, `--node.data-dir`, log/pid folder names, script folder, `mvn` and `npm` commands all match.

### Checks run (actual results)

- `bash -n scripts/start-cluster.sh` and `bash -n scripts/stop-cluster.sh`: exit 0.
- `mvn -B -Dtest=ClusterIntegrationTest test`: Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, BUILD SUCCESS.
  - Repeated the class 5 times with the new timings: 5 passes, 0 failures (each run with `mvn -B -q`; exit 0).
  - One run before the timing change failed (report not kept); the next 4 runs before the change passed.
- README quick start, run exactly as written from the project root: build command exit 0; `start-cluster.sh` brought up 3 nodes (node 3 LEADER term 21, nodes 1 and 2 FOLLOWER term 21); `GET /status` on 8081 answered; `PUT /kv/name {"value":"raft"}` on 8081 -> HTTP 200 `{"index":3,"term":21}`; after `sleep 1`, `GET /kv/name` on 8081 -> HTTP 200 `{"key":"name","value":"raft"}`; `DELETE /kv/name` on 8083 -> HTTP 200 `{"index":4,"term":21}`; `stop-cluster.sh` stopped all 3 and ports 8081-8083 closed. Temporary `data/` and `logs/` removed afterwards.
- Full suite `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 108, Failures: 0, Errors: 0, Skipped: 0. `ClusterIntegrationTest` time in the full suite: 12.29 s.

### Notes

- No backend main code changed. The test class is shorter and the port selection is now correct by construction.
- The 1000-1500 ms election timeout in the integration test gives more room against pauses than the old 400-600 ms. The failover test still runs in a few seconds.

## 2026-12-26 - Phase 10: Final Tests and Docs

### What was implemented

- Integration tests: new `backend/src/test/java/com/raftdb/integration/ClusterIntegrationTest.java` with 2 tests. Each test starts 3 full Spring Boot nodes on random free ports with their own `@TempDir` data folders. Command-line arguments set `server.port`, `node.id`, `node.port`, `node.peers`, `node.data-dir`, heartbeat 80 ms, election timeout 400-600 ms, rpc timeout 300 ms, write timeout 3000 ms, and `logging.level.root=WARN`. Helpers: `startNode`/`stopNode` (close the Spring context), `waitForSingleLeader`, HTTP GET/PUT/DELETE with `java.net.http.HttpClient`, and `/status` parsing with Jackson.
  - `threeNodesElectOneLeaderAndCommitAWrite`: waits for exactly one leader, checks the other 2 nodes are followers of the same term with the same `leaderId`, waits for the no-op entry to commit at index 1, sends `PUT /kv/name {"value":"raft"}` to a follower (forwarded), checks the reply is index 2 at the leader term, waits until all 3 nodes serve `name=raft` with `lastLogIndex=2`, `commitIndex=2`, sends DELETE at index 3 and waits until all 3 nodes return 404 for the key.
  - `leaderFailoverKeepsCommittedDataAndOldLeaderCatchesUp`: commits `k1=one` and `k2=two` on all 3 nodes (log 3/3), closes the leader context, waits for one of the remaining 2 nodes to become leader at a higher term, checks the other live node follows it, writes `k3=three` to the new leader and `k1=one-updated` through the follower (HTTP 200, consecutive indexes), checks both live nodes have all values with the same last and commit index, restarts the old leader from the same data folder, and waits until it is a follower of the new leader with the same `lastLogIndex` and `commitIndex`. All 3 nodes must then serve `k1=one-updated`, `k2=two`, `k3=three` and report the same log and commit index.
- Scripts:
  - `scripts/start-cluster.sh`: run from any folder; builds `backend/target/raftdb-0.1.0.jar` with Maven when it is missing; skips a node whose port already answers `/status`; starts nodes 1-3 on ports 8081-8083 with `--node.id`, `--node.port`, `--node.peers`, `--node.data-dir=data/node-<id>`; writes `logs/node-<id>.log` and `logs/node-<id>.pid`; waits up to 60 s for all 3 `/status` endpoints; prints role and term for each node.
  - `scripts/stop-cluster.sh`: reads `logs/node-<id>.pid`, kills each running pid, removes the pid files, waits up to 15 s for the ports to stop answering, and warns if a port still answers. Data and logs are kept.
  - Both files are executable (`chmod +x`).
- `README.md`: overview, feature list, requirements, quick start, manual start commands, settings table, REST API table and example `/status` reply, test description, dashboard commands, project layout, data/restart behavior, and current limits.
- `.gitignore`: added `logs/` for runtime log and pid files (data/, target/, node_modules/, dist/ were already listed).
- No backend main code changed in this phase.

### Checks run (actual results)

- `mvn -B -Dtest=ClusterIntegrationTest test`: BUILD SUCCESS. Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 15.54 s. (Two compile errors in the new test were fixed first: `SSLSession` is in `javax.net.ssl`, and `startNode`/`stopNode` needed `throws InterruptedException`.)
- Live script check (default ports 8081-8083, fresh `data/` and `logs/` folders):
  - `bash scripts/start-cluster.sh`: started node 1 (pid 1315), node 2 (pid 1318), node 3 (pid 1321). Output: "All 3 nodes are up." `node 1 (port 8081): role=LEADER term=5`, `node 2 (port 8082): role=FOLLOWER term=5`, `node 3 (port 8083): role=FOLLOWER term=5`. Created `logs/node-<id>.log`, `logs/node-<id>.pid` and `data/node-1..3`.
  - `PUT /kv/city {"value":"Pune"}` to follower port 8082 -> HTTP 200 `{"index":2,"term":5}`. `GET /kv/city` on port 8083 -> HTTP 200 `{"key":"city","value":"Pune"}`; on port 8081 -> HTTP 200 `{"key":"city","value":"Pune"}`. (Index 2 because the leader no-op is index 1.)
  - `bash scripts/stop-cluster.sh`: stopped nodes 1, 2 and 3; printed "Cluster stopped. Data and logs were kept." Ports 8081, 8082 and 8083 then gave no reply. A second run of the stop script printed "No running cluster nodes were found."
  - The temporary `data/` and `logs/` folders from this check were removed afterwards.
- Full suite `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 108, Failures: 0, Errors: 0, Skipped: 0.
  - `NodePropertiesBindingTest`: 2, `NodePropertiesTest`: 6, `ClusterIntegrationTest`: 2, `KvControllerTest`: 4, `RaftLogTest`: 9, `RaftNodeTest`: 31, `StateMachineTest`: 9, `PeerClientTest`: 6, `RaftRpcControllerTest`: 8, `StatusControllerTest`: 2, `LogStoreTest`: 14, `MetadataStoreTest`: 7, `StateMachineStoreTest`: 8.
  - Time in the full suite: `ClusterIntegrationTest` 14.30 s, `RaftNodeTest` 19.68 s, `NodePropertiesBindingTest` 6.83 s, all other classes under 5 s each.

### Notes

- The integration tests pick free ports with `ServerSocket(0)` before starting, so they do not conflict with a cluster started by the scripts on 8081-8083.
- `ClusterIntegrationTest` takes about 15 s because it starts 3 Spring Boot nodes and restarts one. It ran in both the single-class run and the full suite with no failures.
- The scripts need `java` on PATH and `curl`. The start script uses Maven only when the jar is missing.
- All planned phases (0-10) are now complete.

### Next task

No planned tasks remain. Possible follow-ups (not started): linearizable reads (ReadIndex), snapshots and log compaction, pre-vote before elections.

## 2026-12-26 - Phase 9: React Dashboard

### What was implemented

- Node.js install (P9-0): node and npm were not on PATH. I downloaded the official Node.js v26.15.1 LTS `win-x64` zip from nodejs.org and unpacked it to `C:\Users\91888\tools\node`. It is not added to PATH; commands used `PATH="/c/Users/91888/tools/node:$PATH"`. `node --version` -> v26.15.1, `npm --version` -> 11.21.3.
- Frontend in `frontend/`: Vite 8.4.6, React 19.3.1, TypeScript 7.1.2, Tailwind CSS 4.3.5 with `@tailwindcss/vite`, `@vitejs/plugin-react` 6.4.0.
  - `src/api.ts`: the three nodes (1 at `http://localhost:8081`, 2 at `http://localhost:8082`, 3 at `http://localhost:8083`). `fetchAllNodes()` calls `GET /status` on all three in parallel with a 900 ms timeout. A timeout or connection error gives `status: null` with a message. `kvRequest()` sends PUT/GET/DELETE with an 8000 ms timeout and returns the HTTP status and JSON body.
  - `src/App.tsx`: polls every 1000 ms. Header shows the last refresh time. Summary line shows the leader, its term and how many nodes are reachable. No data is made up.
  - `src/components/NodeCard.tsx`: role badge (LEADER, FOLLOWER, CANDIDATE, Unreachable, or Checking before the first reply), term, leader, log length, commit index, voted for, uptime, and a heartbeat dot with age ("Last heartbeat: N ms ago"). The dot is green under 1 s, amber under 3 s, red after that; "No heartbeat yet" when the time is 0. An unreachable node shows only its error text.
  - `src/components/PeerTable.tsx`: reads the leader's `peers` list from `GET /status`. Shows the other nodes with address, role (from that node's own status, or UNREACHABLE), match index, next index and lag (leader log length minus match index, shown as "0 (in sync)" when equal). Shows a message when no node reports LEADER.
  - `src/components/KeyValuePanel.tsx`: node selector (defaults to the leader when one is known; each option shows its role or "unreachable"), key and value inputs, PUT / GET / DELETE buttons, and a result box with the HTTP status and JSON body. A blank key is rejected in the page before any request.
  - `vite.config.ts`: dev and preview servers bind to `127.0.0.1` (ports 5173 and 4173).
- No backend change was needed. `WebConfig` already allows CORS from `http://localhost:*` and `http://127.0.0.1:*`.

### Checks run (actual results)

- `npm install --no-audit --no-fund`: added 41 packages, exit 0.
- `npm run build` (`tsc --noEmit && vite build`): exit 0. Output: `dist/index.html` 0.40 kB, `dist/assets/index-CIxXHJtU.css` 15.61 kB, `dist/assets/index-BNSrC_Ei.js` 229.92 kB (gzip 71.80 kB), built in 325 ms.
- Live run with the built dashboard:
  - Started 3 backend nodes from `backend/target/raftdb-0.1.0.jar` on 8081, 8082, 8083 and `npm run preview` on `http://127.0.0.1:4173`. All 4 endpoints answered after 5 s.
  - First screenshot of the dashboard in the Browser panel: summary "One leader: node 3 at term 6. 3 of 3 nodes reachable." Node cards: node 1 FOLLOWER, node 2 FOLLOWER, node 3 LEADER; all term 6, leader node 3, log length 2, commit index 2, heartbeat 68-88 ms ago with a green dot. Peer match index table: Node 1 and Node 2, both FOLLOWER, match index 2, next index 3, lag "0 (in sync)". The page polled `GET /status` on all three nodes every second; the network log showed HTTP 200 for each poll and the console had no errors at that point.
  - Key-value panel PUT: selector defaulted to Node 3 (LEADER). Entered key `name`, value `raft` and clicked PUT. Result: "PUT /kv/name via node 3", HTTP 200, `{"index": 3, "term": 6}`. The cards and table then showed log length 3, commit index 3, match index 3, next index 4.
  - Key-value panel GET via follower: selected Node 1 (FOLLOWER) and clicked GET. Result: "GET /kv/name via node 1", HTTP 200, `{"key":"name","value":"raft"}`.
  - Key-value panel DELETE via follower: with Node 1 selected, clicked DELETE. Result: "DELETE /kv/name via node 1", HTTP 200, `{"index": 4, "term": 6}` (the follower forwarded the write to the leader).
  - GET after DELETE via Node 1: HTTP 404 `{"error":"Key not found","key":"name"}`. The browser console showed one error line for this 404 response, which is expected.
  - Backend files after these actions: all 3 nodes had `lastLogIndex=4`, `commitIndex=4`, 4 log lines and `state.json` `{ }`. Node 3 `log.jsonl`: index 1 NOOP term 4, index 2 NOOP term 6, index 3 PUT name=raft term 6, index 4 DELETE name term 6. `GET http://localhost:8081/kv/name` -> HTTP 404.
  - The 3 nodes and the preview server are still running, and the dashboard tab is open in the Browser panel. The `data/` folder is kept while the nodes run.

### Notes

- Node.js lives in the user profile folder `C:\Users\91888\tools\node` and is not on PATH. In a new Git Bash terminal, run `export PATH="/c/Users/91888/tools/node:$PATH"` before `npm install`, `npm run dev` or `npm run build`.
- Two NOOP entries (index 1 at term 4, index 2 at term 6) appeared during startup because the cluster held two elections. This is expected with the no-op on every election.
- The browser calls each node directly. CORS in `WebConfig` covers any localhost port, so the Vite dev server on 5173 and the preview server on 4173 both work.
- GET reads the selected node's local state machine. A read on a follower right after a write can be briefly old; the UI refreshes status every second.

### Next task

Phase 10: final tests and docs. P10-1 and P10-2: repeatable 3-node integration tests inside `mvn test` (elect a leader, commit a write, kill the leader, keep data). P10-3: scripts to start and stop the 3-node cluster. P10-4: README with run instructions. P10-5: full test run and record real results.

## 2026-12-26 - Follow-up Review and Live Re-check (nanoTime Contact Timing)

### What changed in the review

- Contact timing: `RaftNode` now records the last reply time from each peer with `System.nanoTime()` (a clock that only moves forward) instead of `System.currentTimeMillis()`. A change to the computer clock can no longer cause an early or late step-down. The check-quorum window is unchanged: `node.raft.election-timeout-max-ms` (default 800 ms).
- Removed a redundant `lastPeerContactNanos.clear()` from `becomeFollower`. `becomeLeader` clears and fills that map.
- No other Raft logic changed. The rest of the no-op and step-down code stayed as it was.
- Test fixes in `RaftNodeTest` (found by repeated runs of the class):
  - `oldLeaderStepsDownWhenHeartbeatReplyHasHigherTerm`: waits for FOLLOWER and the higher term in memory, then calls `node.stop()` (which waits for the node lock, so the save is done) before it reads `meta.properties`. The role changes in memory just before the file is saved, and reading the file during a save can make the save fail on Windows. This is a test-only issue: only startup reads that file.
  - `leaderNoopEntryCommitsOlderTermEntries` and `leaderBacktracksNextIndexForFollowerWithShorterLog`: wait for the applied state in the state machine, then read `meta.properties` once. The commit index is saved before apply, so the file is complete at that point. They no longer poll the file.
  - `candidateBecomesLeaderWithAllVotes` and `candidateNeedsOnlyMajoritySoOneVoteIsEnough`: expect at least 1 vote request, not 2. The node can win with the first vote and never ask the second peer.
  - Leader tests now use an election timeout of 800 ms and a write timeout of 1200 ms (was 400/600 ms). The "stays leader" sleeps are 1800 ms. A pause of about 500 ms in the test JVM had made a healthy leader step down with the 400 ms window.
- Checks from the review:
  - `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 106, Failures: 0, Errors: 0, Skipped: 0.
  - `mvn -B -Dtest=RaftNodeTest test` run 7 times in a row after the fixes: 31 tests passed each time. Before the fixes, repeated runs failed in 6 runs, in four tests: `oldLeaderStepsDownWhenHeartbeatReplyHasHigherTerm` (3 runs), `leaderNoopEntryCommitsOlderTermEntries` (1 run), `candidateBecomesLeaderWithAllVotes` (1 run) and `leaderBacktracksNextIndexForFollowerWithShorterLog` (1 run).

### Live 3-node re-check (after the nanoTime change)

- `mvn -B -q package -DskipTests`: exit 0. Three nodes on 8081, 8082, 8083 with default timings. Temp `data/` folder and temp log files removed after the run.
- Start and no-op: node 3 became leader at term 10; log line `Node 3 became LEADER for term 10 (no-op entry at index 1)`. All 3 nodes had `lastLogIndex=1`, `commitIndex=1`, one log line `{"index":1,"term":10,"command":{"type":"NOOP","key":null,"value":null}}`, and `state.json` `{ }`.
- Write `a=1`: `PUT /kv/a {"value":"1"}` -> HTTP 200 `{"index":2,"term":10}`. All 3 nodes had `lastLogIndex=2`, `commitIndex=2`, a NOOP line at index 1, a PUT a=1 line at index 2, and state `{"a":"1"}`.
- Two followers stopped, leader node 3 kept alive: node 3 logged `Node 3 has no majority contact within 800 ms, stepping down to FOLLOWER at term 10`. The next status read (script polls every 0.2 s) showed `role=CANDIDATE term=12 leaderId=-1 lastLog=2 commit=2` because the node had already started its next election. `PUT /kv/b {"value":"2"}` to port 8083 -> HTTP 503 in 388 ms `{"leaderId":-1,"error":"This node is not the leader and no leader is known yet"}`. `GET a` -> HTTP 200 `1`; `GET b` -> HTTP 404. `meta.properties` had `currentTerm=15`, `commitIndex=2`; `log.jsonl` had 2 lines; `state.json` `{"a":"1"}`.
- Restarted nodes 1 and 2. Startup logs: node 1 `term=10, votedFor=3, logEntries=2, commitIndex=2, replayed=2`; node 2 `term=10, votedFor=2, logEntries=2, commitIndex=2, replayed=2`.
- Catch-up during restart: the cluster ran several elections (terms 17, 26, 27 and 30). Each new leader added its no-op entry: index 3 NOOP term 17 (node 1), index 4 NOOP term 26 (node 3), index 5 NOOP term 27 (node 1), index 6 NOOP term 30 (node 3). Node 1 also logged `has no majority contact within 800 ms, stepping down to FOLLOWER at term 17` while node 2 was still starting. End of restart: node 3 leader at term 30; all 3 nodes had `lastLogIndex=7`, `commitIndex=7`, the same 7 log lines, and `state.json` `{"a":"1"}`.
- Write after recovery: `PUT /kv/c {"value":"3"}` via node 3 -> HTTP 200 `{"index":7,"term":30}`. All 3 nodes had `lastLogIndex=7`, `commitIndex=7`. Log lines on all 3 nodes, in order: index 1 NOOP t10, index 2 PUT a=1 t10, index 3 NOOP t17, index 4 NOOP t26, index 5 NOOP t27, index 6 NOOP t30, index 7 PUT c=3 t30. `state.json` `{"a":"1","c":"3"}` was the SAME on all 3 nodes. `GET a=1` and `GET c=3` -> HTTP 200 on all 3 nodes; `GET b` -> HTTP 404 on all 3 nodes.

### Notes

- After the switch to `System.nanoTime()`, both behaviors still work on 3 live nodes: every new leader adds a NOOP entry at once, and a leader with no majority contact for 800 ms steps down. A refused write is not applied, the committed key `a` is kept, and all nodes end with the same log and state.
- Several restarts and elections add extra NOOP entries to the log (3 to 6 here). They change no keys.
- In this run the status read after the step-down found the node as CANDIDATE at term 12, because the script polls slowly. The log line shows the step-down itself happened at term 10 after 800 ms with no majority contact.
- Next task is unchanged: Phase 9 dashboard, still blocked on Node.js (P9-0).

## 2026-12-26 - Follow-up: Leader No-op and Check-Quorum

### What was implemented

- NOOP command: `Command.Type` now has `NOOP`, with factory `Command.noop()`. A NOOP must not have a key or a value. `StateMachine.applyToMap` ignores it (empty case), so apply and replay save the same map with no key change.
- No-op on election (Raft section 8): `RaftNode.becomeLeader()` now appends one entry `(lastIndex + 1, currentTerm, Command.noop())` through `raftLog.append`, so it is saved in `log.jsonl` before any reply. It then sets `lastLogIndex`, starts peer tracking (so `nextIndex` includes the no-op), sets the last-contact time for every peer to now, starts the heartbeat task, and calls `advanceCommitIndex()` so a one-node cluster commits the no-op at once. When the no-op commits, entries from older terms before it commit in the same step. The log line now reads `became LEADER for term T (no-op entry at index N)`.
- Leader step-down when it cannot reach a majority:
  - New leader-only map `lastPeerContactMs`. In `appendEntriesToPeer`, any reply in the leader's term updates it (a reply with `success=false` also counts: the peer is alive and hears the leader). A higher-term reply still steps down through the existing path.
  - At the start of every heartbeat tick, `sendHeartbeats` calls `hasMajorityContact(now)`. Contact means the leader itself plus the peers that replied within `checkQuorumTimeoutMs()`. That window is `node.raft.election-timeout-max-ms` (default 800 ms, one election timeout).
  - No majority: the leader logs `has no majority contact within N ms, stepping down to FOLLOWER at term T`, calls `becomeFollower(T, -1)` (same term, so term and vote are kept; heartbeat stops, peer tracking clears, pending writes fail with `NotLeaderException(-1)`), and restarts its election timer.
- Tests:
  - `RaftNodeTest` (now 31): new `leaderStepsDownWhenItLosesMajorityContact` (peers stop, write proposed, leader steps down after about one election timeout, pending write fails with `NotLeaderException`, term and vote kept, uncommitted write not applied) and `leaderStaysLeaderWithOnePeerDownAsLongAsMajorityReplies` (one peer down for 900 ms with a 250 ms timeout, leader stays). `leaderDoesNotCommitOlderTermEntriesUntilCurrentTermEntryCommits` became `leaderNoopEntryCommitsOlderTermEntries`: old-term entries 1 and 2, new leader adds no-op at index 3, no-op commits, a and b are applied with no client write, next write is index 4. Existing heartbeat, replication, backtrack and write-timeout tests now expect the no-op at index 1 and the write at index 2. The `voteServer` test helper now also accepts `AppendEntries`.
  - `StateMachineTest` (now 9): `applyAndReplayIgnoreNoopEntries`.
  - `KvControllerTest` (still 4): single-node test now expects the no-op committed at index 1 with an empty map, PUT at index 2, DELETE at index 3.

### Checks run (actual results)

- `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 106, Failures: 0, Errors: 0, Skipped: 0.
  - `NodePropertiesBindingTest`: 2, `NodePropertiesTest`: 6, `KvControllerTest`: 4, `RaftLogTest`: 9, `RaftNodeTest`: 31, `StateMachineTest`: 9, `PeerClientTest`: 6, `RaftRpcControllerTest`: 8, `StatusControllerTest`: 2, `LogStoreTest`: 14, `MetadataStoreTest`: 7, `StateMachineStoreTest`: 8.
- `mvn -B -q package -DskipTests`: exit 0.
- Live run with 3 nodes on 8081, 8082, 8083 (default timings):
  - Start: node 1 became leader at term 7. Log line: `Node 1 became LEADER for term 7 (no-op entry at index 1)`. All 3 nodes had `lastLogIndex=1`, `commitIndex=1`, one log line `{"index":1,"term":7,"command":{"type":"NOOP","key":null,"value":null}}`, and `state.json` `{ }`.
  - `PUT /kv/a {"value":"1"}` -> HTTP 200 `{"index":2,"term":7}`. All 3 nodes had `lastLogIndex=2`, `commitIndex=2`, log lines 1 = NOOP and 2 = PUT a=1, state `{"a":"1"}`.
  - Stopped followers 2 and 3, kept leader node 1 alive. Node 1 logged `Node 1 has no majority contact within 800 ms, stepping down to FOLLOWER at term 7`. Status right after: `role=FOLLOWER term=7 leaderId=-1 lastLog=2 commit=2`. `PUT /kv/b {"value":"2"}` to node 1 -> HTTP 503 in 129 ms `{"leaderId":-1,"error":"This node is not the leader and no leader is known yet"}`. `GET a` -> HTTP 200 `1`; `GET b` -> HTTP 404. `log.jsonl` still had 2 lines, `meta.properties` had `commitIndex=2`, `state.json` `{"a":"1"}`. Later `meta.properties` showed `currentTerm=9` (the isolated node started elections again on its timer); `commitIndex` stayed 2.
  - Restarted nodes 2 and 3. Startup logs: node 2 `term=7, votedFor=2, logEntries=2, commitIndex=2, replayed=2`; node 3 `term=7, votedFor=1, logEntries=2, commitIndex=2, replayed=2` (the 2 replayed entries include the NOOP). Node 1 became leader at term 24 with `lastLogIndex=3`, `commitIndex=3` (its new no-op at index 3). `PUT /kv/c {"value":"3"}` -> HTTP 200 `{"index":4,"term":24}`. All 3 nodes had `lastLogIndex=4`, `commitIndex=4`. `GET` on all 3 nodes: `a=1`, `c=3` -> HTTP 200; `b` -> HTTP 404. `log.jsonl` was the same on all 3 nodes: index 1 NOOP term 7, index 2 PUT a=1 term 7, index 3 NOOP term 24, index 4 PUT c=3 term 24. `state.json` was the same on all 3 nodes: `{"a":"1","c":"3"}`.
  - Nodes stopped after the run. Temp `data/` folder and temp log files removed.

### Notes

- Every new leader adds one no-op entry, so client-visible indexes move by one after each election. The write reply returns the real index. The no-op adds no key and takes no extra space beyond one log line.
- A same-term reply with `success=false` (log mismatch) counts as contact for check-quorum. The peer is alive and still talks to this leader; it just needs the leader to send the missing entries. Only silence or a higher term removes contact.
- One election timeout (the maximum, 800 ms by default) is the window. A slow peer must miss it completely before the leader steps down. With 3 nodes, one peer down still leaves a majority (self + 1 peer), and the leader stays.
- After step-down the term and vote are unchanged. The node can win a new election in a higher term if a majority comes back.
- The old test `leaderDoesNotCommitOlderTermEntriesUntilCurrentTermEntryCommits` was replaced because the no-op now IS a current-term entry. Committing old-term entries through the no-op is the expected new behavior. The commit rule in `advanceCommitIndex` (only entries with `term == currentTerm` start a commit) is unchanged.

### Next task

Phase 9: React dashboard. P9-0 is still blocked because Node.js and npm are not on PATH. For backend work after this, the suggested next step is linearizable reads (ReadIndex), which builds on the no-op entry.

## 2026-12-26 - Phase 8: Failure Recovery

### What was done

- No main code change was needed. The Phase 4–7 code (elections, heartbeats, log replication, commit rule, startup replay) already handled leader failure. This phase tested the real behavior with 3 live nodes.
- Two live scenarios, each with 3 separate node processes on ports 8081, 8082, 8083 and default timings. Temp `data/` folders and logs were removed after each run.

### Checks run (actual results)

- `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 103, Failures: 0, Errors: 0, Skipped: 0 (same 12 test classes as Phase 7).
- `mvn -B -q package -DskipTests`: exit 0.

**Run A: kill the leader, fail over, restart the old leader, then two nodes down**

- Start: node 1 became leader at term 8. `PUT /kv/a {"value":"1"}` -> HTTP 200 `{"index":1,"term":8}`; `PUT /kv/b {"value":"2"}` -> HTTP 200 `{"index":2,"term":8}`. All 3 nodes had `lastLogIndex=2`, `commitIndex=2`.
- P8-1, kill leader: node 1 was killed with SIGKILL (`kill -9`). No reply from port 8081 after that. The 2 remaining nodes elected node 3 as leader at term 10, 2273 ms after the kill (term 9 and term 10 elections; term 9 got no majority). Nodes 2 and 3 had `term=10`, `leaderId=3`, `lastLogIndex=2`, `commitIndex=2`. Node 1 on disk while down: `currentTerm=8`, `commitIndex=2`, 2 log lines, state `{"a":"1","b":"2"}`.
- P8-2, writes after failover: `PUT /kv/c {"value":"3"}` -> HTTP 200 `{"index":3,"term":10}`; `PUT /kv/a {"value":"10"}` -> HTTP 200 `{"index":4,"term":10}`. Both alive nodes reached `lastLogIndex=4`, `commitIndex=4`. `GET` on both alive nodes: `a=10`, `b=2`, `c=3` (HTTP 200), `missing` -> HTTP 404. `state.json` on nodes 2 and 3 was the same: `{"a":"10","b":"2","c":"3"}`. The committed keys `a` and `b` survived the failover; `a` had the new value 10.
- P8-3, restart old leader: node 1 was started again from the same `data/node-1` folder. Startup log: `Node 1 started as FOLLOWER: term=8, votedFor=1, logEntries=2, commitIndex=2, replayed=2`. It then logged `Node 1 stepped down to FOLLOWER at term 10`. It caught up to `lastLogIndex=4`, `commitIndex=4` with `leaderId=3`, and stayed follower. `GET` via node 1: `a=10`, `b=2`, `c=3` (HTTP 200); `missing` -> HTTP 404. `state.json` was the same on all 3 nodes; node 1 had 4 log lines and `commitIndex=4`.
- P8-4, two nodes down (survivor was not the leader): before this step the cluster ran a normal election. `PUT /kv/d {"value":"4"}` by leader node 3 (term 10) -> HTTP 200 `{"index":5,"term":10}`; all 3 nodes reached `lastLogIndex=5`, `commitIndex=5`. Around then node 1 became leader at term 11 (nodes 2 and 3 stepped down to term 11 with `leaderId=1`). Then nodes 1 and 2 were stopped. The only live node was node 3, which was a follower and then a candidate (terms 12–16). `PUT /kv/e {"value":"5"}` to port 8083 -> HTTP 503 in 212 ms `{"leaderId":-1,"error":"This node is not the leader and no leader is known yet"}`. Node 3 stayed at `lastLogIndex=5`, `commitIndex=5`; `state.json` did not change; `GET /kv/e` -> HTTP 404; `GET /kv/d` -> HTTP 200 `4`. No write committed while 2 nodes were down.
- Recovery after two-down test: nodes 1 and 2 were restarted from disk (startup lines: node 1 `term=11, logEntries=5, commitIndex=5, replayed=5`; node 2 `term=11, logEntries=5, commitIndex=5, replayed=5`). Elections ran up to term 33; node 1 became leader at term 33. All 3 nodes had `lastLogIndex=5`, `commitIndex=5`. `PUT /kv/f {"value":"6"}` -> HTTP 200 `{"index":6,"term":33}`; all 3 nodes reached `lastLogIndex=6`, `commitIndex=6`. Final `state.json` on all 3 nodes: `{"a":"10","b":"2","c":"3","d":"4","f":"6"}` (same on all 3, 6 log lines each). `GET a=10`, `b=2`, `c=3`, `d=4`, `f=6` -> HTTP 200; `e` -> HTTP 404. The failed write `e` was refused before it was added to the log, so it never committed. All committed keys were kept.

**Run B: two nodes down while the leader stays alive**

- Start: node 3 became leader at term 7. `PUT /kv/a {"value":"1"}` -> HTTP 200 `{"index":1,"term":7}`; all 3 nodes at `lastLogIndex=1`, `commitIndex=1`.
- Followers 1 and 2 were stopped. Leader node 3 stayed `LEADER` at term 7. `PUT /kv/b {"value":"2"}` to port 8083 -> HTTP 503 after 3186 ms `{"error":"Write timed out before commit","leaderId":3}` (write timeout is 3000 ms).
- After the failed write, leader node 3 had `lastLogIndex=2`, `commitIndex=1`. `meta.properties` had `commitIndex=1`; `log.jsonl` had 2 lines (entry 2 for `b` at term 7 was saved but not committed); `state.json` was `{"a":"1"}`; `GET /kv/b` -> HTTP 404; `GET /kv/a` -> HTTP 200 `1`. The uncommitted entry was not applied.
- Leader node 3 was then stopped and all 3 nodes were restarted from disk. Startup logs: node 1 and node 2 `term=7, logEntries=1, commitIndex=1, replayed=1`; node 3 `term=7, logEntries=2, commitIndex=1, replayed=1`. Node 1 became leader at term 23 with `lastLogIndex=1`, `commitIndex=1`; node 3 was follower with `lastLogIndex=2`, `commitIndex=1`.
- `PUT /kv/c {"value":"3"}` via leader node 1 -> HTTP 200 `{"index":2,"term":23}`. All 3 nodes reached `lastLogIndex=2`, `commitIndex=2`. The new leader replaced the old uncommitted entry 2 with its own entry: `log.jsonl` index 2 on all 3 nodes is now `{"type":"PUT","key":"c","value":"3"}` at term 23. Final `state.json` on all 3 nodes: `{"a":"1","c":"3"}` (same on all 3). `GET a=1`, `c=3` -> HTTP 200; `b` -> HTTP 404 on all nodes.

### Notes

- A new leader is elected by the 2 remaining nodes in about 2.3 s after the leader dies (default election timeout 500–800 ms). One or more failed split votes can add a round.
- A write that the leader cannot commit is never applied. If the leader stays alive, the entry stays in its log as uncommitted, the client gets HTTP 503 after the write timeout, and `commitIndex` and the state machine do not change.
- An uncommitted entry can be lost, and that is correct. In Run B, entry `b` (index 2, term 7) existed only on node 3. After node 3 restarted and node 1 became leader, node 3 removed that uncommitted entry and stored the leader's entry `c`. The client already got an error for `b`, so no committed data was lost.
- In Run A the survivor was a candidate, so the write got an immediate 503 with no append. Run B covers the other case: leader alive, entry appended, commit stops.
- Restarting nodes causes new elections (terms went up to 33 in Run A and 23 in Run B). The log and state stayed correct on all nodes. This term growth is expected with the current election timer and has no effect on data.
- Node 2 logged an election at term 9 about 10 s after the old leader was restarted in Run A. This failed and node 3 stayed leader. No data was lost.

### Next task

Phase 9: React dashboard. P9-0 is blocked because Node.js and npm are not on PATH. Install Node.js LTS first (or point to an existing install), then build `frontend/` and show live node status from the 3 nodes.

## 2026-12-26 - Phase 7: Persistence and Restart

### What was implemented

- Save-before-reply check (P7-1). The existing order already obeyed the rule, so no main code change was needed. Added tests to lock it in:
  - `RequestVote`: a new term and a granted vote are saved with `persistMetadata()` before the reply. A rejected vote with a higher term also saves the new term before the reply.
  - `AppendEntries`: a higher term is saved before the log check. New entries reach disk in `LogStore.append` (write + `channel.force(true)`) or `LogStore.rewrite` (atomic temp file + force + move) before the reply. A new `commitIndex` is saved in `commitAndApply` before the entries are applied and before the reply.
  - Elections: the candidate saves its new term and self-vote before it asks any peer for a vote. `stepDown` saves the higher term. `propose` appends the entry to disk before it is replicated.
  - `meta.properties`, `state.json` and log rewrites all go through `AtomicFiles` (temp file, force to disk, atomic move).
- Startup replay (P7-2):
  - New `StateMachine.replay(List<LogEntry>)`: clears the in-memory map, applies the entries in index order (PUT and DELETE), then saves the result once. `apply` now shares a small `applyToMap` helper.
  - `RaftNode.start()` now rebuilds the state machine from the log, not from `state.json`. It loads term, vote and commit index from `meta.properties`, fails startup with `IllegalStateException` if `commitIndex` is greater than the last log index, takes entries 1..`commitIndex`, and calls `stateMachine.replay(...)` before it sets `running = true` and starts the election timer.
  - Uncommitted entries after `commitIndex` stay in the log. They are not applied at startup. The leader sends them again and they apply only when committed.
  - The startup log line now shows `replayed=N`, the number of entries replayed.
- Tests added:
  - `StateMachineTest` (now 8): replay rebuilds state and drops old keys; replay of an empty list clears saved state.
  - `RaftNodeTest` (now 29): `startupReplaysCommittedEntriesAndSkipsUncommittedOnes` (commitIndex 2 saved with a stale/missing state file, 4 entries in log: only entries 1..2 are applied), `restartRebuildsStateFromLogAndDropsStaleStateFile`, `startupFailsWhenCommitIndexIsAheadOfTheLog`, `rejectedAppendEntriesStillSavesHigherTermBeforeReply`, `rejectedVoteRequestStillSavesHigherTermBeforeReply`.

### Checks run (actual results)

- `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 103, Failures: 0, Errors: 0, Skipped: 0.
  - `NodePropertiesBindingTest`: 2, `NodePropertiesTest`: 6, `KvControllerTest`: 4, `RaftLogTest`: 9, `RaftNodeTest`: 29, `StateMachineTest`: 8, `PeerClientTest`: 6, `RaftRpcControllerTest`: 8, `StatusControllerTest`: 2, `LogStoreTest`: 14, `MetadataStoreTest`: 7, `StateMachineStoreTest`: 8.
- `mvn -B -q package -DskipTests`: exit 0.
- Live run with 3 nodes on 8081, 8082, 8083 (default timings):
  - Start: node 1 became leader at term 7. `PUT /kv/a {"value":"1"}` -> HTTP 200 `{"index":1,"term":7}`; `PUT /kv/b {"value":"2"}` -> HTTP 200 `{"index":2,"term":7}`. Follower node 2 had 2 log lines, `commitIndex=2`, `state.json` `{"a":"1","b":"2"}`.
  - Stopped follower node 2 (process killed). With node 1 leader and node 3 follower, the writes `PUT /kv/c {"value":"3"}` (index 3), `PUT /kv/a {"value":"10"}` (index 4) and `PUT /kv/d {"value":"4"}` (index 5) all returned HTTP 200 `term=7`. Nodes 1 and 3 had `lastLogIndex=5`, `commitIndex=5`. Node 2 on disk stayed at 2 log lines, `commitIndex=2`, state `{"a":"1","b":"2"}`.
  - Restarted node 2 from the same `data/node-2` folder. Startup log: `Node 2 started as FOLLOWER: term=7, votedFor=1, logEntries=2, commitIndex=2, replayed=2`. It caught up to `lastLogIndex=5`, `commitIndex=5`. `GET` via the restarted node 2: `a=10`, `b=2`, `c=3`, `d=4` (HTTP 200), `stale` -> HTTP 404. `state.json` was identical on all three nodes: `{"a":"10","b":"2","c":"3","d":"4"}`. During the catch-up the nodes held a new election (node 3 became leader at term 10); no data was lost.
  - Stale state file check: stopped node 2 again, replaced its `state.json` with `{"stale": "old"}`, restarted it. Startup log: `Node 2 started as FOLLOWER: term=10, votedFor=2, logEntries=5, commitIndex=5, replayed=5`. The state file was rebuilt to `{"a":"10","b":"2","c":"3","d":"4"}`. `GET` via node 2: `a=10`, `b=2`, `c=3`, `d=4`; key `stale` -> HTTP 404.
  - Final status: all three nodes at term 12, node 2 leader, nodes 1 and 3 followers with `leaderId=2`; every node had `lastLogIndex=5` and `commitIndex=5`. Nodes stopped after the run. Temp `data/` folder and temp log files removed.

### Notes

- Startup now trusts the log, not the state file. A missing, old or wrong `state.json` is replaced by the result of replaying committed entries. This closes the Phase 6 crash window: `commitIndex` is saved before apply, so a crash in between leaves the state file behind, and the next start applies the missing entries.
- Only committed entries are replayed. Uncommitted entries stay in `log.jsonl` and never reach the state machine until a leader commits them.
- A saved `commitIndex` larger than the log length stops startup with an error. The node does not start with wrong data.
- After each restart the cluster ran new elections, because the restarted node or another node reached its election timeout. All nodes still ended with the same log and state, so no committed data was lost.

### Next task

Phase 8: failure recovery. P8-1: kill the leader and confirm a new leader is elected.

## 2026-12-25 - Phase 6: Log Replication and KV Operations

### What was implemented

- Follower `handleAppendEntries` now stores entries:
  - It still checks `prevLogIndex`/`prevLogTerm` and gives the same `conflictIndex` hint on a mismatch.
  - New `RaftLog.mergeFromLeader(entries, committedIndex)`: skips an entry that already exists with the same term, removes conflicting entries and everything after them (only above `commitIndex`), then appends the new entries. Each change goes through `LogStore`, so entries are saved to `log.jsonl`.
  - Updates `lastLogIndex` and, when `leaderCommit` is higher, sets `commitIndex = min(leaderCommit, prevLogIndex + entries.size())`, saves `meta.properties`, and applies entries to the state machine in order.
  - A conflict at or below `commitIndex` is refused with `success=false` (this should never happen with a correct leader).
- Leader replication (same heartbeat loop, now with entries):
  - For each peer, builds `AppendEntries` from `nextIndex`: `prevLogIndex = nextIndex - 1`, entries from `nextIndex` onward, and the leader's `commitIndex`.
  - On `success=true`: `matchIndex = prevLogIndex + entries.size()` (never moves back), `nextIndex = matchIndex + 1`.
  - On `success=false`: moves `nextIndex` back to the `conflictIndex` hint, but only for the current attempt, so a late reply cannot undo newer progress. The next heartbeat (150 ms) retries.
  - Commit rule (Raft Figure 2): the highest N above `commitIndex` with `log[N].term == currentTerm` and a majority of nodes holding entry N. An entry from an older term does not commit until a current-term entry commits. A one-node cluster commits at once.
  - On commit: saves `commitIndex`, applies new entries to the state machine, and completes pending write futures.
- Client writes:
  - `RaftNode.propose(Command)` returns a `CompletableFuture<LogEntry>`. Not the leader: throws `NotLeaderException` (carries the known leader id). Leader: appends the entry, starts replication at once (does not wait for the next heartbeat), and completes the future when the entry is applied.
  - `WriteTimeoutException` after `node.raft.write-timeout-ms` when the entry does not commit. Losing leadership fails all pending writes with `NotLeaderException`.
- KV endpoints (`com.raftdb.kv`):
  - `PUT /kv/{key}` body `{"value":"..."}` and `DELETE /kv/{key}` return 200 `{"index":N,"term":T}` after commit and apply. A follower forwards the write to the known leader over HTTP (`KvClient`). No known leader, a leader id equal to self, or a failed forward gives 503 with a JSON error.
  - `GET /kv/{key}` reads the local state machine: 200 `{"key":...,"value":...}` or 404 `{"error":"Key not found","key":...}`.
  - Bad bodies (missing value) and blank keys get 400.
- Small fixes found by the tests:
  - A one-node cluster never became leader, because only peer votes were checked. The election timer now makes the node leader when its own vote already reaches the quorum.
  - `KvController` catches `NotLeaderException` thrown directly by `propose`, not only the one wrapped in the future.
  - `RaftRpcControllerTest` now mocks `RaftNode` instead of `RaftRpcHandler`, so the `KvController` bean can still find a `RaftNode` bean in that Spring test.
- Tests added: `RaftNodeTest` is now 24 tests (follower append and apply, conflict truncation and duplicate skip, leader replication and commit, `nextIndex` backtracking, old-term commit rule, propose on follower, write timeout, step-down fails pending writes). New `KvControllerTest` (4 tests): one-node leader PUT/GET/DELETE and 400 cases, follower forwarding of PUT/DELETE, 503 without a known leader, 503 on failed forward.

### Checks run (actual results)

- `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 96, Failures: 0, Errors: 0, Skipped: 0.
  - `NodePropertiesBindingTest`: 2, `NodePropertiesTest`: 6, `KvControllerTest`: 4, `RaftLogTest`: 9, `RaftNodeTest`: 24, `StateMachineTest`: 6, `PeerClientTest`: 6, `RaftRpcControllerTest`: 8, `StatusControllerTest`: 2, `LogStoreTest`: 14, `MetadataStoreTest`: 7, `StateMachineStoreTest`: 8.
- `mvn -B -q package -DskipTests`: exit 0.
- Live run (3 nodes on 8081, 8082, 8083, default timings). All three `/status` endpoints up. Node 1 became leader at term 6; nodes 2 and 3 stayed followers at term 6. Leader peers: matchIndex 5 and nextIndex 6 for nodes 2 and 3.
  - `PUT /kv/name {"value":"raft"}` to leader 8081 -> HTTP 200 `{"index":1,"term":6}`. `GET /kv/name` on 8081 and on follower 8082 -> HTTP 200 `{"key":"name","value":"raft"}`.
  - `PUT /kv/city {"value":"Pune"}` to follower 8082 -> HTTP 200 `{"index":2,"term":6}` (forwarded). `GET /kv/city` on 8081 and 8083 -> HTTP 200 `{"key":"city","value":"Pune"}`.
  - `PUT /kv/count {"value":"1"}` -> index 3; `PUT /kv/name {"value":"raftdb"}` -> index 4; `DELETE /kv/city` -> index 5. `GET /kv/city` on follower 8082 -> HTTP 404. `GET /kv/name` on follower 8082 -> HTTP 200 `{"key":"name","value":"raftdb"}`. `GET /kv/missing` -> HTTP 404.
  - After the run, every node had `lastLogIndex` 5 and `commitIndex` 5. `state.json` on all three nodes was `{"count":"1","name":"raftdb"}`. `meta.properties` on all three had `currentTerm=6`, `votedFor=1`, `commitIndex=5`. `log.jsonl` on all three held the same 5 entries (terms 6, with the DELETE command value null).
- Nodes stopped after the run. Temp `data/` folder removed.

### Notes

- `GET` reads the local state machine. In this run the followers had applied the committed entries by the time they were read, so the values matched. A read directly after a write can still return old data (see ARCHITECTURE section 8).
- Writes are not linearizable on the follower side either: the forward path is one HTTP call to the leader, and the leader answers only after commit.
- Backtracking is simple: a mismatch moves `nextIndex` back by the hint and retries on the next heartbeat. With a long gap, catching up takes several heartbeat rounds (150 ms each).
- `commitIndex` is saved before the entries are applied. A crash in that small window is handled by the Phase 7 startup replay.

### Next task

P7-1: save term, vote, log and commit index before replies (mostly done), then P7-2: reload state on startup and replay committed entries.

## 2026-12-25 - Phase 5: Heartbeats

### What was implemented

- Leader heartbeat loop in `RaftNode`:
  - On becoming leader: set `nextIndex[peer] = lastLogIndex + 1` and `matchIndex[peer] = 0` for each peer, then start a task that runs every `node.raft.heartbeat-ms` (default 150 ms).
  - Each run sends an empty `AppendEntries` (heartbeat) to every peer on rpc threads: term, leaderId, current log position, commit index. The leader also updates its own `lastHeartbeatTime`.
  - On a `success=true` reply: advance `matchIndex` and `nextIndex` for that peer.
  - On a reply with a higher term: the old leader steps down (follower, new term, vote cleared, heartbeat task stopped, peer tracking cleared, saved to disk).
- Follower `handleAppendEntries`:
  - Reject if `request.term < currentTerm`.
  - Higher term: update term, clear vote, become follower, save to disk.
  - Same term as leader or candidate: become follower.
  - Valid leader RPC: set `leaderId`, set `lastHeartbeatTime`, restart the election timer.
  - Check the log match at `prevLogIndex`/`prevLogTerm`. A matching heartbeat gets `success=true`. A mismatch gets `success=false` with `conflictIndex`: `lastIndex + 1` when the leader's log is longer than ours, else `prevLogIndex`.
  - An `AppendEntries` that carries entries is still rejected (`success=false`) because entries are stored in Phase 6. This keeps the reply honest: the node never says it stored entries it did not store.
- `handleRequestVote`: a higher term while leader now also stops the heartbeat task and clears peer tracking (through `becomeFollower`).
- `RaftState`: new leader-only fields `leaderMatchIndex` and `leaderNextIndex` (empty when not leader). `/status` now shows `matchIndex` and `nextIndex` for each peer (-1 when the node is not leader).
- Tests added in `RaftNodeTest` (now 17 tests): periodic heartbeats and `matchIndex` update, follower stays follower while heartbeats arrive (longer than the election timeout), conflict hints on mismatch, heartbeat carrying entries is not accepted yet, old leader steps down on higher-term heartbeat reply, old leader steps down on higher-term `AppendEntries`. Updated the Phase 4 `AppendEntries` test: a matching heartbeat is now accepted.

### Checks run (actual results)

- `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 85, Failures: 0, Errors: 0, Skipped: 0.
  - `NodePropertiesBindingTest`: 2, `NodePropertiesTest`: 6, `RaftLogTest`: 9, `RaftNodeTest`: 17, `StateMachineTest`: 6, `PeerClientTest`: 6, `RaftRpcControllerTest`: 8, `StatusControllerTest`: 2, `LogStoreTest`: 14, `MetadataStoreTest`: 7, `StateMachineStoreTest`: 8.
- `mvn -B -q package -DskipTests`: exit 0.
- Live run 1 (3 nodes on 8081, 8082, 8083, default timings). Up after about 15 s. One leader elected: node 3 at term 6. Four snapshots, 2 s apart:
  - Every snapshot: 8083 LEADER term 6, 8081 FOLLOWER leaderId 3, 8082 FOLLOWER leaderId 3. Term stayed 6. Leader peers: matchIndex 0 and nextIndex 1.
  - Follower `lastHeartbeatTime` moved forward in each snapshot (for example 8081: ...761160, ...763858, ...766575, ...769306).
  - During startup (before the leader was found): node 1 started elections in terms 2, 3, 4; node 2 became leader once; node 3 became leader at term 6.
- Change after live run 1: the leader now also updates its own `lastHeartbeatTime`, because `/status` on the leader showed 0.
- Live run 2 (after that change): node 2 became the leader at term 6. Three snapshots, 2 s apart:
  - Every snapshot: 8082 LEADER term 6, 8081 and 8083 FOLLOWER with leaderId 2. Heartbeat times moved forward on all three nodes (8082: ...911150, ...913698, ...916114).
  - Node logs: node 1 started 5 elections and became leader once during startup, node 2 started 6 elections and became leader once, node 3 started 3 elections and stepped down once. After term 6 no more elections.
- Nodes stopped after each check. Temp `data/` folder removed. Only `meta.properties` was written per node (no log entries yet).

### Notes

- `stepDown()` logs "stepped down". A leader that receives a higher-term `AppendEntries` becomes a follower through `becomeFollower()` and does not write that line, so the log count can be lower than the real number of step-downs.
- The 150 ms heartbeat vs 500-800 ms election timeout leaves room for a slow machine. A missed heartbeat is harmless; a follower times out only when no heartbeat arrives for a full election timeout.

### Next task

P6-1: log matching check with `prevLogIndex` and `prevLogTerm` on the follower, then appending entries and conflict backtracking on the leader.

## 2026-12-25 - Phase 4: Leader Election

### What was implemented

- `RaftLog`: in-memory log with `LogStore` behind it. Methods: `lastIndex`, `lastTerm`, `termAt`, `get`, `matches(index, term)`, `isUpToDate(candidateLastTerm, candidateLastIndex)`, `append`, `truncateFrom`, `entriesFrom`, `all`.
- `StateMachine`: key-value map with `StateMachineStore` behind it. `apply(entry)` does PUT/DELETE and saves. Also `get`, `size`, `snapshot()` (read-only copy). Loads saved state on construction.
- `RaftNode` (Spring bean, implements `RaftRpcHandler`):
  - Loads saved term, vote and commit index on start. Starts as FOLLOWER with the election timer running.
  - Randomized election timer (node.raft.election-timeout-min-ms to -max-ms).
  - On timeout: becomes CANDIDATE, term + 1, votes for itself, saves term and vote, asks all peers for votes on rpc threads.
  - Every peer reply is checked under a lock. Higher term makes the node step down. A majority of votes (2 of 3, including its own) makes it LEADER.
  - `handleRequestVote`: reject older term; on higher term move to follower and clear the vote; grant only if no vote was given in this term (or the same candidate asks again) AND the candidate's log is at least as up-to-date; save the vote before the reply; restart the election timer only when a vote is granted or the term went up.
  - `handleAppendEntries` (Phase 4 part only): term rule, leader recognition, `leaderId`, heartbeat time and timer reset. Log matching, appending and commit index are still to come in Phase 5 and 6, so it replies `success=false` with `conflictIndex = lastIndex + 1` because no entries are stored yet.
- `RaftConfig`: beans for `MetadataStore`, `LogStore`, `StateMachineStore`, `RaftLog` (loaded from disk), `StateMachine` (loaded from disk). The RPC endpoints now use the real `RaftNode`.
- Removed `RaftRpcNotReadyTest` (the 503 case is gone from the running app).
- Tests added: `RaftLogTest` (9), `StateMachineTest` (6), `RaftNodeTest` (11: vote rules, persistence of vote across restart, higher-term step-down, AppendEntries term/leader rules, real-timer elections against small fake HTTP peers), `NodePropertiesBindingTest` (2).

### Bug found and fixed

- The nested Raft timing properties were written as `raft.*`, but `NodeProperties` uses prefix `node`. So `raft.*` was ignored and the defaults were always used.
- A Spring test node with short default timeouts started elections during `StatusControllerTest` and wrote `data/node-1/meta.properties`. That test failed with `role=CANDIDATE`.
- Fix: renamed the properties to `node.raft.*` in `application.properties`, tests, `PeerClient` comment and `ARCHITECTURE.md`. Added `setRaft` to `NodeProperties`. Added `NodePropertiesBindingTest` to prove the values reach the object. `StatusControllerTest` now sets long timeouts and no data folder is created during tests.
- A first `RaftNodeTest` run failed once: the test assumed term 1 after an election, but the first vote round can take longer than the 250 ms test timer, so the node won at term 2. Fixed by checking role, leaderId, vote and term >= 1 instead of a fixed term.

### Checks run (actual results)

- `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 79, Failures: 0, Errors: 0, Skipped: 0.
  - `NodePropertiesBindingTest`: 2, `NodePropertiesTest`: 6, `RaftLogTest`: 9, `RaftNodeTest`: 11, `StateMachineTest`: 6, `PeerClientTest`: 6, `RaftRpcControllerTest`: 8, `StatusControllerTest`: 2, `LogStoreTest`: 14, `MetadataStoreTest`: 7, `StateMachineStoreTest`: 8.
- `mvn -B -q package -DskipTests`: exit 0.
- Live run: 3 nodes on 8081, 8082, 8083 with default timings. Up after about 18 s. Four snapshots of `/status`, 2 s apart:
  - Snapshot 1: 8081 FOLLOWER term 16, 8082 LEADER term 18 (leaderId 2), 8083 FOLLOWER term 18. Leaders: 1.
  - Snapshot 2: 8082 LEADER term 23, 8081 and 8083 FOLLOWER. Leaders: 1.
  - Snapshot 3: 8081 LEADER term 28, 8083 LEADER term 29, 8082 FOLLOWER term 29. Leaders seen: 2.
  - Snapshot 4: 8083 LEADER term 33, others FOLLOWER. Leaders: 1.
  - `POST /raft/request-vote` with term 0 on 8081 returned HTTP 200 `{"term":34,"voteGranted":false}` (no more 503).
  - Nodes stopped after the check. Temp `data/` folder from the run was removed.

### Notes

- One leader is elected with a majority vote. Leadership is not stable yet because heartbeats are Phase 5. With no heartbeats, followers time out, start a new election and the term grows (see terms 16 to 34 above).
- Snapshot 3 shows two nodes as leader at the same moment. This is an observation effect, not two leaders in one term: the script reads the three nodes one after the other, and node 1 (leader at term 28) stepped down before the read of node 3 (leader at term 29). Heartbeats in Phase 5 will make the leader stable.
- `RaftLog` and `StateMachine` are wired, but nothing appends or applies entries yet.

### Next task

P5-1: the leader sends periodic AppendEntries heartbeats, and followers accept them.

## 2026-12-25 - Phase 3: RPC Layer

### What was implemented

- RPC message records in `com.raftdb.rpc`:
  - `RequestVoteRequest(term, candidateId, lastLogIndex, lastLogTerm)` and `RequestVoteResponse(term, voteGranted)`.
  - `AppendEntriesRequest(term, leaderId, prevLogIndex, prevLogTerm, entries, leaderCommit)` with a `heartbeat(...)` helper, and `AppendEntriesResponse(term, success, conflictIndex)`.
  - Records check their own values. `conflictIndex` must be -1 on success and 0 or more on rejection. `entries` is copied and null becomes an empty list.
- `RaftRpcHandler` interface: `handleRequestVote` and `handleAppendEntries`. `RaftNode` will implement it in Phase 4, so the controller does not need changes then.
- `RaftRpcController`: `POST /raft/request-vote` and `POST /raft/append-entries`. It passes the JSON body to the handler and returns its reply as JSON. Bad bodies get HTTP 400 from Spring before the handler runs.
- Until `RaftNode` exists, the endpoints return HTTP 503 with `{"error":"Raft core is not ready on this node"}`. This is honest: the node is up but cannot join consensus yet. It goes away in Phase 4.
- `PeerClient` (Spring bean): `requestVote(address, request)` and `appendEntries(address, request)` using Spring `RestClient`. Connect timeout and read timeout come from `raft.rpc-timeout-ms`. A down or slow peer throws a `RestClientException`, which the Raft logic will treat as "no reply".
- Tests:
  - `RaftRpcControllerTest` (8): delegation and JSON reply for both RPCs, heartbeat with empty entries, rejection with conflict index, request field parsing, invalid bodies get 400 and never reach the handler, wrong HTTP method gets 405.
  - `RaftRpcNotReadyTest` (2): both endpoints return 503 when no handler bean exists. (This test will be removed in Phase 4.)
  - `PeerClientTest` (6) against a real local JDK `HttpServer`: method, path, content type and JSON body are correct; replies are parsed; slow peer times out near the configured 200 ms; unreachable port and HTTP 503 replies throw `RestClientException`.
- Updated `ARCHITECTURE.md` package list and RPC notes.

### Checks run (actual results)

- `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 53, Failures: 0, Errors: 0, Skipped: 0.
  - `RaftRpcControllerTest`: 8 passed.
  - `RaftRpcNotReadyTest`: 2 passed.
  - `PeerClientTest`: 6 passed.
  - Phase 1 and 2 tests: 37 passed.

### Notes

- `RestClient` sent JSON with fields in record order, for example `{"term":3,"candidateId":2,"lastLogIndex":7,"lastLogTerm":1}`.
- The 3-node jar was not started in this phase. The endpoints have no Raft logic yet.

### Next task

P4-1: `RaftLog`, `StateMachine` and the `RaftNode` core classes.

## 2026-12-25 - Phase 2: Persistent Storage

### What was implemented

- `Command` record: `PUT key value` or `DELETE key`. Checks that the type and key exist, and that PUT has a value.
- `LogEntry` record: `index` (1 or more), `term` (0 or more), `command`.
- `AtomicFiles`: writes a temp file in the same folder, forces it to disk, then moves it over the target. A crash never leaves half a file. No temp files stay behind.
- `MetadataStore` (`meta.properties`): `load()` and `save(Metadata)` for `currentTerm`, `votedFor` and `commitIndex`. Missing file gives the starting values (0, -1, 0). Bad numbers give a clear error.
- `LogStore` (`log.jsonl`): one JSON entry per line.
  - `append(entry)` creates the folder and file if needed and forces each entry to disk.
  - `load()` returns entries in order. A broken line or an index gap is an error.
  - `truncateFrom(index)` keeps entries before `index` and rewrites the file.
  - `rewrite(entries)` replaces the whole file and rejects index gaps.
- `StateMachineStore` (`state.json`): `load()` and `save(map)` for the key-value state. Keys are saved sorted. A missing file gives an empty map.
- Unit tests: `MetadataStoreTest` (7), `LogStoreTest` (14), `StateMachineStoreTest` (8). They cover save, load, overwrite, truncate, rewrite, bad input, special characters, unicode, and leftover temp files.
- Updated `ARCHITECTURE.md`: log line format now shows the nested `command` object, and the storage rules match the code.

### Checks run (actual results)

- `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 37, Failures: 0, Errors: 0, Skipped: 0.
  - `NodePropertiesTest`: 6 passed.
  - `StatusControllerTest`: 2 passed.
  - `LogStoreTest`: 14 passed.
  - `MetadataStoreTest`: 7 passed.
  - `StateMachineStoreTest`: 8 passed.

### Notes

- The stores are not wired into the Spring app yet. `RaftNode` will create them from the node data folder in Phase 4.
- Log line format is now `{"index":1,"term":1,"command":{"type":"PUT","key":"name","value":"raft"}}`.

### Next task

P3-1: RPC request and response records for `RequestVote` and `AppendEntries`.

## 2026-12-25 - Phase 1: Backend Skeleton

### What was implemented

- `backend/` Maven project: Spring Boot 3.3.5, Java 17, artifact `raftdb-0.1.0`.
- `NodeProperties`: reads `node.id`, `node.port`, `node.host`, `node.peers`, `node.data-dir` and the `raft.*` timings from properties or arguments. It parses `node.peers` (`id@host:port,...`) and gives clear errors for bad entries.
- `RaftConfig`: creates the shared `RaftState` bean. It refuses to start if `node.id` is not in `node.peers`, or if this node's own address in `node.peers` does not match `node.host:node.port`.
- `RaftRole` and `RaftState`: real starting state of a node (FOLLOWER, term 0, votedFor -1, leaderId -1, log and commit index 0). Later phases update this same object.
- `StatusController`: `GET /status` returns the real node config and state, plus peers and uptime.
- `WebConfig`: CORS for `http://localhost:*` and `http://127.0.0.1:*` on GET, POST, PUT, DELETE, OPTIONS.
- Tests: `NodePropertiesTest` (6 tests) and `StatusControllerTest` (2 tests: status fields and CORS header).
- Added `.gitignore` for build output, node data and logs.
- Updated `ARCHITECTURE.md` package list with `RaftState`.

### Checks run (actual results)

- `cd backend && mvn -B test`: BUILD SUCCESS. Tests run: 8, Failures: 0, Errors: 0, Skipped: 0.
- `cd backend && mvn -B -q package -DskipTests`: exit 0. Jar: `backend/target/raftdb-0.1.0.jar` (about 20 MB).
- Started 3 nodes with the jar and arguments `--node.id=N --node.port=808N`:
  - All 3 started (Spring Boot log: "Started RaftDbApplication"), about 15-18 seconds each on this machine.
  - `GET /status` on 8081, 8082, 8083 returned `nodeId` 1, 2, 3 and `port` 8081, 8082, 8083, each with `role` FOLLOWER, term 0, 3 peers, and data dir `data/node-N`.
  - `GET /status` with `Origin: http://localhost:5173` returned `Access-Control-Allow-Origin: http://localhost:5173`.
  - Nodes were stopped after the check. All 3 ports were closed.

### Notes

- `RaftState` fields are only initial values now. Election, RPC and storage come in later phases.
- Startup takes about 15-18 seconds per node here because 3 JVMs start together. The backend is ready for 3 nodes on this machine.

### Next task

P2-1: `MetadataStore` for currentTerm, votedFor and commitIndex.

## 2026-12-25 - Phase 0: Planning

### Workspace inspection

- Project folder `C:\Users\91888\Desktop\RaftDB` was empty, except for `.freebuff/` (tool folder).
- No code exists yet. Nothing was changed outside the four planning files.

### Environment check (actual output)

- `java -version`: OpenJDK 17.0.20.1 (Temurin).
- `mvn -version`: Apache Maven 3.9.11, running on Java 17.
- `node -v` / `npm -v`: command not found in Git Bash.
  This blocks the frontend phase (P9-0 until resolved). It does not block the backend.

### What was implemented

- `DEVELOPMENT_PLAN.md`: goals, rules, conventions, phases, definition of done, risks.
- `ARCHITECTURE.md`: packages, node state, Raft rules, RPCs, client API, storage format, data flows, config, tests.
- `TASKS.md`: task list for Phases 0-10.
- `PROGRESS.md`: this file.

### Checks run

- No code to compile or test in Phase 0.
- Planning files written and listed in the workspace.

### Decisions made

- One Spring Boot app, started three times with different `--node.id`, `--node.port`, `--node.peers` arguments.
- HTTP REST as the RPC transport. JSON over POST.
- Reads come from the local state machine. Not linearizable. Listed as a future extension.
- `commitIndex` is saved when it grows, so a restarted node can rebuild its state by replaying committed entries.
- No log snapshots. Log grows without limit. Fine for this project size.

### Next task

P1-1: Create the `backend/` Maven project (Java 17, Spring Boot 3).
