# RaftX — Verification Report

Date: 2026-12-27
Scope: full code review, bug fixes, tests and verification of the RaftX project
(Java 17 / Spring Boot 3.3.5 RaftDB backend and Next.js RaftX Console frontend).

Status values used in every results table: **PASS** (executed and passed),
**FAIL** (executed and failed), **BLOCKED** (execution prevented by a documented
blocker), **NOT IMPLEMENTED** (functionality does not exist), **NOT TESTED**
(not executed). No row is marked PASS on the basis of reading code alone.

Environment used for all runs:

| Item | Value |
| --- | --- |
| Machine | Personal Windows laptop (win32), used through Git Bash; three JVMs and the console ran on the same machine |
| Java | OpenJDK 17.0.20.1 (Temurin) |
| Maven | 3.9.11 |
| Node.js / npm | 26.15.1 / 11.21.3 |
| Browser | Packaged Chromium preview tab in the desktop app; the tab stayed in `visibilityState: "hidden"` |

The machine is shared and shows occasional multi-second stalls (for example,
three JVMs took about 25 s to start together once). That matters for the timing
results in sections 13 and 14.

---

## 1. Project overview

RaftX is a small distributed key-value store with an operations console.

- **Backend ("RaftDB")**: three Spring Boot nodes, one JVM per node, ports
  8081-8083. They elect one leader with the Raft algorithm, replicate a single
  log, commit with a 2-of-3 majority, apply committed entries to an in-memory
  key-value map, and persist term/vote/log/snapshot state to local files.
- **Frontend ("RaftX Console")**: a Next.js (App Router) UI with four pages:
  Cluster (`/`), Nodes (`/nodes`), Key-Value (`/kv`) and Consensus
  (`/consensus`). It polls each node's `GET /status` every second and calls the
  real `GET/PUT/DELETE /kv/{key}` endpoints. There is no mock data.
- **Scripts**: `scripts/start-cluster.sh`, `scripts/stop-cluster.sh` and
  `scripts/verify-cluster.mjs` (real 3-process verification added in this
  review).

There are no git commits in this review; all changes are in the working tree.

## 2. Actual technology stack

| Layer | Actual technology (from the files) |
| --- | --- |
| Backend | Java 17, Spring Boot 3.3.5 (web, validation), Jackson, Maven 3.9.11, single module `backend/` |
| Backend tests | JUnit 5 (Jupiter), Spring Boot test, `com.sun.net.httpserver.HttpServer` for scripted peers, real Spring Boot nodes with random ports for integration tests |
| Storage | Plain files per node: `meta.properties`, `log.jsonl`, `snapshot.json`, `state.json` (no database) |
| Frontend | Next.js 16.5.3 (App Router, Turbopack build), React 19.3.1, TypeScript 5.9.3 (strict), Tailwind CSS 4.3.5 |
| Frontend libraries | shadcn/ui on radix-ui 1.10.0, Lucide icons, TanStack Query 5.108.10, Axios 1.23.0, Zod 4.6.7, React Flow (`@xyflow/react`) 13.1.0 (Consensus page only), Framer Motion 15.0.3, Sonner toasts |
| Frontend checks | `tsc --noEmit`, ESLint 9.39.3 (`eslint-config-next`), `next build`, `node scripts/api-smoke.mjs` (`npm run test:smoke`) |
| Not used | No Docker, no database, no message broker, no Recharts, no frontend unit/e2e test runner |

## 3. Actual architecture

```
Browser
  |  GET /status, GET/PUT/DELETE /kv/{key}  (directly to each node, CORS localhost:*)
  v
RaftX Console (Next.js, port 3000)
  |  polls /status every 1 s while the tab is visible
  v
Node 1 :8081   Node 2 :8082   Node 3 :8083      (java -jar raftdb-0.1.0.jar)
  |  POST /raft/request-vote, /raft/append-entries, /raft/install-snapshot
  v
Per node: RaftNode -> RaftLog / Snapshot -> StateMachine (Map<String,String>)
          Disk: meta.properties, log.jsonl, snapshot.json, state.json
```

- Writes and consistent reads sent to a follower are forwarded over HTTP to the
  leader (`KvClient`). Local `GET` reads the node's own state.
- One scheduler thread pool per node runs heartbeat, election and RPC timers;
  request threads block on futures in `RaftNode`.
- State is protected by one `ReentrantLock` per node. Persistence and RPC calls
  to peers happen while the lock is held (documented design choice; see
  section 17 and 18 for consequences).
- The browser never calls `/raft/*`.

## 4. Features implemented

| Area | Implemented |
| --- | --- |
| Election | Randomized election timeout (500-800 ms default), term increment, self-vote, `RequestVote` with log up-to-date check, one vote per term, majority win, step-down on higher term |
| Heartbeats | Leader sends every 150 ms; followers reset their election timer on valid heartbeats |
| Replication | `AppendEntries` with previous index/term check, conflict hint and backtracking, follower conflict truncation, leader `matchIndex`/`nextIndex`, commit on majority match of a current-term entry |
| Leadership | New leader appends a no-op entry; leader steps down when no majority replies within the election timeout window (check-quorum) |
| Reads | Local read; linearizable read through ReadIndex (leader confirms leadership with a fresh majority round, waits for its no-op to commit) |
| Snapshots | Automatic snapshot after `snapshot-interval` applied entries (default 100), log compaction, `InstallSnapshot` to a lagging follower, startup from snapshot + replayed log |
| Persistence | Term, vote and commit index in `meta.properties`; log entries appended and forced to disk; atomic whole-file writes (temp file, fsync, rename) |
| REST | `GET /status`, `PUT/GET/DELETE /kv/{key}`; forwarding to the leader; 400/404/405/503 error replies with JSON `error` fields |
| Internal RPC | `POST /raft/request-vote`, `/raft/append-entries`, `/raft/install-snapshot` |
| Console | Four pages, 1 s polling, dark/light theme, responsive layout, mobile nav, keyboard focus management, error/empty/loading states, KV session history, confirmation dialog for delete |
| Ops | Start/stop scripts, API smoke test, real-cluster verification script (added in this review) |

## 5. Features not implemented

- Key listing, prefix search, state dump, bulk operations, TTL or versions.
- Log entry viewer, server log viewer, metrics or history charts.
- Node control (start, stop, restart, force election, manual snapshot).
- Authentication, roles, TLS, runtime configuration.
- Dynamic cluster membership / joint consensus (peers are fixed in `node.peers`).
- Streaming or chunked snapshots (a snapshot is one JSON message).
- Write deduplication / idempotency keys.
- Push updates (WebSocket or SSE) — polling is used.
- Dockerfile, Compose or Kubernetes manifests.
- Separate health endpoint (`/status` is the only status endpoint).
- Redirect responses (leader forwarding is server-side proxying, not HTTP 3xx).

## 6. Raft algorithm implementation review

Reviewed `RaftNode.java` (all 43 unit tests in `RaftNodeTest` plus the three
new ones), `RaftLog.java`, `RaftState.java`, `StateMachine.java`, the RPC
records, `PeerClient.java`, all storage classes and the KV controller.
"Verified by" lists the executed tests or real-cluster checks that cover the
rule, not only code inspection.

### A. Leader election

