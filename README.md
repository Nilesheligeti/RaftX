# RaftX

RaftX is a distributed key-value database and operations console. The engine,
called **RaftDB** in the backend code, is written in Java 17 and Spring Boot 3.
Three nodes on ports 8081, 8082 and 8083 agree on one shared log with the Raft
algorithm. They survive a leader failure and keep committed data on disk. The
**RaftX Console** in `frontend/` is a Next.js UI that shows live cluster state
and reads, writes and deletes keys through the real node APIs.

The product name in the UI is RaftX. The jar name, Java package (`com.raftdb`)
and some backend docs still use RaftDB.

## Implemented and future plans

**Implemented now**

- Raft leader election, heartbeats, log replication, quorum commit (2 of 3 nodes).
- Persistent node state, replay on restart, snapshots and log compaction,
  including snapshot transfer to a lagging follower.
- Linearizable reads with ReadIndex (`GET /kv/{key}?consistent=true`).
- REST API: `GET /status` and `GET/PUT/DELETE /kv/{key}`, with forwarding to
  the leader.
- RaftX Console pages: Cluster (`/`), Nodes (`/nodes`), Key-Value (`/kv`) and
  Consensus (`/consensus`).
- Polling every second, dark and light themes, keyboard use, responsive layouts.

**Future plans (no UI or API yet)**

- Key listing, prefix search or state dump; bulk operations, TTL, versions.
- Log entry viewer, server log viewer, metrics or history charts.
- Node control (start, stop, restart, force election, snapshot, membership change).
- Authentication, roles, TLS, runtime configuration.
- Push updates (WebSocket or Server-Sent Events); polling is used instead.
- Write deduplication or idempotency keys.
- Docker images, Docker Compose or Kubernetes manifests.

## Architecture

```mermaid
flowchart LR
    B["Browser"]
    C["RaftX Console<br/>Next.js, port 3000"]
    N1["Node 1<br/>Spring Boot :8081"]
    N2["Node 2<br/>Spring Boot :8082"]
    N3["Node 3<br/>Spring Boot :8083"]
    D[("Per node on disk<br/>meta.properties, log.jsonl,<br/>snapshot.json, state.json")]

    B -->|"GET /status<br/>GET/PUT/DELETE /kv/{key}"| C
    C -->|"HTTP"| N1
    C -->|"HTTP"| N2
    C -->|"HTTP"| N3
    N1 <-->|"POST /raft/*"| N2
    N2 <-->|"POST /raft/*"| N3
    N1 <-->|"POST /raft/*"| N3
    N1 --> D
    N2 --> D
    N3 --> D
```

The browser calls only `/status` and `/kv`. Nodes call each other at
`/raft/request-vote`, `/raft/append-entries` and `/raft/install-snapshot`.
Inside one node: `RaftNode` uses `RaftLog` and snapshots, and applies committed
entries to the key-value `StateMachine`.

- A write or consistent read sent to a follower is forwarded to the leader. A
  consistent read waits for a fresh majority reply (ReadIndex) before it reads.
- The console polls `/status` once per second while the tab is visible and
  never retries failed reads or writes.

Backend design details are in `ARCHITECTURE.md`. Frontend docs are in `docs/frontend/`.

### Technology stack

| Layer | Tools |
| --- | --- |
| Backend | Java 17 (Temurin 17.0.20), Spring Boot 3.3.5, Maven 3.9.11 |
| Frontend | Next.js 16.5.3 (App Router), React 19.3.1, TypeScript 5.9.3 (strict), Tailwind CSS 4.3.5 |
| UI | shadcn/ui (radix-ui 1.10.0), Lucide icons, Geist fonts, Sonner toasts |
| Data | TanStack Query 5.108.10, Axios 1.23.0, Zod 4.6.7 |
| Graph and motion | React Flow 13.1.0 (Consensus page only), Framer Motion 15.0.3 |
| Quality | ESLint 9.39.3 (`eslint-config-next`), `tsc --noEmit`, JUnit |

Dependencies are pinned in `frontend/package.json` with a lockfile. Recharts is
not used because the backend has no metrics API.

## Features

### Frontend

