# RaftX Benchmark Debugging and Verification Report

Date: 2026-12-30
Scope: `/benchmark` page, benchmark engine, configuration, metrics, charts and live verification against the 3-node RaftX cluster.

## Summary

The benchmark feature was audited end to end and repaired without adding a
duplicate backend benchmark API or changing Raft consensus. Benchmarks now issue
real HTTP requests through the existing `/kv` endpoints (consistent reads use
`GET /kv/{key}?consistent=true` / ReadIndex; writes use `PUT /kv/{key}` through
Raft consensus), isolate keys under a per-run `bk_<runId>_<slot>` prefix, show
live progress and charts, account accurately for failures/cancellations/timeouts
and expose only measured metrics (or `—` / an explicit message when a metric is
unavailable).

## Root causes found

1. **Read-only benchmarks were impossible.**
   `countWrites()` always returned at least 1 write, even when the read/write
   ratio was `0`. With all-read plans, key generation could also divide by zero
   or target keys that were never written (404 responses).
2. **Mixed benchmarks raced reads against writes.**
   Reads were issued without seeding keys first, so reads in the same run as
   their writes could get spurious 404s even though the workload itself was
   valid.
3. **Configuration validation was incomplete.**
   Key size was missing from the configuration and UI, limits were not enforced
   for all numeric fields (integers/bounds), and some invalid inputs could reach
   the engine.
4. **Execution used chunks/barriers and materialized all tasks.**
   Concurrency was not a true continuous worker pool, and request creation was
   not bounded for large workloads. Stop responsiveness was limited to chunk
   boundaries.
5. **No per-request timeout or leader failover.**
   A hung request could block forever. The engine cached one node URL and never
   rediscovered the leader after a leader failure or 5xx/transport error.
6. **Run lifecycle and UI state were incomplete.**
   Results were only set at the very end, so progress and charts did not update
   live. Running, completed, cancelled, duration-exceeded and setup-failed runs
   were not clearly distinguished; Reset could be triggered during a run and
   duplicate Start clicks were possible.
7. **Metrics were incomplete or misleading.**
   Min/max latency, success/error rate, timeout count, success-only throughput,
   and cancelled/unattempted accounting were missing. Empty/unavailable values
   were rendered as `0`, and per-method averages could be `NaN`/undefined.
8. **Replication delay was unreliable.**
   Delays were derived from arbitrary commit/sync pairings over the whole event
   history with a zero fallback when no useful events existed.
9. **Throughput chart used the wrong timestamp and fixed buckets.**
   Samples were bucketed by request start time in fixed 500 ms buckets instead of
   successful completion time with an auto-scaled bucket width.

## Files inspected and modified

### Modified

- `frontend/src/features/benchmark/lib/benchmark-config.ts`
  - Added `keySize` (default 32, allowed 20–200) and full integer/bounds
    validation for all config fields.
  - Fixed `countWrites()` for ratio 0 (0 writes), ratio 1 (all writes), and
    mixed ratios (at least one write when the ratio is non-zero and there are
    requests).
  - Exported validation limits used by the UI.
- `frontend/src/features/benchmark/lib/benchmark-engine.ts`
  - Rewrote benchmark execution around a bounded worker pool of
    `min(concurrentClients, totalRequests)` workers with lazily generated tasks.
  - Deterministic write distribution across request indices via a Bresenham-like
    schedule; unique key per write; read key pool seeded before measurement.
  - Keys are exact `keySize` characters, prefixed `bk_<12-char run id>_<slot>`
    and padded with `x` (minimum 20 characters so the base fits).
  - Seeding uses real `PUT /kv/{key}` requests through the leader with retries
    and abort handling; seed requests are excluded from measured metrics and
    reported separately as `setupRequests`.
  - Reads use `GET /kv/{key}?consistent=true` (linearizable ReadIndex); writes
    use `PUT /kv/{key}` and are never retried in flight.
  - Added per-request timeout (default 10 s), `AbortController` cancellation of
    in-flight requests, and abort-aware retry delays.
  - Added leader discovery over configured node URLs using `/status`; cached
    leader is invalidated on timeout, network error, or 502/503/504 so later
    requests move to the newly elected leader.
  - Added live `onProgress` snapshots, statuses (`running`, `completed`,
    `cancelled`, `duration-exceeded`) and final snapshot.
  - Added `computeBenchmarkMetrics` and nearest-rank percentiles with explicit
    accounting: `completed = successful + failed`,
    `attempted = completed + cancelled`, `unattempted = planned - attempted`,
    nullable metrics when no samples exist, and successful/completed throughput.
- `frontend/src/features/benchmark/lib/benchmark-metrics.ts`
  - Rewrote event-derived replication delay to two-pass matching of
    non-heartbeat leader `APPEND_ENTRIES_SENT` events to follower
    `FOLLOWER_LOG_SYNCED` events using term, leader, peer, `prevLogIndex`,
    entry count and log index compatibility.
  - Ignores unmatched events, heartbeat sends and negative (clock-skew)
    differences; supports an optional run time window.
  - Election duration from election-phase event to the newest `LEADER_ELECTED`
    in the same term (nullable when unavailable).