| Check | Result | Verified by | Status |
| --- | --- | --- | --- |
| Nodes start as FOLLOWER at term 0 (or persisted term) | Implemented correctly | `startupReplaysCommittedEntriesAndSkipsUncommittedOnes`, restart tests, real cluster test 1 | PASS |
| Election timeout is randomized between min and max | Implemented (`ThreadLocalRandom` range) | `candidateWithoutMajorityStaysCandidateAndRetriesWithNewTerm`, real cluster test 1 | PASS |
| Candidate increments term and votes for itself | Implemented | `candidateBecomesLeaderWithAllVotes`, `grantsOnlyOneVotePerTermButRepeatsForTheSameCandidate` | PASS |
| `RequestVote` RPC works | Implemented | Same tests; real cluster elections in tests 1, 4, 6 | PASS |
| At most one vote per term | Implemented; repeated request from the same candidate is granted again | `grantsOnlyOneVotePerTermButRepeatsForTheSameCandidate` | PASS |
| Votes respect log up-to-date (term first, then index) | Implemented | `rejectsCandidateWhoseLogIsBehind`, `isUpToDateComparesTermFirstThenIndex` | PASS |
| Leader only with a majority | Implemented (single vote is enough in a 3-node cluster) | `candidateNeedsOnlyMajoritySoOneVoteIsEnough`, `candidateWithoutMajorityStaysCandidateAndRetriesWithNewTerm` | PASS |
| Higher term makes a node step down | Implemented | `oldLeaderStepsDownOnHigherTermAppendEntries`, `oldLeaderStepsDownWhenHeartbeatReplyHasHigherTerm`, `higherTermRequestMakesCandidateStepDown`, `rejectedAppendEntriesStillSavesHigherTermBeforeReply` | PASS |
| New leader elected after leader failure | Implemented | `leaderFailoverKeepsCommittedDataAndOldLeaderCatchesUp`, real cluster test 4 | PASS |
| Stale election timer cannot start an election after a valid heartbeat | Was broken (see BUG-1); fixed with an epoch guard | `staleElectionTimerDoesNotStartAnElectionAfterALateHeartbeat`, real cluster load runs | PASS |

### B. Heartbeats

| Check | Result | Verified by | Status |
| --- | --- | --- | --- |
| Leader sends periodic heartbeats | Implemented | `leaderSendsPeriodicHeartbeatsAndUpdatesMatchIndex` | PASS |
| Follower resets election timeout on valid heartbeat | Implemented (timer reset guarded by epoch) | `followerStaysFollowerWhileHeartbeatsArrive`, `staleElectionTimerDoesNotStartAnElectionAfterALateHeartbeat` | PASS |
| Heartbeats prevent unnecessary elections | Implemented; a race that broke this under load was found and fixed (BUG-1) | Real cluster: 200/200 concurrent writes committed in two runs after the fix; 129/200 and 126/200 before | PASS |
| Failed followers do not crash the leader | Implemented (per-peer errors are counted) | `leaderStaysLeaderWithOnePeerDownAsLongAsMajorityReplies` | PASS |
| Network errors handled safely | Implemented; RPC calls time out (`rpc-timeout-ms`, default 300) | `PeerClientTest` (7 tests), `writeTimesOutWhenNoMajorityAcceptsTheEntry` | PASS |

### C. Log replication

| Check | Result | Verified by | Status |
| --- | --- | --- | --- |
| Writes accepted on leader, refused/forwarded on follower | Implemented | `proposeOnFollowerThrowsNotLeaderException`, `followerForwardsPutAndDeleteToLeader`, `followerForwardsConsistentReadToLeader` | PASS |
| `AppendEntries` previous index/term validation | Implemented | `followerAppendsEntriesAndAppliesCommittedOnes`, `heartbeatRejectionsGiveConflictHint` | PASS |
| Conflicting entries truncated | Implemented | `followerTruncatesConflictingEntriesAndSkipsDuplicates`, `RaftLogTest` (`truncateFrom...`, `mergeFromLeader...`) | PASS |
| Failed replications retried (nextIndex backtracking) | Implemented | `leaderBacktracksNextIndexForFollowerWithShorterLog` | PASS |
| Leader tracks `matchIndex`/`nextIndex` per peer | Implemented | `leaderSendsPeriodicHeartbeatsAndUpdatesMatchIndex`; real cluster test 3 | PASS |
| Commit only by majority and only current-term entries | Implemented (`RaftLog.termAt(n) == currentTerm` rule for advancing commit) | `leaderNoopEntryCommitsOlderTermEntries`, `leaderReplicatesEntryCommitsAndAppliesIt` | PASS |
| Snapshot sent to a follower needs trimmed entries | Implemented; state sent now matches `snapshotIndex` after BUG-3 fix | `leaderSendsSnapshotToPeerBehindCompactedLog`, `leaderSendsSnapshotStateAtSnapshotIndexNotLaterAppliedState`, real cluster snapshots | PASS |

### D. State machine and data consistency

| Check | Result | Verified by | Status |
| --- | --- | --- | --- |
| Committed entries applied in order, once | Implemented (`applyCommitted` up to `commitIndex`, guarded by `appliedIndex`) | `followerAppendsEntriesAndAppliesCommittedOnes`, `StateMachineTest`, `KvControllerTest` | PASS |
| Uncommitted entries not exposed | Implemented | `startupReplaysCommittedEntriesAndSkipsUncommittedOnes`, `writeTimesOutWhenNoMajorityAcceptsTheEntry`, real cluster test 6 | PASS |
| Committed writes survive node failure/restart | Implemented | `restartRestoresStateFromSnapshotThenCommittedLogEntries`, `restartRebuildsStateFromLogAndDropsStaleStateFile`, real cluster tests 4, 5 and extras | PASS |
| Replicated data converges across nodes | Implemented | `concurrentClientRequestsAllCommitOnceAndConverge`, real cluster tests 2, 3, 8 and quorum recovery | PASS |
| Duplicate application prevented | Implemented | `followerTruncatesConflictingEntriesAndSkipsDuplicates`, `StateMachineTest.applyAndReplayIgnoreNoopEntries` | PASS |
| Read behavior matches stated guarantee | Local read is local (may lag on a follower); `?consistent=true` uses ReadIndex | `readIndexWaitsForNoopToCommitBeforeItAnswers`, `readIndexIsNotAnsweredWithoutMajorityAndFailsWhenLeaderStepsDown`, `singleNodeLeaderServesConsistentRead`, real cluster tests 2 and 6 | PASS |

### E. Fault tolerance

| Check | Result | Verified by | Status |
| --- | --- | --- | --- |
| Leader shutdown and re-election | Works | `ClusterIntegrationTest.leaderFailoverKeepsCommittedDataAndOldLeaderCatchesUp`, real cluster test 4 | PASS |
| Follower shutdown | Works (majority stays) | `leaderStaysLeaderWithOnePeerDownAsLongAsMajorityReplies`, `concurrentClientRequestsAllCommitOnceAndConverge` | PASS |
| Follower restart and synchronization | Works | Real cluster test 5 and post-snapshot restart | PASS |
| Simultaneous node failures / quorum loss | Writes and consistent reads return 503, no entry is added; recovery restores service | `quorumLossBlocksWritesAndRecoveryRestoresService`, real cluster test 6 | PASS |
| Temporary communication failures | Only process stop/start was tested; no artificial packet loss or slow-link test | — | NOT TESTED |
| Node recovery | Works | Real cluster test 5, 6 | PASS |
| Higher-term discovery | Works | `oldLeaderStepsDownOnHigherTermAppendEntries`, `rejectedVoteRequestStillSavesHigherTermBeforeReply` | PASS |
| Split-vote scenario (unit) | Candidate retries with a higher term | Covered by unit test | PASS (unit) | `candidateWithoutMajorityStaysCandidateAndRetriesWithNewTerm` |
| Split-vote scenario in a real cluster | Candidate retries with a higher term | Not reproduced on demand in the real cluster | NOT TESTED | — |
| Majority and minority behavior | Works; one leader at most per term (verified by status polls in every real-cluster wait) | Real cluster tests 1, 4, 6 | PASS |
| Graceful shutdown with waiting writes | Was broken (BUG-2); fixed | `stopFailsPendingWritesSoRequestThreadsDoNotHang` | PASS |

