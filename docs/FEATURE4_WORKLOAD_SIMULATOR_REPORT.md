# Feature 4: Workload Simulator — Implementation and Test Report

Date: 2026-12-30

## 1. Scope

Added three workload profiles on top of the existing Stage 5A Banking simulator:

- E-commerce inventory
- Distributed cache
- User session management

The `/workloads` frontend page lets the user choose all four profiles (Banking,
E-commerce, Distributed Cache, User Sessions), configure operation count and
concurrent clients, and start / pause / resume / stop execution while watching
live logs, success/failure counters, duration, throughput and a per-second
throughput chart.

Every operation is a real HTTP request to a RaftX node API. Every write is a
Raft command proposed through `RaftNode.propose(Command.put|delete)` and every
read is linearizable through `RaftNode.readIndex()` (or leader forwarding).
No workload endpoint reads or writes node storage directly and no endpoint
fakes success responses.

## 2. Backend

### 2.1 Shared support (`com.raftdb.workload`)

| Class | Purpose |
| --- | --- |
| `ReplicatedStore` | Linearizable `read(key)` via ReadIndex; `write(Command)` via `RaftNode.propose`; lazy leader forwarding over the node KV API; maps consensus failures to 503. |
| `WorkloadForwarder` | Forwards the whole HTTP request to the leader when a request arrives at a follower, using JDK `HttpClient`, preserving the leader's status code and JSON body. |
| `WorkloadControllerSupport` | Shared node/store/mapper/forwarder wiring, `operationLock`, `forwardIfFollower`, validation for identifiers/text/TTL, 400/404/503 JSON helpers and `UnavailableException` handler. |
| `WorkloadErrorResponse` | `{"error":"..."}` error body. |

New controllers forward the whole request to the leader before running
read-modify-write logic. This means the check-validate-propose sequence runs
under the leader's `operationLock`, so concurrent requests arriving at
different nodes still serialize on one lock.

### 2.2 E-commerce (`EcommerceController`, `/ecommerce`)

State keys: `ecommerce:product:<productId>`. Product JSON:
`{productId, name, price, stock}`.

| Method / path | Behavior |
| --- | --- |
| `POST /ecommerce/products` | Create product `{productId,name,price,stock}`; rejects blank/duplicate ID, non-positive price, negative stock, invalid identifier. One replicated PUT. |
| `POST /ecommerce/stock/update` | Add `delta` to stock `{productId,delta}`; rejects zero delta, missing product, negative resulting stock. One replicated PUT under the lock. |
| `POST /ecommerce/purchase` | Purchase `{productId,quantity}`; checks stock and deducts in one replicated PUT. Insufficient stock is 400; total price overflow rejected. |
| `GET /ecommerce/products/{id}` | Linearizable product read. |
| `GET /ecommerce/products/{id}/availability?quantity=N` | Linearizable availability check (`available`, `stock`, `requestedQuantity`). |

### 2.3 Distributed cache (`CacheController`, `/cache`)

State keys: `cache:<key>`. Stored JSON: `{value, expiresAt}` where
`expiresAt == 0` means no expiry.

| Method / path | Behavior |
| --- | --- |
| `POST /cache/entries` | Insert `{key,value,ttlMs?}`; duplicate live key is 400; an expired existing entry is replaced by a single PUT. |
| `GET /cache/entries/{key}` | Read value; if expired, a replicated DELETE is proposed and 404 `Key expired` is returned. |
| `PUT /cache/entries/{key}` | Update `{value,ttlMs?}`; keeps old `expiresAt` when `ttlMs` omitted; expired entry is deleted and 404 `Key expired`. |
| `DELETE /cache/entries/{key}` | Replicated DELETE; 404 when absent. |

**Expiration note:** the existing Raft state machine has no native TTL/timer
command (only PUT/DELETE/NOOP). Expiry is therefore lazy at the API layer:
the timestamp is stored in the replicated value and the expired key is removed
by a normal replicated DELETE when observed by a read or update. There is no
non-replicated background sweeper.

### 2.4 User sessions (`SessionController`, `/sessions`)