- `frontend/src/features/benchmark/components/benchmark-dashboard.tsx`
  - Added lifecycle state (`idle/running/completed/cancelled/
    duration-exceeded/failed`), duplicate-start guard via ref, abort handling,
    Reset/Stop semantics, live result updates from progress snapshots, error
    alert, live progress bar and summary counters, cluster-aware target URL and
    event window for replication metrics.
- `frontend/src/features/benchmark/components/benchmark-config-panel.tsx`
  - Added Key size input (and value size existing), disabled all inputs and
    Start/Reset while running or invalid, Stop only while running, validation
    alert.
- `frontend/src/features/benchmark/components/benchmark-results.tsx`
  - Status badge labels, nullable formatting (`—`), min/max/P50/P95/P99,
    success/error rate, timeout/cancelled/unattempted counts, success and
    completed throughput, read/write counts and averages, setup request count,
    explicit unavailable messages for missing data/replication delays.
- `frontend/src/features/benchmark/components/benchmark-charts.tsx`
  - `BarChart` handles empty data and zero values; `ThroughputChart` buckets by
    completion `timestampMs`, auto-scales bucket width (≤ ~20 bars), handles
    short/long runs and shows a no-data message.
- `frontend/scripts/benchmark-regression.mjs` (new)
  - Dependency-free regression suite using an in-memory TypeScript transpile
    hook and a local mock HTTP cluster implementing `/status` and `/kv`.
- `frontend/package.json`
  - Added `"test:benchmark": "node scripts/benchmark-regression.mjs"`.
- `README.md`, `PROGRESS.md`, `TASKS.md`, this report
  - Updated benchmark documentation, progress log and task checklist.

### Inspected (no backend/Raft changes)

- `frontend/src/app/benchmark/page.tsx`
- `frontend/src/features/benchmark/` (all components/libs)
- `frontend/src/features/workload/lib/workload-engine.ts` (reference patterns for
  timeouts, worker progress and node resolution)
- `frontend/src/config/env.ts` (`NODE_CONFIGS` for 8081–8083)
- `frontend/src/features/visualization/hooks/use-consensus-events.ts`
- `backend/src/main/java/com/raftdb/kv/KvController.java`
- `backend/src/main/java/com/raftdb/raft/RaftNode.java` (event field names)

## API and contract impact

- **No backend or gateway API changes.** Existing endpoints reused:
  - `GET /status` for leader discovery and cluster events.
  - `GET /kv/{key}?consistent=true` for linearizable benchmark reads.
  - `PUT /kv/{key}` for benchmark writes and read-key seeding.
- New frontend-only config field `keySize` and internal result/metrics shape.
- New npm script `test:benchmark`; no new dependencies.
- Benchmark key namespace is isolated (`bk_<runId>_<slot>...`); existing keys are
  not modified by benchmark runs.

## Regression tests

Command: `cd frontend && npm run test:benchmark` (13 tests, all passed):

- config validation, defaults, write counts including ratio 0/1/mixed;
- nearest-rank percentile and metrics math with cancelled/unattempted/timeouts;
- write-only workload: real PUTs, exact key/value sizes, unique keys, bounded
  concurrency, live progress;
- read-only workload: seeding via PUT, only consistent GETs;
- mixed workload: exact split, seeding;
- 1,000-request workload with live snapshots and exact accounting;
- per-request timeout enforcement/counting;
- backend HTTP 503 errors recorded as failures;
- failed key seeding rejects with clear error;
- Stop/cancel accounting, in-flight cancellation and rerun after cancel;
- duration-exceeded accounting and unattempted requests;
- leader failure: cache invalidation, failed write not retried, discovery of new
  leader and recovery;
- replication delay matching/filtering/window and election duration.

## Build and static checks

- `cd frontend && npm run typecheck` — passed.
- `cd frontend && npm run lint` — passed.
- `cd frontend && npm run build` — passed; `/benchmark` and all existing routes
  generated as static routes.
- `cd backend && mvn -B test` — **final clean run passed: 161 tests run,
  0 failures, 0 errors, 0 skipped** (2m07s; the benchmark changes themselves did
  not modify backend/Raft code). Earlier runs under heavy machine load hit
  transient timing failures in the pre-existing `ClusterIntegrationTest`
  (no-op commit wait, quorum-loss assertion, snapshot-journal/restart waits);
  the failing snapshot test passed in isolation (1/1, 11.16 s) and the full
  suite then passed cleanly after the local cluster and dev server were stopped.

## Live verification against the 3-node cluster

All UI checks were done in the browser on `http://127.0.0.1:3000/benchmark`
against real backend nodes on 8081/8082/8083.

- **100 mixed requests (concurrency 8, ratio 0.5, key 40, value 64):**
  completed 100/100 successful, 0 failed; 11.86 successful ops/s; 50 seed writes
  reported separately; live progress panel and charts updated while running.
- **1,000 mixed requests (concurrency 16, ratio 0.5, key/value 32):**
  completed 1000/1000 successful, 0 failed, 0 timeouts; 35.27 successful ops/s;
  64 seed writes; live progress and completion-time throughput chart observed.