## 7. Issues discovered

Severity: Critical / High / Medium / Low / Info.

| ID | Area | Issue | Root cause | Severity | Status |
| --- | --- | --- | --- | --- | --- |
| BUG-1 | Backend, election timer | A delayed election-timeout task could start an election right after a valid heartbeat had reset the timer. Under concurrent load this produced repeated spurious elections, leader step-downs and failed writes | `resetElectionTimer` cancelled the old `ScheduledFuture`, but a task that had already started waiting for the node lock still ran after the reset | High | Fixed |
| BUG-2 | Backend, shutdown | Pending write futures were never completed when the node stopped; a request thread could wait until its timeout (or hang if timers were already shut down) | `stop()` failed pending reads but not pending writes | Medium | Fixed |
| BUG-3 | Backend, snapshot transfer | When sending a snapshot to a lagging follower, the leader attached `stateMachine.snapshot()` (the current state) with `snapshotIndex` as the index. If later entries were already applied, a follower installing that snapshot got state newer than `snapshotIndex`, which can never be undone by log truncation | Snapshot state was taken from the live state machine instead of the saved snapshot | High | Fixed |
| BUG-4 | Console, cluster status | After a failed poll, the previous good status could stay displayed as current | Query error path kept old data without marking it stale | Medium | Fixed in the earlier audit pass of this review |
| BUG-5 | Console, theming | Muted text tokens did not reach WCAG AA contrast on card and background surfaces | Token values in `globals.css` | Medium | Fixed in the earlier audit pass |
| BUG-6 | Console, accessibility | "Skip to content" link did not move focus to the main region | Main region was not programmatically focusable | Low | Fixed in the earlier audit pass |
| BUG-7 | Console, consensus graph | React Flow nodes and edges were rebuilt on every 1 s poll, causing re-measure and flicker | New objects per poll | Low | Fixed in the earlier audit pass (memo keyed on topology values) |
| BUG-8 | Console, key-value page | Toast tone did not match the outcome for every request type | Tone mapping in the explorer | Low | Fixed in the earlier audit pass |
| BUG-9 | Console, shared pieces | Last-update chip and role badge presentation issues | Found in the earlier audit pass; small display fixes in `last-update.tsx` and `role-badge.tsx` | Low | Fixed in the earlier audit pass |
| BUG-10 | Smoke test | One-shot reads could fail during a normal election or replication delay, causing false test failures | No polling in `api-smoke.mjs` for the leader check and read-after-write | Low | Fixed in the earlier audit pass |
| DOC-1 | Documentation | `ARCHITECTURE.md` still described a Vite dashboard and old wording; `API_CONTRACT.md` said the frontend type lacked `snapshotIndex`; two Java comments referred to old project phases | Docs not updated after the console was rebuilt | Low | Fixed |

No compilation errors, null-pointer crashes, deadlocks or dependency-injection
errors were found. No TODOs, FIXMEs, hardcoded secrets or mock data were found
in `backend/src`, `frontend/src` or `scripts`.

Remaining open issues and risks are listed in section 18.

## 8. Bugs fixed

### BUG-1 — stale election timer starts an election after a late heartbeat

- **Symptom**: During a 200-request, 20-concurrency load test on a 3-process
  cluster, 71-119 of 200 writes failed with HTTP 503 and terms climbed into the
  20s-40s. Node logs showed a node installing a snapshot and immediately
  starting an election, and repeated "no majority contact" step-downs.
- **Root cause**: the timeout task ran on a shared scheduler. If the task had
  already been dequeued and was blocked waiting for the node lock while a
  heartbeat reset the timer, the old task still executed afterwards and started
  an election (incrementing the term) even though a valid heartbeat had just
  arrived.
- **File**: `backend/src/main/java/com/raftdb/raft/RaftNode.java`.
- **Fix**: added `electionEpoch`. `resetElectionTimer` increments the epoch and
  schedules `onElectionTimeout(epoch)`. The task returns at once when
  `epoch != electionEpoch`.
- **Verification**:
  - New test `staleElectionTimerDoesNotStartAnElectionAfterALateHeartbeat`
    (holds the node lock 500 ms across a timer reset with a 300 ms timeout,
    delivers a valid heartbeat from node 2, asserts the node stays FOLLOWER at
    term 1). Passed.
  - Full backend suite: 146 tests, 0 failures.
  - Real 3-process cluster at default settings, two consecutive runs:
    45/45 checks passed each time, 200/200 writes committed each time (details
    in section 13).
- **Residual risk**: host stalls longer than the election timeout can still
  cause legitimate check-quorum step-downs. The default timings are short; see
  section 18.

### BUG-2 — shutdown left pending writes unresolved

- **Symptom**: code inspection showed `stop()` failing pending reads only.
- **Root cause**: missing call in the shutdown path.
- **File**: `RaftNode.java`.
- **Fix**: `stop()` now calls `failAllPendingWrites(new NotLeaderException(-1))`
  before failing reads.
- **Verification**: new test `stopFailsPendingWritesSoRequestThreadsDoNotHang`
  (write timeout 30 s, node stopped immediately after `propose`; the future
  fails within 3 s with `NotLeaderException`, and the entry is not applied).
  Passed; full backend suite passed.

### BUG-3 — snapshot transfer sent state newer than the snapshot index

- **Symptom**: found while reviewing `sendHeartbeats`.
- **Root cause**: `InstallSnapshotRequest` used `stateMachine.snapshot()` and
  `snapshotIndex`. The two only agree when no entry after `snapshotIndex` has
  been applied.
- **Files**: `RaftNode.java`.
- **Fix**: the node keeps `latestSnapshot` (loaded at start, replaced on
  snapshot write and on installed snapshot). When sending a snapshot, the saved
  snapshot's state is used if its index equals `snapshotIndex`; otherwise the
  live state is used as the safe fallback.
- **Verification**: new test
  `leaderSendsSnapshotStateAtSnapshotIndexNotLaterAppliedState` (snapshot at 3
  with `{a,b}`, entry 4 `c` committed and applied, log trimmed to 3; asserts
  the leader sends index 3 with `{a,b}` only). Passed; existing
  `leaderSendsSnapshotToPeerBehindCompactedLog` still passes.

### Earlier console and test fixes (BUG-4 to BUG-10)

Made in the earlier audit pass of this review, each verified then with
`npm run typecheck`, `npm run lint`, `npm run build` and browser checks against
the live cluster. In the final session these checks were re-run on the full
tree and all pass; see section 16 for what was and was not re-verified in the
browser.

Files: `frontend/src/features/cluster/hooks/use-cluster-status.ts`,
`frontend/src/components/shared/last-update.tsx`,
`frontend/src/components/shared/role-badge.tsx`,
`frontend/src/app/globals.css`,
`frontend/src/components/layout/app-shell.tsx`,
`frontend/src/features/consensus/components/topology-flow.tsx`,
`frontend/src/features/kv/components/kv-explorer.tsx`,
`frontend/scripts/api-smoke.mjs`.

### DOC-1 — documentation updated to match the code

- `ARCHITECTURE.md`: console diagram, 503 wording, section 11 rewritten for the
  Next.js console, section 12 links to this report.
- `docs/frontend/API_CONTRACT.md`: `snapshotIndex` note corrected.
- `backend/src/main/java/com/raftdb/config/WebConfig.java` and
  `backend/src/main/java/com/raftdb/rpc/RaftRpcController.java`: stale comments
  corrected (comments only, no behavior change).

## 9. Files modified