State keys: `session:<sessionId>`. Stored JSON:
`{sessionId, userId, data, createdAt, updatedAt, expiresAt}`.
Default TTL is 30 minutes when `ttlMs` is omitted.

| Method / path | Behavior |
| --- | --- |
| `POST /sessions` | Create `{sessionId,userId,data,ttlMs?}`; duplicate live session is 400; expired existing session is replaced. |
| `GET /sessions/{id}` | Retrieve; if expired, replicated DELETE then 404 `Session expired`. |
| `PUT /sessions/{id}` | Update `{userId?,data?,ttlMs?}`; requires at least one field; omitted `ttlMs` keeps existing expiry. |
| `DELETE /sessions/{id}` | Replicated DELETE. |
| `POST /sessions/{id}/expire` | Explicit expiry, implemented as a replicated DELETE (`expired: true`). |

**Expiration note:** same lazy application-level TTL as cache. Explicit
expire uses the same replicated DELETE, so all replicas observe removal at the
same log index.

### 2.5 Validation and status codes

- Invalid identifier (blank, >128 chars, chars outside `[A-Za-z0-9._-]`) → 400.
- Text >4096 chars → 400.
- Non-positive TTL → 400.
- Duplicate live product/cache key/session → 400.
- Missing or expired resource → 404.
- Consensus/forwarding unavailable (no known leader, timeout, no quorum) → 503
  `{"error":"..."}`.
- Path segments are validated to be URL-safe, so keys/IDs cannot contain `/`
  or query delimiters.

### 2.6 Preserved limitation from Stage 5A

Bank transfer is still two consecutive replicated writes (withdraw then
deposit), not atomic. This limitation remains documented in
`BankController` and is not changed by Feature 4.

## 3. Frontend

New files:

- `frontend/src/features/workload/lib/workload-config.ts` — config type,
  defaults, integer/range validation (operations 1..2000, clients 1..32).
- `frontend/src/features/workload/lib/workload-profiles.ts` — definitions and
  deterministic per-client operation recipes for all four profiles, including
  setup calls (bank accounts, e-commerce products) before operations.
- `frontend/src/features/workload/lib/workload-engine.ts` — real HTTP engine:
  worker pool, shared operation index, `WorkloadControl` pause/resume/stop
  with AbortController, leader discovery/auto-rediscovery by probing `/status`,
  no automatic retry of in-flight writes (avoids duplicate mutations),
  throttled progress updates (~100 ms), per-second throughput buckets,
  real-response-based success/failure counters and live logs.
- `frontend/src/features/workload/components/workload-simulator.tsx` —
  page-level orchestration and state.
- `workload-config-panel.tsx`, `workload-metrics.tsx`,
  `workload-live-logs.tsx`, `workload-charts.tsx` — controls, counters,
  progress, live table, throughput bar chart.
- `frontend/src/app/workloads/page.tsx` — `/workloads` route.
- `frontend/src/config/nav.ts` — added Workloads nav item (`Activity` icon);
  existing `/banking` page is preserved.

Profiles use isolated run-scoped namespaces/keys (`wl-<runId>-...`) so runs do
not collide with each other or with existing data.

## 4. Test Results

### 4.1 Backend unit/integration tests

Command: `cd backend && mvn -B clean test`

Final result: **BUILD SUCCESS — Tests run: 161, Failures: 0, Errors: 0,
Skipped: 0**.

New test class `com.raftdb.workload.WorkloadControllersTest` (6 tests, real
single-node `RaftNode` harness, no mocks):

1. `ecommerceProductStockAndPurchaseFlow` — validation, create/read,
   availability, stock updates, purchase, oversell rejection.
2. `concurrentPurchasesNeverOversellStock` — 30 concurrent buyers for stock 20
   → exactly 20 succeed, 10 rejected, final stock 0.
3. `cacheOperationsAndLazyExpiration` — insert/read/update/delete, duplicate
   and validation errors, lazy TTL deletion verified by checking the state
   machine key is removed.
4. `sessionLifecycleExplicitExpireAndLazyExpiration` — create/retrieve/update/
   delete/expire, TTL retention/extension, lazy expiry deletes state-machine
   key via replicated DELETE.