- **60 read-only requests (ratio 0, concurrency 8, key 48, value 64):**
  completed 60/60 successful, 43.13 ops/s; 60 seed writes before measurement;
  no read 404s.
- **Write-only / reset / rerun:** after Reset, 10 write-only requests completed
  10/10 (7.15 ops/s), then 60 read-only requests completed 60/60.
- **Invalid configuration:** total requests `0` showed
  “Total requests must be an integer between 1 and 100000.” and disabled Start.
- **Stop halfway and rerun:** 300 write-only requests, 8 concurrency; Stop was
  pressed while running. Final status `Cancelled`: 239 successful, 0 failed,
  8 cancelled in flight, 53 unattempted (239 + 8 + 53 = 300), live progress and
  results/charts present. After Reset, a 10-request run completed 10/10.
- **Leader failure during a 300-request run:** the first kill test killed a
  follower after leadership had moved under load; the run recorded 109 success
  and 191 failed requests (5 timeouts counted) and reached `Completed`, proving
  failures and timeouts are surfaced rather than faked. Protected keys survived.
- **Controlled leader failure and recovery inside one run:** a watcher killed
  the actual leader (node 3) after detecting a real write burst (+12 commits in
  1.58 s) at term 94, commit 1659. Node 2 became leader at term 96. The
  1,000-request write-only run finished `Completed`: 1,000 attempted, 959
  successful, 41 failed, 0 timeouts, 0 cancelled/unattempted; success rate
  95.9%, error rate 4.1%, 12.95 successful ops/s. Throughput chart showed the
  outage dip and recovery bars (…88, 96, 90, 83, 50, 29 successful ops per
  interval near the end). Node 3 was restarted and rejoined as follower; all
  three nodes converged at term 126, commit 2618, and a new leader was elected.
- **Pre-existing KV data:** `protected_benchmark_key` =
  `keep-me-unchanged-123` and `bench_par_probe` = `hello` were written before
  the failure tests and read successfully via consistent GET after recovery.
- **Post-build/dev-restart sanity check:** after running the production build
  and restarting the dev server, a fresh `/benchmark` tab completed the default
  20 mixed requests (10 seed writes separately) in 2.8 s: 20/20 successful,
  0 failed, 7.02 ops/s.
- **Browser console:** expected `ERR_CONNECTION_REFUSED` errors appeared only
  while a killed node was being polled on `/status`; no benchmark JS exceptions
  occurred. Two isolated `/status` transient errors were seen during the first
  1,000-request run with no request failures and no node restart.

## Known limitations

- **Gateway rate limit:** the deployment gateway allows 240 requests per 10
  seconds. The frontend benchmark calls the configured node URLs directly (as
  the rest of the console does); routing benchmark traffic through the gateway
  would be throttled and should be accounted for in production sizing.
- **Existing Raft election behavior under load/slow machines:** this environment
  (with unrelated JVM load) showed repeated split elections and leader changes
  before/after restarts (e.g. terms 41→65 and 96→126), consistent with the
  existing Raft timing behavior recorded in PROGRESS.md. Raft consensus was not
  modified for this benchmark task; the benchmark discovers the new leader once
  elected and reports failures during the outage.
- **Replication delay availability:** the UI shows “No reliable matched
  leader-send to follower-sync timestamps are available…” when the run window
  has no matched event pairs. Events are collected via the existing 1-second
  `/status` poll and capped at 1,200 events in the client store, so very long
  runs/event gaps may leave some pairs unavailable. Negative clock-skew
  differences are intentionally discarded rather than clamped.
- **Benchmark keys persist:** runs create keys in the isolated `bk_` namespace;
  they are not deleted after the run to avoid extra consensus traffic and
  keep measurements clean. They do not touch pre-existing keys.
- **Seeding and measurement scope:** reads require pre-seeded keys (up to 64 per
  run); seeding is reported separately and excluded from latency/count metrics.
  Setup failure aborts the run as a dashboard error with no fabricated results.
- **Bounds:** total requests 1–100,000; concurrency 1–32; duration
  500–600,000 ms; key size 20–200; value size 1–8192; per-request timeout is
  10 seconds per operation (not configurable in the UI).
- **Client-side latency:** latencies include browser/network overhead and are
  measured in the browser where the requests run; replication delay is event
  based only when matched timestamps exist.

## Running services after verification

- Backend cluster: nodes 1–3 on `localhost:8081`, `8082`, `8083` using the
  persistent `data/node-<id>` folders (node 2 restarted with
  `logs/node-2-restart.log`; node 3 restarted after the failure test with
  `logs/node-3-restart.log`). Final observed state: all 3 nodes healthy,
  leader node 2, term 131, commit 2643.
- Frontend dev server: `http://127.0.0.1:3000` (restarted after `npm run build`;
  log `logs/frontend.log`).
- Stop commands: `bash scripts/stop-cluster.sh` for the cluster (pid files are in
  `logs/node-<id>.pid`), and terminate the frontend listener on port 3000
  (`logs/frontend.pid`).