Files reviewed: all 35 backend main Java files, `application.properties`,
`pom.xml`, all 14 backend test files, the three scripts, the README, the
architecture and frontend docs, and the frontend source files on the four page
data paths (pages, feature components/hooks/lib, API clients, Zod schemas,
types, layout and shared components, config; 53 `.tsx` and 21 `.ts` files
exist in `frontend/`).

Changes in this review (uncommitted):

| File | Change | Why |
| --- | --- | --- |
| `backend/src/main/java/com/raftdb/raft/RaftNode.java` | `electionEpoch` guard; `latestSnapshot`; fail pending writes on stop | BUG-1, BUG-2, BUG-3 |
| `backend/src/test/java/com/raftdb/raft/RaftNodeTest.java` | 3 new tests (40 → 43) | Cover BUG-1, BUG-2, BUG-3 |
| `backend/src/test/java/com/raftdb/integration/ClusterIntegrationTest.java` | 3 new tests (3 → 6) and two helpers | Real-node quorum loss/recovery, concurrent writes, invalid requests |
| `backend/src/main/java/com/raftdb/config/WebConfig.java` | Comment only | DOC-1 |
| `backend/src/main/java/com/raftdb/rpc/RaftRpcController.java` | Comment only | DOC-1 |
| `scripts/verify-cluster.mjs` | New | Reproducible real 3-process verification and load test |
| `docs/RAFTX_VERIFICATION_REPORT.md` | New | This report |
| `README.md` | Updated | Verified facts, Mermaid diagram, report link, test counts, new limitations |
| `ARCHITECTURE.md` | Updated | DOC-1 |
| `docs/frontend/API_CONTRACT.md` | Updated | DOC-1 |
| `frontend/src/...` (8 files listed in section 8) | Earlier audit fixes | BUG-4 to BUG-10 |
| `frontend/scripts/api-smoke.mjs` | Earlier audit fix (polling) | BUG-10 |

`docs/frontend/BACKEND_ANALYSIS.md`, `FRONTEND_PLAN.md` and
`IMPLEMENTATION_PLAN.md` are historical planning documents and were left
unchanged.

## 10. Build results

| Test | Expected | Actual | Status | Evidence |
| --- | --- | --- | --- | --- |
| Backend test build (`mvn -B test`) | Compile and pass all tests | 146 tests run, 0 failures, 0 errors, 0 skipped; BUILD SUCCESS | PASS | Maven summary, final run 2026-12-27 |
| Backend package (`mvn -B package -DskipTests`) | Jar produced | `backend/target/raftdb-0.1.0.jar`, 20,136,365 bytes, built 11:22 after the last code change | PASS | File listing |
| Frontend typecheck (`npm run typecheck`) | No TypeScript errors | `tsc --noEmit` exited 0 | PASS | Command output |
| Frontend lint (`npm run lint`) | No ESLint errors | `eslint .` exited 0, no output | PASS | Command output |
| Frontend production build (`npm run build`) | Build succeeds | Next.js 16.5.3 compiled in 14.5 s; routes `/`, `/_not-found`, `/consensus`, `/icon.svg`, `/kv`, `/nodes` | PASS | Command output |
| Cluster start script (`bash scripts/start-cluster.sh`) | 3 nodes start, one leader | All 3 nodes up; node 1 LEADER term 8, nodes 2 and 3 FOLLOWER term 8 | PASS | Script output with final jar |
| Cluster stop script (`bash scripts/stop-cluster.sh`) | Nodes stop | "Cluster stopped"; ports closed | PASS | Script output |

## 11. Unit test results

Final `mvn -B test` run (2026-12-27):

| Test class | Tests run | Failures | Errors | Skipped | Time |
| --- | --- | --- | --- | --- | --- |
| `config.NodePropertiesBindingTest` | 2 | 0 | 0 | 0 | 7.9 s |
| `config.NodePropertiesTest` | 6 | 0 | 0 | 0 | 0.1 s |
| `integration.ClusterIntegrationTest` | 6 | 0 | 0 | 0 | 31.2 s |
| `kv.KvControllerTest` | 6 | 0 | 0 | 0 | 0.5 s |
| `raft.RaftLogTest` | 14 | 0 | 0 | 0 | 0.2 s |
| `raft.RaftNodeTest` | 43 | 0 | 0 | 0 | 32.8 s |
| `raft.StateMachineTest` | 10 | 0 | 0 | 0 | 0.1 s |
| `rpc.PeerClientTest` | 7 | 0 | 0 | 0 | 1.6 s |
| `rpc.RaftRpcControllerTest` | 10 | 0 | 0 | 0 | 2.9 s |
| `status.StatusControllerTest` | 2 | 0 | 0 | 0 | 2.0 s |
| `storage.LogStoreTest` | 18 | 0 | 0 | 0 | 0.6 s |
| `storage.MetadataStoreTest` | 7 | 0 | 0 | 0 | 0.2 s |
| `storage.SnapshotStoreTest` | 7 | 0 | 0 | 0 | 0.1 s |
| `storage.StateMachineStoreTest` | 8 | 0 | 0 | 0 | 0.4 s |
| **Total** | **146** | **0** | **0** | **0** | about 82 s |

Coverage of the 22 requested test topics (unit tests unless noted):

| # | Topic | Test(s) | Status |
| --- | --- | --- | --- |
| 1 | Initial node state | `Restart*` tests in `RaftNodeTest`, `StateMachineTest.startsEmptyWhenNoStateFileExists`, real cluster test 1 | PASS |
| 2 | Election timeout | `candidateWithoutMajorityStaysCandidateAndRetriesWithNewTerm`, `staleElectionTimerDoesNotStartAnElectionAfterALateHeartbeat` | PASS |
| 3 | Candidate term increment | `candidateBecomesLeaderWithAllVotes`, `candidateWithoutMajorityStaysCandidateAndRetriesWithNewTerm` | PASS |
| 4 | Vote granting and rejection | `grantsOnlyOneVotePerTermButRepeatsForTheSameCandidate`, `rejectsVoteRequestWithOlderTerm`, `rejectsCandidateWhoseLogIsBehind`, `grantsVoteAndSavesTermAndVoteBeforeReply` | PASS |
| 5 | Majority calculation | `candidateNeedsOnlyMajoritySoOneVoteIsEnough`, `candidateWithoutMajorityStaysCandidateAndRetriesWithNewTerm` | PASS |
| 6 | Leader election | `candidateBecomesLeaderWithAllVotes`, `threeNodesElectOneLeaderAndCommitAWrite` | PASS |
| 7 | Higher-term step-down | `oldLeaderStepsDownOnHigherTermAppendEntries`, `oldLeaderStepsDownWhenHeartbeatReplyHasHigherTerm`, `higherTermRequestMakesCandidateStepDown` | PASS |
| 8 | Heartbeat processing | `leaderSendsPeriodicHeartbeatsAndUpdatesMatchIndex`, `followerStaysFollowerWhileHeartbeatsArrive`, `heartbeatRejectionsGiveConflictHint` | PASS |
| 9 | AppendEntries validation | `appendEntriesWithOlderTermIsRejectedAndIgnored`, `rejectedAppendEntriesStillSavesHigherTermBeforeReply`, `heartbeatRejectionsGiveConflictHint` | PASS |
| 10 | Successful log replication | `leaderReplicatesEntryCommitsAndAppliesIt`, `followerAppendsEntriesAndAppliesCommittedOnes`, `leaderSendsPeriodicHeartbeatsAndUpdatesMatchIndex` | PASS |
| 11 | Conflicting log handling | `followerTruncatesConflictingEntriesAndSkipsDuplicates`, `leaderBacktracksNextIndexForFollowerWithShorterLog`, `RaftLogTest` truncate/merge tests | PASS |
| 12 | Commit index advancement | `leaderReplicatesEntryCommitsAndAppliesIt`, `leaderNoopEntryCommitsOlderTermEntries`, `writeTimesOutWhenNoMajorityAcceptsTheEntry` | PASS |
| 13 | State machine application | `StateMachineTest` (10 tests), `followerAppendsEntriesAndAppliesCommittedOnes` | PASS |
| 14 | Key insertion | `StateMachineTest.applyPutStoresAndSavesTheValue`, `KvControllerTest.singleNodeLeaderCommitsPutDeleteAndServesGet` | PASS |
| 15 | Key retrieval | `KvControllerTest.singleNodeLeaderCommitsPutDeleteAndServesGet`, `singleNodeLeaderServesConsistentRead`, `followerForwardsConsistentReadToLeader` | PASS |
| 16 | Key update | `StateMachineTest.applyPutOverwritesPreviousValue` | PASS |
| 17 | Key deletion | `StateMachineTest.applyDeleteRemovesTheKey`, `deleteOfMissingKeyDoesNothing`, `KvControllerTest.singleNodeLeaderCommitsPutDeleteAndServesGet` | PASS |
| 18 | Invalid API requests | `KvControllerTest` validation asserts, `ClusterIntegrationTest.invalidRequestsGetClearErrorsAndChangeNoState`, real cluster test 7 | PASS |
| 19 | Follower write behavior | `proposeOnFollowerThrowsNotLeaderException`, `followerForwardsPutAndDeleteToLeader`, `followerWithoutKnownLeaderReturns503`, `failedForwardReturns503` | PASS |
| 20 | Node restart | `restartRebuildsStateFromLogAndDropsStaleStateFile`, `restartRestoresStateFromSnapshotThenCommittedLogEntries`, `voteSurvivesRestart`, `restartRecoversWhenAnInstalledSnapshotIsAheadOfSavedMetadata` | PASS |
| 21 | Concurrent client requests | `concurrentClientRequestsAllCommitOnceAndConverge`, real cluster test 8 | PASS |
| 22 | Leader failure and re-election | `leaderFailoverKeepsCommittedDataAndOldLeaderCatchesUp`, real cluster test 4 | PASS |