5. `concurrentSessionCreatesAllowExactlyOneWinner` — 12 concurrent creates for
   one session ID → exactly 1 success, 11 conflicts.
6. `workloadStatePersistsAcrossRestart` — product/cache/session state survives
   node stop and restart on the same data directory.

Note: the first full-suite run had two timing-sensitive failures in the
pre-existing `ClusterIntegrationTest` (`quorumLossBlocksWritesAndRecoveryRestoresService`
and `snapshotsTrimLogsAndRestartedNodesRestoreFromThem`); an immediate rerun
passed all 161 tests. Those tests exercise existing Raft quorum/snapshot paths
not modified by Feature 4.

### 4.2 Frontend checks

- `npm run typecheck` (`tsc --noEmit`): passed.
- `npm run lint` (`eslint .`): passed.
- `npm run build` (Next.js 16.5.3): compiled successfully, generated static
  routes including `/workloads`.

### 4.3 Live 3-node cluster test

Cluster: 3 real node processes on ports 8081/8082/8083 using the packaged jar,
fresh data directories, default timings. Leader node 3 (port 8083, term 38).

Verified:

- E-commerce:
  - Create/duplicate/invalid ID/zero price/missing product validation passed.
  - Follower read/forwarding passed; error bodies preserved through forwarding.
  - **20 concurrent purchases across all 3 nodes on stock 10:** 10 × HTTP 200,
    10 × HTTP 400, 0 network/other errors; final stock 0; availability false.
  - Restock +5, reject -10, availability check, follower purchase (remaining 3,
    total price 50), oversell rejection matched expectations.
  - State created before failover persisted (`live-persist` stock 7).
- Distributed cache:
  - Insert/duplicate/read via follower/update/read/delete/invalid key/zero TTL
    all passed.
  - TTL 150 ms entry expired; follower read returned 404 `Key expired`; second
    read returned 404 `Key not found`; consistent `/kv/cache:live-cache-temp`
    returned 404 proving the replicated DELETE removed the state-machine key.
- User sessions:
  - Create/duplicate/retrieve via follower/update/read/empty update/zero TTL
    all passed.
  - Explicit expire via follower returned `expired: true`, subsequent read 404.
  - Lazy TTL expiry (150 ms) returned 404 `Session expired`, second read
    `Session not found`, consistent `/kv/session:...` 404 proving deletion.
  - Delete via follower 200, subsequent read/delete 404.
- Banking regression:
  - Created accounts 5001/5002, deposited 50, transferred 20; balances 530 and
    20; both preserved after failover.
- Leader failure during concurrent workload:
  - Created product `live-pfail` stock 100000; 6 concurrent client loops sent
    purchases across all 3 nodes.
  - Killed the leader process mid-run.
  - Loop responses: **211 OK, 3 failures**.
  - New leader elected (node 2, port 8082, term 39).
  - Product on new leader had stock 99789 → **211 committed purchases**, equal
    to HTTP 200 count (no committed write lost, no oversell).
  - Post-failover purchase succeeded and remaining stock matched.
  - Restarted the killed node 3; all 3 nodes converged at **commitIndex 251**
    (term 40, node 1 leader) and returned identical product, cache, session and
    bank state on direct/follower reads.
- Cleanup: all node processes stopped, live data/log files removed.

## 5. Known Limitations / Notes

- Cache and session TTL expiry is lazy application-level expiry backed by a
  replicated DELETE; there is no state-machine timer or background sweeper.
  An expired entry stays physically present until read, updated, or explicitly
  expired.
- Bank transfer remains two consecutive writes and is not atomic.
- The public gateway allowlist currently proxies only `/status` and
  `/kv/*` with GET/PUT/DELETE. Workload endpoints (including the existing
  Stage 5A `/bank`) are used against direct node URLs; exposing them through
  the public gateway would require adding `POST /bank/*`, `POST/PUT/DELETE`
  workload paths (and method allowlisting) to the gateway.
- The frontend discovers the current leader by probing node `/status`
  endpoints; on network errors/503 it invalidates the cached leader so later
  operations can recover automatically after failover. In-flight writes are
  not auto-retried, so a failed request may or may not have committed; this is
  why the live failover test validates committed state against successful
  responses plus the in-flight bound.