| Route | Features |
| --- | --- |
| `/` **Cluster** | Reachable count, leader, highest term and commit index; notices for no reply, no leader, split leaders and term disagreement; one card per node (role, heartbeat, term, vote, log, commit, snapshot, uptime, data folder); leader replication table with match index, next index and lag. |
| `/nodes` **Nodes** | Table of all configured nodes. Selecting a row opens a detail sheet with identity, Raft state and peers. Unreachable nodes stay in the table with their error. |
| `/kv` **Key-Value** | Pick a node, enter key and value, then Save (PUT), Read local, Read consistent or Delete (with confirmation). A result panel shows HTTP status, round-trip time, raw reply and a plain-language explanation. Toasts, session history, and validation for blank keys or keys with `/`. Actions are disabled while a request is pending. |
| `/consensus` **Consensus** | Role and term cards with alerts; React Flow topology with leader-to-peer edges labelled with match index and lag; commit and snapshot progress bars; role and vote table. |

Other behavior: manual Refresh in the top bar, dark theme by default with a
saved light option, loading skeletons, empty and error states, a mobile
navigation sheet, and no controls for unsupported operations.

### Backend

- Leader election with random timeouts and `RequestVote`; heartbeats and log
  replication with `AppendEntries`; quorum commit and in-order apply.
- A new leader appends one no-op entry so entries from older terms commit.
- A leader steps down when it has no reply from a majority within one election
  timeout (800 ms by default).
- `GET /kv/{key}` reads the local state. `?consistent=true` uses ReadIndex.
- Snapshots carry the whole state; `InstallSnapshot` brings a lagging follower
  up to date when the log was trimmed.
- Term, vote, log and commit index are saved to disk before any reply.
- Startup restores the snapshot, replays committed entries, then catches up.

## Prerequisites

| Tool | Version used |
| --- | --- |
| Java | OpenJDK 17 (Temurin 17.0.20) |
| Maven | 3.9.11 |
| Node.js / npm | Node.js 26.15.1, npm 11.21.3 (console only) |
| Shell | Git Bash on Windows, or bash on Linux/macOS, with `curl` |

If `node` is not on PATH, add it first, for example
`export PATH="/c/Program Files/nodejs:$PATH"` in Git Bash. No database, cloud
service or paid tool is used.

## Installation

```bash
cd backend && mvn -B package -DskipTests && cd ..   # build the jar
cd frontend && npm install                          # exact locked dependencies
```

## Environment variables

| Variable | Where | Default | Meaning |
| --- | --- | --- | --- |
| `NEXT_PUBLIC_NODE_URLS` | Frontend (`.env.example` provided) | `http://localhost:8081,http://localhost:8082,http://localhost:8083` | Node base URLs, in node-id order (1, 2, 3). Next.js inlines it at build time, so set it before `npm run build`. |
| `NEXT_PUBLIC_NODE_URLS` | `npm run test:smoke` | Same local URLs | Node URLs used by the smoke test. |

The backend has no environment variables; it uses Java system properties. No
secrets exist.

## Running RaftX locally

Run these commands from the project root.

### Backend: three nodes

```bash
bash scripts/start-cluster.sh   # builds the jar if missing, starts nodes 1-3, waits for /status
bash scripts/stop-cluster.sh    # stops them; data/ and logs/ are kept
```

Logs go to `logs/node-<id>.log`. Data goes to `data/node-<id>/` and is reused
on restart.

### Multi-node startup by hand

Start each command in its own terminal. The data folder defaults to `data/node-<id>`.

```bash
java -jar backend/target/raftdb-0.1.0.jar --node.id=1 --node.port=8081 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
java -jar backend/target/raftdb-0.1.0.jar --node.id=2 --node.port=8082 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
java -jar backend/target/raftdb-0.1.0.jar --node.id=3 --node.port=8083 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
```

One node becomes leader in about a second. To reset the cluster to empty, stop
it and delete `data/`.

Settings (shown with defaults):

| Property | Default | Meaning |
| --- | --- | --- |
| `node.id` | `1` | Id used in `node.peers` |
| `node.port` | `8081` | HTTP port |
| `node.peers` | `1@localhost:8081,2@localhost:8082,3@localhost:8083` | All nodes, including this one |
| `node.data-dir` | `data/node-<id>` | Data folder |
| `node.raft.heartbeat-ms` | `150` | Heartbeat interval |
| `node.raft.election-timeout-min-ms` | `500` | Lower election timeout bound |
| `node.raft.election-timeout-max-ms` | `800` | Upper election timeout bound; also the leader majority-contact window |
| `node.raft.rpc-timeout-ms` | `300` | Timeout for node-to-node HTTP calls |
| `node.raft.write-timeout-ms` | `3000` | Write wait for commit; consistent read wait for majority confirmation |
| `node.raft.snapshot-interval` | `100` | Applied entries before a snapshot and log trim |