## 12. Integration test results

`ClusterIntegrationTest` starts three real Spring Boot nodes on free ports with
short test timings (heartbeat 100 ms, election 1000-1500 ms, RPC 500 ms, write
5000 ms) and real HTTP calls. Final run: 6 tests, 0 failures, 31-43 s.

| Test | Expected | Actual | Status | Evidence |
| --- | --- | --- | --- | --- |
| `threeNodesElectOneLeaderAndCommitAWrite` | One leader, a forwarded write commits, all nodes agree | Passed | PASS | Maven result |
| `leaderFailoverKeepsCommittedDataAndOldLeaderCatchesUp` | New leader elected, committed data kept, old leader catches up | Passed | PASS | Maven result |
| `snapshotsTrimLogsAndRestartedNodesRestoreFromThem` | Snapshot written, logs trimmed, restart restores snapshot and later entries | Passed | PASS | Maven result |
| `quorumLossBlocksWritesAndRecoveryRestoresService` | With two nodes stopped: PUT and consistent GET return 503, no log entry added, local GET still works; after one node starts: leader elected, write commits, refused write absent | Passed | PASS | Maven result |
| `concurrentClientRequestsAllCommitOnceAndConverge` | Concurrent writes through mixed nodes commit once with unique indexes; all nodes reach the same last/commit index | Passed | PASS | Maven result |
| `invalidRequestsGetClearErrorsAndChangeNoState` | Malformed JSON, missing value, blank key, bad `consistent` parameter, missing RPC fields, GET on RPC endpoint return 400/404/405 with messages; no log growth | Passed | PASS | Maven result |
| `npm run test:smoke` against a 3-node cluster started with `scripts/start-cluster.sh` on the final jar | 10 real HTTP checks | 10 passed, 0 failed | PASS | Command output |

## 13. Multi-node cluster verification

Tool: `scripts/verify-cluster.mjs`. It starts three separate `java -jar
backend/target/raftdb-0.1.0.jar` processes on ports 8081-8083 with fresh data
in `backend/target/verify/node-<id>`, snapshot interval 10 (so snapshots and
log trimming happen during the run), default Raft timings unless
`RAFT_EXTRA_ARGS` is set. It waits for one stable leader by polling `/status`,
runs 8 test groups plus a post-snapshot restart, prints one `PASS`/`FAIL` line
per check, and kills all nodes at the end. It exits non-zero on any failure.

### Final results (after the BUG-1 fix, default timings)

Two consecutive runs on 2026-12-27 with the rebuilt jar (`real-cluster-result-fixed.txt`
and `real-cluster-result-fixed2.txt` in `backend/target/verify/`):

| Test | Expected | Actual | Status | Evidence |
| --- | --- | --- | --- | --- |
| 1. Cluster startup | 3 nodes answer, one stable leader, no-op committed, followers agree | Run 1: leader node 2 term 8 (recheck same); run 2: one leader, followers of the same term | PASS | 3 checks each run |
| 2. Write and read | 5 PUTs via leader/followers with unique indexes, consistent reads on all 3, DELETE then 404 | All 5 writes HTTP 200 with consecutive indexes; consistent reads returned values on all nodes; delete committed, read 404 | PASS | 5 checks each run |
| 3. Replication | Same `lastLogIndex` and `commitIndex` on all 3, local reads match, files on disk | All 3 nodes agreed; `meta.properties`, `log.jsonl`, `state.json` present and readable | PASS | 4 checks each run |
| 4. Leader failure | Remaining majority elects higher-term leader; write commits | New leader in higher term; write HTTP 200; consistent read via the other live node returned the value | PASS | 3 checks each run |
| 5. Node recovery | Stopped old leader restarts, becomes follower, catches up, serves data; term/vote persisted | Rejoined as FOLLOWER, same last/commit index as leader, served failover key | PASS | 3 checks each run |
| 6. Majority failure and recovery | With 2 of 3 nodes down: PUT and consistent GET return 503, no log growth, local GET works; after recovery leader elected, write commits, refused write absent, all nodes agree | HTTP 503 with message; lastLogIndex and commitIndex unchanged; local read HTTP 200; after one node returned, leader elected and write HTTP 200; refused key 404; all 3 nodes agreed | PASS | 9 checks each run |
| 7. Invalid operations | 400/404/405 with clear messages, no log growth; follower write forwarded | 8 invalid requests rejected with 400/404/405; follower PUT forwarded and committed; log grew by 1 (the forwarded write only) | PASS | 10 checks each run |
| 8a. 200 concurrent PUTs, 20 at once, mixed nodes | All 200 succeed, each with a unique log index | 200/200 succeeded, 200 unique indexes | PASS | Run 1: 6,572 ms, 30 req/s, avg 632 ms, p50 595.4 ms, p95 1,169.4 ms, max 1,528 ms. Run 2: 6,694 ms, 30 req/s, avg 654 ms, p50 579.8 ms, p95 1,545.5 ms, max 2,167 ms |
| 8b. Convergence after load | Same `lastLogIndex` and `commitIndex` on all 3 | All 3 nodes equal, with snapshots at 195-212 | PASS | Status polls |
| 8c. 100 concurrent reads (50 local, 50 consistent) | 100/100 return the right values | 100/100 | PASS | Script check |
| 8d. Sampled load keys on every node | Values correct on all 3 nodes | Passed | PASS | Script check |
| 8e. Snapshots | Snapshots taken, logs trimmed, `snapshot.json` on every node (interval 10) | Snapshot indexes 195-212; `snapshot.json` present on all 3 | PASS | 2 checks each run |
| Extra: restart after snapshots | Restarted node restores snapshot + log state and serves snapshot-covered and old keys | Restored with snapshot index, later entries replayed; `load-10` and `key0` both HTTP 200 | PASS | 2 checks each run |
| **Run summary** | 45 checks | **45 passed, 0 failed** in both runs | PASS | Script exit code 0 |

Election activity in these runs (node log line counts over the whole run,
including the deliberate leader kill and restarts): run 1: 8 / 18 / 6
"started election" lines and 0 / 1 / 1 "no majority contact" step-downs on
nodes 1 / 2 / 3; run 2: 19 / 5 / 6 elections and 1 / 0 / 0 step-downs. These
include the expected elections after the leader was stopped and after nodes
were restarted. No election churn occurred during the load phase.

### Load test details (small, local, not a benchmark)

- 200 PUT requests, 20 concurrent clients, round-robin over the three nodes
  (2/3 of them sent to followers and forwarded).
- 100 concurrent reads: 50 local, 50 consistent, all 100 passed in both runs.
- Measured on the shared laptop with the load generator, three JVMs, and in
  earlier runs the Next.js server on the same machine.
- These numbers show that the project works under a light concurrent load on
  this machine. They are not throughput or latency claims for other hardware.

### Earlier runs, kept for transparency

| Run | Jar | Timings | Result | Load line |
| --- | --- | --- | --- | --- |
| Run A (earlier audit, before the snapshot/stop/timer fixes) | earlier jar | default | 45/45 passed | 200/200 ok, 6,639 ms, 30 req/s, avg 650 ms, p50 621 ms, p95 1,017.6 ms, max 1,110 ms |
| Run B | after snapshot/stop fixes | default | 40/45: Test 8 failed | 129/200 ok, 71 failed, 11,419 ms, avg 1,120 ms, p50 312.3 ms, p95 4,743.9 ms, max 5,101 ms |
| Run C | after snapshot/stop fixes | tolerant: election 1000-1500 ms, RPC 500 ms, write 5000 ms | 41/45: Test 8 failed | 81/200 ok, 119 failed (HTTP 503 "Could not forward write to leader node 2"), 7,628 ms, avg 731 ms, p50 395.5 ms, p95 2,425.1 ms, max 3,373 ms |
| Run D | after snapshot/stop fixes | default | 41/45: Test 8 failed | 126/200 ok, 74 failed (HTTP 503 forward error), 5,186 ms, avg 503 ms, p50 548.8 ms, p95 935.4 ms, max 1,418 ms |
| Runs E and F (final) | after the BUG-1 timer fix | default | 45/45 passed twice | 200/200 ok in both; see table above |

What the failing runs showed:

- Failures were availability failures (HTTP 503 on writes during leader
  changes), not data corruption. In every run all three nodes converged to the
  same `lastLogIndex` and `commitIndex`, every successful write got a unique
  index, and the refused writes never appeared.
- Node logs from Run D showed the BUG-1 pattern: a follower installed snapshot
  76 from the leader at 11:15:17.223 and started an election for term 22 at
  11:15:17.235; the leader saw term 22 twelve milliseconds later and stepped
  down.
- A disk micro-benchmark on the same machine (100 iterations each) measured
  atomic write + fsync + rename at avg 2.2 ms (p50 2.1, p95 2.5) and log append
  + fsync at avg 1.1 ms. Disk sync was not the bottleneck; host scheduling
  stalls plus the stale-timer bug were.
- After the BUG-1 fix, the load phase no longer triggered leader changes in
  either final run.

## 14. Fault-tolerance test results

The same scenarios as section 13, collected here by failure type. Every row is
from an executed run (final runs unless stated).

| Test | Expected | Actual | Status | Evidence |
| --- | --- | --- | --- | --- |
| Leader shutdown (kill process) | Remaining two nodes elect a new leader in a higher term; write to it commits | Passed in both final runs and in Tests 4 of every run | PASS | `verify-cluster.mjs` test 4; `ClusterIntegrationTest.leaderFailover...` |
| Leader re-election | Exactly one leader per term | Observed in every wait (script requires exactly one LEADER among live nodes) | PASS | Status polls |
| Follower shutdown | Leader keeps majority and continues committing | Passed | PASS | `concurrentClientRequestsAllCommitOnceAndConverge` (stops followers), `leaderStaysLeaderWithOnePeerDownAsLongAsMajorityReplies` |
| Follower restart and synchronization | Restarted node catches up and serves committed data | Passed | PASS | Real cluster test 5, post-snapshot restart |
| Old leader restart | Rejoins as follower of the current leader and matches its log | Passed in both final runs (in an earlier slow-start run the old leader briefly started elections under host stalls; the check was made to accept any current leader) | PASS | Real cluster test 5 |
| Simultaneous node failures (2 of 3 down) | No writes or consistent reads commit; 503 returned; local reads still serve committed data | Passed; no entry added; commit index unchanged | PASS | Real cluster test 6; `ClusterIntegrationTest.quorumLoss...` |
| Cluster recovery after quorum loss | Leader elected after a node returns; writes commit; previously refused write is absent | Passed | PASS | Real cluster test 6 |
| Term and vote persist across restart | Same term or higher, vote consistent with metadata | Passed | PASS | Real cluster test 5; `voteSurvivesRestart` |
| Node crash during shutdown with waiting writes (unit) | Waiting request does not hang | Fixed (BUG-2) and unit-tested | PASS (unit) | `stopFailsPendingWritesSoRequestThreadsDoNotHang` |
| Node shutdown with an HTTP write waiting (real cluster) | HTTP request fails promptly instead of hanging | Not exercised in the real-cluster script | NOT TESTED | — |
| Snapshot transfer to a lagging/restarted follower | Follower receives snapshot, then later entries; state consistent | Passed (nodes restarted behind the leader in Test 6 and extras; snapshot installs logged) | PASS | Node logs "installed snapshot at index ..."; test extras |
| Network partition / packet loss / slow link | Majority and minority behavior | Not simulated: the script only stops and starts processes | — | — | NOT TESTED |
| Split vote in a real 3-node cluster | Candidate retries with higher term | Not reproduced on demand in the real cluster (unit test covers it) | — | — | NOT TESTED |
| Disk full or write failure during persistence | Startup/write refuses safely | Not simulated; ordering (write to disk before reply/commit) is covered by unit tests | — | — | NOT TESTED |

## 15. API verification

Executed against real 3-node clusters (smoke test, `verify-cluster.mjs` and
unit tests).