The default timings are tuned for a quiet machine. If the host pauses for long
periods (slow shared laptop, heavy load), raise `election-timeout-min-ms`,
`election-timeout-max-ms` and `rpc-timeout-ms` together, as `scripts/verify-cluster.mjs`
allows with `RAFT_EXTRA_ARGS`.

### Frontend: RaftX Console

```bash
cd frontend
npm run dev            # http://127.0.0.1:3000 (development)
npm run build && npm run start   # production build on the same address
```

Start the nodes first. CORS allows any `localhost` or `127.0.0.1` port, so no
proxy is needed. A node that does not reply is shown as unreachable while the
other nodes stay visible.

Quick API check with `curl`:

```bash
curl http://localhost:8081/status
curl -X PUT http://localhost:8081/kv/name -H 'Content-Type: application/json' -d '{"value":"raft"}'
curl "http://localhost:8082/kv/name?consistent=true"
curl -X DELETE http://localhost:8083/kv/name
```

### Docker

No Dockerfile or Docker Compose file exists. Docker is not supported in this
version; use the scripts or the Java commands above.

## API documentation

Full contract: `docs/frontend/API_CONTRACT.md`.

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/status` | Node state: `nodeId`, `host`, `port`, `dataDir`, `role`, `currentTerm`, `votedFor`, `leaderId`, `lastLogIndex`, `commitIndex`, `snapshotIndex`, `lastHeartbeatTime`, `uptimeMs`, and `peers[]` (`id`, `address`, `matchIndex`, `nextIndex`). `matchIndex` and `nextIndex` are `-1` on nodes that are not the leader. |
| `PUT` | `/kv/{key}` with `{"value":"..."}` | Append the write, wait for commit and apply. Reply: HTTP 200 `{"index":N,"term":T}`. |
| `GET` | `/kv/{key}` | Read local state: HTTP 200 `{"key":...,"value":...}` or HTTP 404 `{"error":"Key not found","key":...}`. Add `?consistent=true` for a linearizable read. |
| `DELETE` | `/kv/{key}` | Append a delete, wait for commit and apply. Reply: HTTP 200 `{"index":N,"term":T}`. Deleting a missing key still commits an entry. |

Errors: `400` for a blank key, missing `value`, malformed JSON or bad
parameters; `404` for a missing key; `503` for no known leader, failed forward,
write or read timeout, or interruption (the body usually has `error` and
`leaderId`); `500` for an unexpected server failure. A network failure or
timeout gives no HTTP reply.

**Write timeout:** a `503` "Write timed out before commit" does not prove the
entry was not committed. A retry can add a second log entry. The backend has no
idempotency key, so the console never retries writes automatically.

`POST /raft/request-vote`, `/raft/append-entries` and `/raft/install-snapshot`
are internal node-to-node endpoints. The console never calls them.

## Testing

```bash
cd backend && mvn -B test           # compile and run unit + integration tests

cd frontend
npm run typecheck                   # TypeScript, strict
npm run lint                        # ESLint
npm run build                       # production build
npm run test:smoke                  # API smoke test; start the cluster first

# Real 3-process cluster check with a small load test (starts and stops the nodes).
# Needs the jar: cd backend && mvn -B package -DskipTests
node scripts/verify-cluster.mjs
```

- Backend tests (146) cover storage, RPC, the Raft log with compaction, the
  state machine, `RaftNode`, the KV controller and three real-node clusters.
  `ClusterIntegrationTest` starts three Spring Boot nodes on free ports and
  tests election, forwarding, consistent reads, leader failure and recovery,
  restart from disk, snapshots, quorum loss and recovery, concurrent writes and
  invalid requests.
- `npm run test:smoke` runs 10 real HTTP checks: `/status` shape on every node,
  one leader (it polls while an election finishes), `PUT` via a follower, a
  consistent read via another node, local reads on all nodes, a malformed `PUT`
  (400), `DELETE`, and a 404 after the delete. Reads are polled so small
  replication delays do not cause false failures.
- `scripts/verify-cluster.mjs` starts three `java -jar` nodes on ports
  8081-8083 with fresh data, runs key-value writes, replication, leader
  failure, recovery, quorum loss, invalid requests, 200 concurrent writes at
  20 at a time and 100 concurrent reads, then stops the nodes. It needs the
  built jar.
- The console has no unit test runner. Its pages and flows were checked with
  browser automation against a live 3-node cluster (online, partial and offline
  states, validation, themes, keyboard use, layouts).
- Full recorded results, including the load test numbers and the limits of the
  environment, are in `docs/RAFTX_VERIFICATION_REPORT.md`.

## Project layout

```
backend/src/main/java/com/raftdb/   raft, rpc, storage, kv, status, config
backend/src/test/java/com/raftdb/   unit and integration tests
frontend/
  src/app/                          routes /, /nodes, /kv, /consensus, error, not-found
  src/features/                     cluster, nodes, kv, consensus modules
  src/components/layout/            app shell, sidebar, mobile nav, top bar
  src/components/shared/            role badge, last-update chip
  src/components/ui/                shadcn/ui components
  src/lib/, src/schemas/, src/types/ API clients, Zod schemas, contract types
  scripts/api-smoke.mjs             API smoke test