| Test | Expected | Actual | Status | Evidence |
| --- | --- | --- | --- | --- |
| `GET /status` on every node | JSON with nodeId, host, port, dataDir, role, currentTerm, votedFor, leaderId, lastLogIndex, commitIndex, snapshotIndex, lastHeartbeatTime, uptimeMs, peers[] | Returned as specified; `matchIndex`/`nextIndex` are -1 on non-leaders | PASS | Smoke checks 1-3; Node status dump |
| One leader reported among reachable nodes | Exactly one LEADER | Confirmed in every run | PASS | Smoke check "Exactly one reachable node reports LEADER"; cluster script |
| `PUT /kv/{key}` via leader | HTTP 200 `{"index":N,"term":T}`, entry committed | HTTP 200 with index and term; value readable | PASS | Smoke; KV controller tests; real cluster test 2 |
| `PUT` via follower | Forwarded to leader and committed | HTTP 200, same unique index range as leader writes | PASS | Smoke check 5; real cluster test 2; `followerForwardsPutAndDeleteToLeader` |
| `PUT` without a JSON body | HTTP 400 | HTTP 400 | PASS | Smoke check 8 |
| `PUT` malformed JSON / missing value / blank key | HTTP 400 with clear message | 400 with `error` text (`PUT needs a JSON body with a value`, `Key must not be blank`) | PASS | Real cluster test 7; `KvControllerTest` |
| `GET /kv/{key}` local | 200 with value or 404 | 200 on all nodes after commit; 404 for absent key (`Key not found`) | PASS | Smoke check 7; real cluster test 3 |
| `GET /kv/{key}?consistent=true` via follower | Linearizable read, forwarded if needed | 200 with committed value; 404 after delete | PASS | Smoke checks 6, 10; real cluster tests 2, 3 |
| `GET` with bad `consistent` value | HTTP 400 | HTTP 400 | PASS | Real cluster test 7 |
| `DELETE /kv/{key}` via follower | Committed, entry added; deleting a missing key also commits | HTTP 200 `{"index":N,"term":T}`; 404 afterwards | PASS | Smoke check 9; real cluster test 2 |
| Cluster status, leader, replication info via REST | Available from `/status` (no separate cluster endpoint) | Peers, matchIndex, nextIndex, role, term, commit/snapshot indexes present | PASS | `/status` output |
| Health-check endpoint | Separate endpoint | Does not exist; `/status` is the only status call | NOT IMPLEMENTED | API contract and controllers |
| Leader redirect (HTTP 3xx) | Redirect with Location | Not used; forwarding is server-side proxying returning the leader's status/body | NOT IMPLEMENTED | `KvController` |
| Internal `POST /raft/*` with missing fields | HTTP 400 | HTTP 400 | PASS | Real cluster test 7; `RaftRpcControllerTest` |
| `GET` on an internal RPC endpoint | HTTP 405 | HTTP 405 | PASS | Real cluster test 7 |
| Write without quorum | HTTP 503, clear error, no entry | HTTP 503 `{"leaderId":-1,"error":"This node is not the leader and no leader is known yet"}` (or forward error); no log growth | PASS | Real cluster test 6; `ClusterIntegrationTest.quorumLoss...` |
| Forward failure to leader | HTTP 503 with message | HTTP 503 `Could not forward write to leader node N` (observed in failing load runs) | PASS | `KvControllerTest.failedForwardReturns503`, Run C/D evidence |
| Forward when follower knows no leader | HTTP 503 | HTTP 503 | PASS | `followerWithoutKnownLeaderReturns503` |
| Rejected requests do not change state | No log entries added | Log grew by exactly the forwarded write only | PASS | Real cluster test 7 |
| Unexpected server error (500) path | Defined error body | Not triggered in any test | — | — | NOT TESTED |

## 16. Frontend verification

Checks executed on the final tree:

| Test | Expected | Actual | Status | Evidence |
| --- | --- | --- | --- | --- |
| Typecheck, lint, production build | Clean | All passed (section 10) | PASS | Command output |
| Console pages load with live data | `/`, `/kv`, `/nodes`, `/consensus` show real node data | `/` showed "3 / 3" reachable, Leader Node 2 at term 8, commit index 3; node cards with role, heartbeat, term, vote, log, commit, snapshot, uptime, data folder | PASS | Accessibility snapshot of the live page |
| KV page: PUT through a follower | Real PUT request, 200, result panel and toast | Driven with DOM input/click on the live page: `PUT /kv/review-key` → HTTP 200, 76 ms, body `{"index":4,"term":8}`; toast `Saved "review-key"`; session history row added | PASS | Page text and toast text after the action |
| KV page: consistent read | Real GET with `?consistent=true`, 200 with value | `Found "review-key"`, HTTP 200, 30 ms, body `{"key":"review-key","value":"review-value"}` | PASS | Result panel text |
| KV page: delete with confirmation | Dialog text names node and explains effect; DELETE commits; 404 afterwards on all nodes | Dialog text matched; DELETE → HTTP 200 index 5 term 8, 69 ms; all 3 nodes returned 404 local and consistent afterwards | PASS | Dialog text, result panel, toast, curl on all nodes |
| KV page: form validation (blank key, `/` in key), disabled buttons while pending, error toasts | Inline errors, disabled states, error tone | Not re-exercised in the browser in the final session | NOT TESTED | Code path reviewed in earlier audit |
| Nodes page | Table of 3 nodes, detail sheet with identity/Raft state/peers, focus moves to Close | 3 rows with real values (`localhost:8081-8083`, FOLLOWER/LEADER/FOLLOWER, term 8, leader Node 2); detail sheet opened with Close focused | PASS | Page text and focus check |
| Consensus page: role/term cards, vote table, progress bars | Show live values from `/status` | Rendered with live data (3 nodes, term 8, roles and votes) | PASS | Page text from the live page |
| Consensus page: topology nodes | 3 configured node boxes | 3 React Flow node elements at leader/two-follower positions | PASS | DOM check: 3 `.react-flow__node` elements with data-id node-1/2/3 |
| Consensus page: topology leader-to-peer edges and fit view | 2 edges labelled with match index and lag, graph fitted to view | 0 edge elements and no fit transform. The preview tab reported `visibilityState: "hidden"` and a `ResizeObserver` on the React Flow container never fired within 2 s, so React Flow did not measure/connect the graph | BLOCKED | DOM check; ResizeObserver probe returned `fired: false, vis: hidden` |
| Real mouse/keyboard input in the browser preview | Real clicks and keys reach the page | The preview tab stays hidden (`document.hasFocus()` false); real clicks/keys produced no events. KV actions were therefore executed by calling DOM handlers (`input` events, button `click()`), which run the same React code and real HTTP requests | BLOCKED | `visibilityState: "hidden"`, no network activity from real clicks |
| Topology edges and fit view visual check | 2 leader-to-peer edges labelled with match index and lag, graph fitted | Could not be checked because of the hidden-tab ResizeObserver limit above | BLOCKED | DOM check |
| Slow API/timeout browser states, repeated-click behavior | Proper pending/error UI | Not exercised in the browser in the final session | NOT TESTED | — |
| Dark/light theme, responsive layouts, keyboard navigation, empty/offline states | Work in a visible browser | Verified in the earlier audit pass (browser run), not re-run in the final hidden preview tab | NOT TESTED (this session) | Earlier audit browser checks |
| Console API base URLs | Real node endpoints only | Network log showed `GET http://localhost:8081/status`, `:8082/status`, `:8083/status` returning 200; KV actions hit the same hosts; no mock data | PASS | Browser network log, page text "Live data from configured nodes. No sample data." |
| Console errors | No errors | Only console messages were two Next.js CSS preload warnings; no page errors | PASS | Browser console log |

Note on live polling: in the hidden preview tab the 1 s polling does not run
(browsers pause timers for hidden pages), so the "Last update" time and
heartbeat ages on the captured pages were older than 1 s. Polling in a visible
tab was verified in the earlier audit pass and is not re-claimed here.

## 17. Security observations

| Test | Expected | Actual | Status | Evidence |
| --- | --- | --- | --- | --- |
| No exposed secrets or credentials | None in the repository | No passwords, tokens or API keys in `backend/src`, `frontend/src`, resources or scripts; no environment secrets needed | PASS | Content search |
| Input validation | Bad input rejected before touching the log | Blank keys, missing value, malformed JSON, bad query parameter, invalid RPC fields rejected with 400 and no state change | PASS | Unit, integration and real-cluster tests |
| No unsafe deserialization | Typed JSON binding with validation | Jackson binding to records with validation in constructors and Spring validation; no polymorphic typing or native Java serialization | PASS | Code review; RPC 400 tests |
| TLS | Encrypted node and client traffic | Not implemented; all HTTP plaintext | NOT IMPLEMENTED | `application.properties`, `PeerClient` |
| Authentication and authorization | Access control | Not implemented; every endpoint is open to anyone who can reach the port | NOT IMPLEMENTED | Controllers |
| Internal `/raft/*` endpoints | Only peers can call them | Open POST endpoints; a malformed RPC is rejected with 400, but a local caller can send a valid-looking `AppendEntries`/`RequestVote` with a very high term and disrupt the cluster. The console never calls them | NOT IMPLEMENTED | `RaftRpcController`, real cluster test 7 |
| CORS | Only the console origin | `allowedOriginPatterns("http://localhost:*", "http://127.0.0.1:*")` for `/**` (all endpoints, including `/raft/*`); credentials not allowed. Any web page served from localhost can call the API from the user's browser | NOT IMPLEMENTED | `WebConfig.java` |
| Network exposure | Local-only by default | Nodes bind to the Spring Boot default (all interfaces) on 8081-8083; no firewall or auth. Safe only on a trusted machine/network | NOT IMPLEMENTED | Node startup logs, config |
| Sensitive data in logs | No secrets or values | Logs contain node state, indexes, terms and error messages; no key values or credentials | PASS | Node logs reviewed |
| Dependency vulnerability scan | Run an advisory scan | No scanner or online advisory database was used in this review | NOT TESTED | — |
| Error replies observed in tests (400/404/405/503) | Short JSON error, no stack traces | Short JSON `error` messages, no stack traces | PASS | API responses in tests 6, 7 and the smoke test |
| Unexpected server error (500) body | No stack traces disclosed | Not triggered in any test | NOT TESTED | — |

Summary: the project is suitable for local learning and demos. It is not safe
to expose on a shared or public network without authentication, TLS and
restricting the internal RPC endpoints.

## 18. Known limitations

Correctness and availability:

- **Default timings are short** (heartbeat 150 ms, election timeout 500-800 ms,
  RPC timeout 300 ms). On a slow or stalled host a leader can lose majority
  contact and step down, and concurrent writes can get HTTP 503. After the
  BUG-1 fix this did not happen during the final two load runs, but it remains
  possible on a heavily loaded machine. Raising the three timeouts together
  reduces it (`RAFT_EXTRA_ARGS` in `scripts/verify-cluster.mjs`).
- **Writes have no idempotency key.** A 503 "Write timed out before commit" (or
  a dropped reply) does not prove the entry was not committed. The console
  never retries automatically; a manual retry can create a second entry.
- **Local reads can be stale.** Only `?consistent=true` uses ReadIndex.
- **Membership is fixed** in `node.peers` at startup. Changing it requires
  restarting nodes with new arguments; there is no reconfiguration protocol.
- **Single-message snapshots.** The whole state travels in one JSON
  `InstallSnapshot` request, so `node.raft.rpc-timeout-ms` limits practical
  state size. There is no chunking or streaming.
- **No artificial network partition testing**, no disk-failure or disk-full
  testing, and no split-vote reproduction in the real cluster.

Performance and persistence:

- `state.json` is rewritten (temp file, fsync, rename) on **every** applied
  entry, and snapshots rewrite the whole state. Each apply therefore costs O(state
  size) disk work on the single node lock. Fine for small datasets (the load
  test used 200 keys); not measured at scale.
- Files are fsynced, but the containing directory is not fsynced after a
  rename, so a sudden power loss can lose the last file replacement. Commit
  index and replies still happen only after the fsync of the file itself.
- Disk writes and peer RPCs run while the node's global lock is held, which
  serializes client requests on a node. This is simple and correct but limits
  throughput.

Security:

- No TLS, no authentication, open `/raft/*` endpoints, CORS for any localhost
  port, nodes bind to all interfaces, no rate or size limits. See section 17.

Missing functionality:

- No key listing or scan, no log viewer or log API, no metrics, no separate
  health endpoint, no node control API, no push updates.

Testing and tooling gaps:

- No frontend unit or end-to-end test runner; the console is checked by
  typecheck, lint, build, the API smoke test and manual/browser checks.
- Topology edges/fit view and slow-request browser states were not verified in
  the final session (section 16).
- The load test is small (200 writes, 20 clients, one laptop) and is not a
  benchmark; no throughput or scalability claim is made.
- Dependency vulnerability scanning was not run.

## 19. Reproduction commands

Run from the project root (Git Bash on Windows or any bash). Add Node to PATH
if needed, for example `export PATH="/c/Users/91888/tools/node:$PATH"`.

```bash
# 1. Build the backend jar and run all backend tests
cd backend
mvn -B test
mvn -B package -DskipTests
cd ..

# 2. Frontend checks and production build
cd frontend
npm install
npm run typecheck
npm run lint
npm run build
cd ..

# 3. Start a 3-node cluster (needs the jar), then run the API smoke test
bash scripts/start-cluster.sh
cd frontend && npm run test:smoke && cd ..
#    Optional: run the console against the cluster
cd frontend && npm run start          # http://127.0.0.1:3000
#    Stop the cluster when done
bash scripts/stop-cluster.sh

# 4. Real 3-process verification with load test (starts and stops its own nodes on 8081-8083)
node scripts/verify-cluster.mjs
#    With timeouts that tolerate host stalls:
RAFT_EXTRA_ARGS="--node.raft.election-timeout-min-ms=1000 --node.raft.election-timeout-max-ms=1500 --node.raft.rpc-timeout-ms=500 --node.raft.write-timeout-ms=5000" \
  node scripts/verify-cluster.mjs

# 5. Start nodes by hand (one terminal per node)
java -jar backend/target/raftdb-0.1.0.jar --node.id=1 --node.port=8081 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
java -jar backend/target/raftdb-0.1.0.jar --node.id=2 --node.port=8082 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
java -jar backend/target/raftdb-0.1.0.jar --node.id=3 --node.port=8083 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
```

`scripts/verify-cluster.mjs` uses `backend/target/verify/` for its data and
logs and leaves those files for inspection. Delete `data/` and `logs/` in the
project root to reset a cluster started with `start-cluster.sh`.

## 20. Final engineering assessment

- **What is solid**: Raft leader election, log replication with conflict
  handling, majority commit, ReadIndex consistent reads, persistence and replay,
  snapshots with log compaction and snapshot installation, HTTP forwarding, and
  clear error replies. These are covered by 146 automated tests, including
  three real-node Spring integration tests and a 3-process verification script,
  and the final two real-cluster runs passed all 45 checks with 200/200
  concurrent writes committed.
- **What the review changed**: three real backend correctness bugs were found
  and fixed (stale election timer causing election churn under load, unresolved
  pending writes on shutdown, snapshot state newer than the snapshot index),
  each with a new regression test. The timer fix is the difference between the
  40-41/45 runs with repeated leader changes and the 45/45 runs with none during
  the load phase. Documentation was corrected to match the code.
- **What was not verified**: real network partitions, disk failures, dependency
  vulnerability scanning, large state and heavy load, and in this final session
  the topology edges/fit view and real mouse/keyboard input in a visible
  browser (the preview tab was hidden). These are listed in sections 14, 16
  and 18 rather than claimed.
- **Production readiness**: no. It lacks authentication, TLS, dynamic
  membership, write idempotency and multi-host deployment tooling, and several
  behaviors are unverified under real faults. It is a working single-machine
  distributed system for learning and demonstration.
- **Suited for a portfolio repository**: yes, provided the README and this
  report are kept with it, and any resume or interview claims stay within what
  is listed in sections 11-16 (for example: three-node Raft cluster with leader
  election, log replication, snapshots and ReadIndex reads; 146 backend tests;
  verified leader failover, quorum loss and concurrent-write behavior on a
  local 3-process cluster).