scripts/start-cluster.sh, stop-cluster.sh, verify-cluster.mjs
docs/frontend/                      API contract, backend analysis, feature matrix, design docs
docs/RAFTX_VERIFICATION_REPORT.md   recorded verification results and limits
data/, logs/                        runtime files (not committed)
ARCHITECTURE.md, DEVELOPMENT_PLAN.md, TASKS.md, PROGRESS.md
```

## Data and restarts

Each node stores `meta.properties` (term, vote, commit index), `log.jsonl`
(one entry per line, starting after the snapshot), `snapshot.json` (last
included index and term, plus the key-value state) and `state.json` (a state
cache). Whole files are written to a temp file, forced to disk and moved into
place; new log lines are appended and forced to disk. A snapshot is saved
before the log is trimmed. On restart a node loads the snapshot, replays the
committed log, reloads term and vote, starts as follower and catches up.

## Known limitations

- Local `GET` can be slightly old on a follower. Use `?consistent=true` for a
  linearizable read.
- Snapshots travel as one JSON file and one RPC message, so
  `node.raft.rpc-timeout-ms` limits practical state size; raise it for large states.
- Membership is fixed in `node.peers` at startup. There is no TLS or
  authentication; the cluster is for local use and learning.
- Writes have no idempotency key. A timed-out write may commit later, and a
  retry may create a second entry.
- No key listing or log entry API.
- Console: node URLs are fixed at build time; heartbeat age assumes close
  browser and node clocks; keys are entered by hand; KV history lives in the
  tab only; no frontend unit or end-to-end tests; the topology shows no edges
  when there is no single reported leader.
- Timing: the defaults (150 ms heartbeat, 500-800 ms election timeout, 300 ms
  RPC timeout) are short. On a slow or heavily loaded host, leaders can still
  step down and concurrent writes can get 503. Raise the timeouts together for
  such machines (see `RAFT_EXTRA_ARGS` in `scripts/verify-cluster.mjs`).
- `state.json` is rewritten and forced to disk on every applied entry, so each
  apply costs time in proportion to the number of keys. It is a cache only;
  startup rebuilds state from `snapshot.json` and the log.
- The internal `/raft/*` endpoints have no authentication and CORS allows any
  localhost origin. Any local process or web page on that origin can call them.
  Use the cluster on trusted machines only.

## Documentation

| Document | Content |
| --- | --- |
| `docs/RAFTX_VERIFICATION_REPORT.md` | Full verification report: results, fixes, limits |
| `ARCHITECTURE.md` | Backend design, Raft roles, storage, RPC |
| `docs/frontend/API_CONTRACT.md` | Exact request and response contract |
| `docs/frontend/FEATURE_MATRIX.md` | Supported, internal-only and missing features |
| `docs/frontend/DESIGN_SYSTEM.md` | Colors, type, spacing, component and motion rules |
| `docs/frontend/COMPONENT_ARCHITECTURE.md` | Pages, data flow, error strategy |
| `docs/frontend/BACKEND_ANALYSIS.md`, `IMPLEMENTATION_PLAN.md`, `FRONTEND_PLAN.md` | Backend analysis, phased plan, early plan (historical) |
| `DEVELOPMENT_PLAN.md`, `TASKS.md`, `PROGRESS.md` | Plan, checklist, recorded results |
#   R a f t X  
 