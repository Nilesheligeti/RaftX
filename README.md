# RaftX

RaftX is a distributed key-value database and operations console. The engine,
called **RaftDB** in the backend code, is written in Java 17 and Spring Boot 3.
Three nodes agree on one shared log with the Raft algorithm. They elect a leader,
survive a leader failure, keep committed data on disk and move snapshots to
lagging followers. The **RaftX Console** in `frontend/` is a Next.js UI that
shows live cluster state and reads, writes and deletes keys through the real
node APIs. Nothing in the dashboard is simulated: every number comes from a
node's `/status` reply or from an actual KV request.

The product name in the UI is RaftX. The jar name, Java package (`com.raftdb`)
and some backend docs still use RaftDB.

## Running RaftX

Run RaftX locally with the three-node cluster and the Next.js console; see
[Quick start (local)](#quick-start-local). The optional single-container
backend and self-hosted console deployment steps are in
[DEPLOYMENT.md](DEPLOYMENT.md). A production build without
`NEXT_PUBLIC_NODE_URLS` shows a "Backend not configured" banner instead of
silently calling localhost.

## Architecture

### Local development

```mermaid
flowchart LR
    B["Browser"]
    C["RaftX Console<br/>Next.js :3000"]
    N1["Node 1<br/>Spring Boot :8081"]
    N2["Node 2<br/>Spring Boot :8082"]
    N3["Node 3<br/>Spring Boot :8083"]
    D[("Per-node files<br/>meta.properties, log.jsonl,<br/>snapshot.json, state.json")]

    B --> C
    C -->|"/status, /kv"| N1
    C -->|"/status, /kv"| N2
    C -->|"/status, /kv"| N3
    N1 <-->|"POST /raft/*"| N2
    N2 <-->|"POST /raft/*"| N3
    N1 <-->|"POST /raft/*"| N3
    N1 --> D
    N2 --> D
    N3 --> D
```

### Single-container deployment (public gateway + self-hosted console)

```mermaid
flowchart LR
    B["Browser"]
    C["RaftX Console<br/>self-hosted Next.js"]
    G["Public gateway<br/>HTTPS + :$PORT"]
    N1["Node 1 :8081<br/>(internal only)"]
    N2["Node 2 :8082<br/>(internal only)"]
    N3["Node 3 :8083<br/>(internal only)"]

    B --> C
    C -->|"HTTPS<br/>/nodes/1/status, /nodes/1/kv/*"| G
    C -->|"HTTPS<br/>/nodes/2/..."| G
    C -->|"HTTPS<br/>/nodes/3/..."| G
    G -->|"/status, /kv/*"| N1
    G -->|"/status, /kv/*"| N2
    G -->|"/status, /kv/*"| N3
    N1 <-->|"HTTP localhost /raft/*"| N2
    N2 <-->|"HTTP localhost /raft/*"| N3
    N1 <-->|"HTTP localhost /raft/*"| N3
```

The public gateway (`gateway/src/main/java/com/raftx/gateway/PublicGateway.java`)
is a small JDK-only reverse proxy in the same container:

- exposes only `GET /healthz`, `GET /nodes/{1|2|3}/status` and
  `GET|PUT|DELETE /nodes/{1|2|3}/kv/{key}`;
- blocks internal Raft RPC paths such as `/nodes/1/raft/append-entries`;
- handles CORS for the console using `CORS_ALLOWED_ORIGINS`;
- enforces a best-effort per-client rate limit (default 240 requests / 10 s) and
  a request body size limit (default 65,536 bytes);
- returns `503` JSON while a node is still starting or down.

The backend also applies its own key/value limits and configurable CORS, so
local development and direct node access remain safe.

## Implemented features

**Backend / Raft**

- Leader election with randomized election timeouts and `RequestVote`.
- Heartbeats and log replication with `AppendEntries`, quorum commit (2 of 3).
- Leader no-op entry on election and check-quorum step-down.
- Linearizable reads with ReadIndex (`GET /kv/{key}?consistent=true`).
- Persistent node state (`meta.properties`, `log.jsonl`, `snapshot.json`,
  `state.json`), replay on restart, snapshots, log compaction and
  `InstallSnapshot` transfer.
- REST API: `GET /status`, `GET /health`, `GET/PUT/DELETE /kv/{key}` with
  forwarding to the leader.
- Validation limits: key ≤ 256 characters, value ≤ 8192 characters.
- Environment-configurable CORS origins, `GET /health`, `Dockerfile`,
  `render.yaml` and single-container launcher `scripts/start-container.sh`.

**Frontend (RaftX Console)**

- `/` **Cluster**: reachable count, leader, highest term, highest commit index,
  per-node cards (role, heartbeat, term, vote, log, commit, snapshot, uptime,
  data folder), replication table, and a "how this demo works" explanation.
- `/nodes` **Nodes**: read-only table of every configured node with a detail
  sheet. Unreachable nodes stay visible with their actual error.
- `/kv` **Key-Value**: Save (PUT), Read local, Read consistent (ReadIndex) and
  Delete with confirmation. Shows HTTP status, round-trip time, raw reply and a
  plain-language explanation. Includes public-demo notice and input limits.
- `/consensus` **Consensus**: role/term cards, React Flow topology from the
  leader's peer list, commit/snapshot progress and vote table.
- `/benchmark` **Benchmarks**: validated configuration (total requests,
  concurrent clients, read/write ratio, benchmark duration, key size, value
  size) with Start/Stop/Reset, live progress/status, and charts for throughput
  over time, read/write latency, P50/P95/P99 latency, replication delay and
  successful/failed requests. Workloads issue real `PUT /kv/{key}` writes and
  linearizable `GET /kv/{key}?consistent=true` reads through the leader, with
  isolated per-run keys, pre-seeded read keys, per-request timeouts and leader
  rediscovery via `/status` after failures. Results report average/min/max and
  P50/P95/P99 latency, success/error rates, timeout/cancelled/unattempted
  counts, success-only throughput and matched leader-send/follower-sync
  replication delays; unavailable values are shown as `—` or an explicit
  no-data message instead of zero.
- Global connection banner: detects an unconfigured production build and a
  sleeping/unreachable backend, explains the cold-start wait and offers Retry.
- Polling every second, manual refresh, dark/light theme, responsive layout,
  loading skeletons and accessible notices. Real data only.

**Future plans (no UI or API yet)**

- Key listing, prefix search, state dump, bulk operations, TTL, versions.
- Log entry viewer, server log viewer, metrics or history charts.
- Node control (start, stop, restart, force election, membership change).
- Authentication, roles, app-level TLS, runtime configuration.
- Write deduplication / idempotency keys.
- Push updates (WebSocket or Server-Sent Events).

## Tech stack

| Layer | Tools |
| --- | --- |
| Backend | Java 17 (Temurin 17), Spring Boot 3.3.5, Maven 3.9 |
| Frontend | Next.js 16.5.3 (App Router), React 19, TypeScript 5.9 (strict), Tailwind CSS 4 |
| UI | shadcn/ui (radix-ui), Lucide icons, Geist fonts, Sonner toasts |
| Data fetching | TanStack Query, Axios, Zod |
| Graph / motion | React Flow (Consensus page), Framer Motion |
| Deployment | Docker single-container backend (Render-compatible) with public gateway; self-hosted Next.js console |
| Quality | JUnit 5, Maven Surefire, ESLint, `tsc --noEmit`, API smoke script |

Dependencies are pinned in `frontend/package.json` with a lockfile. No paid API,
database or hosted service is required.

## Repository layout

```text
backend/                 Java 17 Spring Boot RaftDB node
  src/main/java/...      Raft, storage, KV, RPC, status, config
  src/test/java/...      unit tests and 3-node integration tests
gateway/                 JDK-only public gateway for single-container deployment
frontend/                Next.js RaftX Console
scripts/                 local cluster start/stop, verification and container launcher
docs/                    API contract and project notes
ARCHITECTURE.md          backend design details
DEPLOYMENT.md            single-container backend and self-hosted console deployment guide
Dockerfile               multi-stage image: 3 nodes + gateway
render.yaml              Render Blueprint (free plan, Docker runtime)
```

## Prerequisites

| Tool | Version used |
| --- | --- |
| Java | OpenJDK 17 (Temurin 17.0.20) |
| Maven | 3.9.11 |
| Node.js / npm | Node.js 26.15.1, npm 11.21.3 (console and verification scripts) |
| Shell | Git Bash on Windows, or bash on Linux/macOS, with `curl` (optional Docker for the image) |

No external database, cloud account or paid tool is needed for local
development.

## Quick start (local)

Run commands from the project root unless noted.

### 1. Build and test the backend

```bash
cd backend
mvn -B test                  # 149 tests, includes real 3-node integration tests
mvn -B package -DskipTests   # creates target/raftdb-0.1.0.jar
cd ..
```

### 2. Start the 3-node cluster

```bash
bash scripts/start-cluster.sh
bash scripts/stop-cluster.sh
```

`start-cluster.sh` builds the jar if missing, starts nodes on ports 8081, 8082
and 8083, and waits for `/status`. Logs go to `logs/node-<id>.log`, data goes to
`data/node-<id>/` and survives a normal stop/start. On Windows without bash,
run the three commands below in separate terminals (PowerShell works too):

```bash
java -jar backend/target/raftdb-0.1.0.jar --node.id=1 --node.port=8081 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
java -jar backend/target/raftdb-0.1.0.jar --node.id=2 --node.port=8082 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
java -jar backend/target/raftdb-0.1.0.jar --node.id=3 --node.port=8083 --node.peers=1@localhost:8081,2@localhost:8082,3@localhost:8083
```

Quick check:

```bash
curl http://localhost:8081/status
curl http://localhost:8081/health
curl -X PUT http://localhost:8081/kv/name -H 'Content-Type: application/json' -d '{"value":"raft"}'
curl "http://localhost:8082/kv/name?consistent=true"
curl -X DELETE http://localhost:8083/kv/name
```

### 3. Run the console

```bash
cd frontend
npm install
npm run dev                  # http://127.0.0.1:3000
# or production build:
npm run build && npm run start
```

In development, an unset or invalid `NEXT_PUBLIC_NODE_URLS` falls back to the
three local node URLs. In production (`next build`), unset or invalid values
leave the node list empty and the console displays a clear "Backend not
configured" banner.

### 4. Optional: run the full single-container stack locally (no Docker needed)

The container launcher can be exercised with the locally built jar and gateway
classes:

```bash
# build backend jar first, then compile the gateway
mkdir -p gateway/classes
javac -d gateway/classes gateway/src/main/java/com/raftx/gateway/PublicGateway.java
bash -c '
  PORT=10000 \
  RAFT_APP_DIR="$PWD/backend/target" \
  RAFT_JAR="$PWD/backend/target/raftdb-0.1.0.jar" \
  RAFT_GATEWAY_CLASSES="$PWD/gateway/classes" \
  RAFT_DATA_DIR="$PWD/data-container" \
  RAFT_LOG_DIR="$PWD/logs-container" \
  sh scripts/start-container.sh
'
# then build/run frontend with:
# NEXT_PUBLIC_NODE_URLS=http://localhost:10000/nodes/1,http://localhost:10000/nodes/2,http://localhost:10000/nodes/3
```

With Docker installed:

```bash
docker build -t raftx-backend .
docker run --rm -p 10000:10000 -e PORT=10000 \
  -e CORS_ALLOWED_ORIGINS=http://localhost:3000,http://localhost:10000 \
  raftx-backend
```

The Dockerfile is provided and follows the same launcher; the image build was
not executed in the authoring environment because Docker was unavailable there.

## Configuration

### Backend node properties

Command-line flags such as `--node.id=2` override `application.properties`.
Spring Boot relaxed binding also allows environment variables such as
`NODE_ID`, `NODE_PORT`, `NODE_PEERS`, `NODE_DATA_DIR`,
`NODE_RAFT_ELECTION_TIMEOUT_MIN_MS`, etc.

| Property | Default | Meaning |
| --- | --- | --- |
| `node.id` | `1` | Id used in `node.peers` |
| `node.port` | `8081` | Internal HTTP port (the gateway uses `$PORT`) |
| `node.host` | `localhost` | Host other nodes use to reach this node |
| `node.peers` | `1@localhost:8081,2@localhost:8082,3@localhost:8083` | All nodes, including this one |
| `node.data-dir` | `data/node-<id>` | Data folder |
| `node.raft.heartbeat-ms` | `150` | Leader heartbeat interval |
| `node.raft.election-timeout-min-ms` | `500` | Election timeout lower bound |
| `node.raft.election-timeout-max-ms` | `800` | Election timeout upper bound and leader majority-contact window |
| `node.raft.rpc-timeout-ms` | `300` | Timeout for node-to-node HTTP calls |
| `node.raft.write-timeout-ms` | `3000` | Write wait for commit / read wait for majority |
| `node.raft.snapshot-interval` | `100` | Applied entries before snapshot and log trim |
| `raftx.cors.allowed-origin-patterns` | `http://localhost:*,http://127.0.0.1:*` | CORS patterns; override with `CORS_ALLOWED_ORIGINS` |

### Container / gateway environment variables

All are optional; Render injects `PORT`. See `backend/.env.example`.

| Variable | Default | Meaning |
| --- | --- | --- |
| `PORT` | `10000` (Render sets it) | Public gateway port |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:*,http://127.0.0.1:*` | Allowed browser origins (gateway and nodes); add your self-hosted console origin here |
| `RAFTX_NODE_PORTS` | `8081,8082,8083` | Internal node ports by node id |
| `RAFTX_RATE_LIMIT_PER_10S` | `240` | Best-effort per-client request limit |
| `RAFTX_MAX_BODY_BYTES` | `65536` | Maximum proxied request body size |
| `RAFTX_GATEWAY_TIMEOUT_MS` | `8000` | Proxy timeout to a node |
| `NODE_JAVA_OPTS` | small-heap JVM flags set in launcher | Override node JVM flags |
| `RAFT_DATA_DIR`, `RAFT_LOG_DIR` | `/app/data`, `/app/logs` | Data and log folders in the container |

### Frontend environment variables

| Variable | Where | Default | Meaning |
| --- | --- | --- | --- |
| `NEXT_PUBLIC_NODE_URLS` | Frontend build and `npm run test:smoke` | Local dev fallback: `http://localhost:8081,http://localhost:8082,http://localhost:8083` | Comma-separated node base URLs in node-id order. Inlined at build time; rebuild/redeploy after changing. Production must set it, e.g. `https://<service>.onrender.com/nodes/1,https://<service>.onrender.com/nodes/2,https://<service>.onrender.com/nodes/3`. |

No secrets are required or committed. Public demo writes are protected only by
rate limits and input limits; see limitations below.

## API overview

Full contract: [docs/frontend/API_CONTRACT.md](docs/frontend/API_CONTRACT.md).

| Method | Path (node) | Path (public gateway) | Description |
| --- | --- | --- | --- |
| `GET` | `/status` | `/nodes/{1\|2\|3}/status` | Live Raft state: node id, address, dataDir, role, term, vote, leader, log/commit/snapshot indexes, heartbeat time, uptime, peers. |
| `GET` | `/health` | `/healthz` (gateway liveness) | Lightweight liveness check. |
| `GET` | `/kv/{key}` | `/nodes/{id}/kv/{key}` | Local read, or linearizable ReadIndex with `?consistent=true`. 404 if absent. |
| `PUT` | `/kv/{key}` | `/nodes/{id}/kv/{key}` | Body `{"value":"..."}`. Commits via leader; 200 `{"index":N,"term":T}`. |
| `DELETE` | `/kv/{key}` | `/nodes/{id}/kv/{key}` | Commits delete via leader; deleting a missing key still commits an entry. |
| `POST` | `/raft/request-vote`, `/raft/append-entries`, `/raft/install-snapshot` | **Blocked (403)** | Internal node-to-node Raft RPCs only. |

Errors from node controllers use `{"error":"..."}`, sometimes with `leaderId`
or `key`. Validation limits return 400 before touching the Raft log. A 503
"Write timed out before commit" does not prove the write did not commit; there
is no idempotency key, so the console never retries writes automatically.

Public gateway errors: 403 disallowed origin or blocked path, 405 unsupported
method, 413 body too large, 429 rate limit exceeded, 503 node starting/down.
See [docs/frontend/API_CONTRACT.md](docs/frontend/API_CONTRACT.md) for full
request/response details, including Spring-generated error shapes.

## Testing and verification

Only commands that were actually run are listed here (executed on 2026-12-28):

| Check | Command / method | Result |
| --- | --- | --- |
| Backend unit + integration tests | `cd backend && mvn -B test` | **PASS** — 149 tests, 0 failures, 0 errors (includes 6 real 3-node integration tests). |
| Gateway compile | `javac -d gateway/classes gateway/src/main/java/com/raftx/gateway/PublicGateway.java` | **PASS** |
| Single-container launcher (local equivalent) | `sh scripts/start-container.sh` with built jar + gateway classes, temp data/log dirs, `PORT=8090` | **PASS** — 3 nodes + gateway started; nodes reachable within a few seconds on this laptop. |
| API smoke through gateway | `NEXT_PUBLIC_NODE_URLS=http://localhost:8090/nodes/1,... npm run test:smoke` | **PASS** — 10/10 checks (status on 3 nodes, one leader, follower-forwarded write, consistent read, local reads, validation, delete). |
| Gateway security/CORS/limits | Node script against gateway | **PASS** — `/healthz`, `/raft` blocked 403, 9 path-traversal/encoded-slash variants blocked 403, allowed-origin CORS GET + preflight 204, unknown origin 403, unknown route 404, oversized value 400, oversized body 413, POST 405; valid write, consistent read and delete through `/nodes/1..3` passed once a leader was elected. |
| Gateway node-down and failover | Killed Node 3 (leader) process while stack ran | **PASS** — gateway returned 503 `{"error":"Node 3 is starting or unavailable","nodeId":3}` for Node 3 while `/healthz` stayed 200; Nodes 1–2 elected Node 2 at term 4 and PUT/consistent GET/DELETE through the gateway all succeeded. |
| Gateway rate limit | 320 requests with test `X-Forwarded-For` | **PASS** — 240 allowed, 80 returned 429. |
| Frontend typecheck | `cd frontend && npm run typecheck` | **PASS** |
| Frontend lint | `cd frontend && npm run lint` | **PASS** |
| Frontend production build with gateway URLs | `NEXT_PUBLIC_NODE_URLS=http://localhost:8090/nodes/1,... npm run build` | **PASS** |
| Frontend production build without env | `npm run build` (no `NEXT_PUBLIC_NODE_URLS`) | **PASS** — build succeeds; browser shows "Backend not configured", no requests to localhost nodes. |
| Browser UI check | Chromium via OpenCode browser against production build on `127.0.0.1:3000` + local container stack | **PASS** — Cluster showed 3/3 nodes, Node 3 leader, real term/log data, no console errors; KV form write on Node 1 (follower) forwarded and showed `Saved "browser-demo"` at log index 4, term 4; after stopping the stack the cold-start banner + Retry now appeared. |
| Docker image build / run | Not executed | **Not run** — Docker was not installed in this environment. Dockerfile uses official Maven/JRE images and the same launcher that was tested locally. |
| Live Render deployment | Not executed | **Not run** — requires the owner's Render account. See DEPLOYMENT.md. |

To repeat the backend tests:

```bash
cd backend && mvn -B test
```

To repeat the frontend checks:

```bash
cd frontend
npm run typecheck
npm run lint
npm run build
npm run test:smoke   # start a cluster (or point NEXT_PUBLIC_NODE_URLS at the gateway) first
```

The existing heavier verification script `scripts/verify-cluster.mjs` can be run
with Node when a jar is built; it starts fresh 3-process clusters and tests
elections, failover, snapshots, quorum loss and concurrency. It was not rerun in
this change set; the Maven integration suite covers the same core paths.

## Deployment

See [DEPLOYMENT.md](DEPLOYMENT.md) for the complete guide. Summary:

1. Push this repository to GitHub (already at `Nilesheligeti/RaftX`).
2. On Render (or any Docker host), create a free web service from the repo using
   the included `render.yaml` Blueprint (Docker runtime, free plan, health check
   `/healthz`). Wait for the deploy and copy `https://<service>.onrender.com`.
3. Build the Next.js console with `NEXT_PUBLIC_NODE_URLS` pointing at the three
   gateway URLs:
   `https://<service>.onrender.com/nodes/1,https://<service>.onrender.com/nodes/2,https://<service>.onrender.com/nodes/3`,
   then host the console yourself (for example behind an HTTPS reverse proxy or
   on any Node host). Env vars are inlined at build time, so rebuild after
   changing them. Add the console's exact origin to `CORS_ALLOWED_ORIGINS` on
   the backend.
4. Check the console: Cluster shows 3/3 nodes and one leader; `/kv` writes go
   through the gateway; `/nodes/1/raft/append-entries` returns 403.

Why this shape:

- **Self-hosted Next.js console** runs for free as a Node server or behind any
  HTTPS reverse proxy, against the deployed backend gateway.
- **Render Free Web Service** gives one public HTTPS container with 512 MB RAM
  and 0.1 CPU, spins down after 15 minutes idle (about a minute to wake), and has
  an ephemeral filesystem. Running three independent free services would exceed
  the 750 free instance-hours per workspace per month and break when one sleeps;
  a single container with three internal processes keeps the cluster alive as a
  unit and fits the free plan. The trade-off is that all three nodes share one
  host and one failure domain, and data resets when the free service restarts or
  redeploys.
- **Hugging Face Docker Spaces** are not used: current Hugging Face docs require
  a paid PRO plan for Docker/Gradio Spaces even on free CPU hardware.
- **Oracle Cloud Always Free** is an optional more durable alternative (it needs
  card verification and runs an always-on VM); steps are outlined in
  DEPLOYMENT.md.

## Limitations and security notes

This is a portfolio demo, not a production database:

- **Public writes/deletes:** there is no authentication or user accounts. Anyone
  with the URL can read, write and delete keys within the rate limit. Do not
  store personal or sensitive data.
- **Ephemeral data on Render Free:** the filesystem resets on restart, spin-down
  wake or redeploy. Local runs persist in `data/node-<id>/`.
- **Single host:** the three Raft processes tolerate a process failure and show
  real Raft behaviour, but all three share one Render container and one disk.
  Losing the host loses the cluster until Render restarts it (with empty data).
- **Cold starts:** Render Free sleeps after 15 minutes without traffic; the first
  request can take ~30–60 seconds. The console retries and shows a clear banner.
- **Limits are best-effort:** rate limiting uses a per-client in-memory sliding
  window keyed by `X-Forwarded-For`/peer address; it is not a distributed limiter
  and can be bypassed by spoofing headers. Backend key (256) and value (8192)
  limits and gateway body limits (65,536 bytes) are enforced server-side.
- **No app-level TLS or auth:** TLS terminates at the deployment host/reverse
  proxy; node-to-node traffic stays on localhost inside the container. Direct
  local nodes have no auth, and internal `/raft/*` endpoints are only safe
  because the gateway does not route them.
- **No key listing, metrics, log viewer, node controls or idempotency.**
- The default 512 MB container runs three small JVMs with constrained heaps
  (`NODE_JAVA_OPTS`); memory is tight and Render may be slow on 0.1 CPU.
  If deployments restart from OOM, lower `-Xmx`/`-XX:MaxMetaspaceSize` in
  `NODE_JAVA_OPTS` or use the Oracle VM option.

More design details are in [ARCHITECTURE.md](ARCHITECTURE.md) and
[docs/frontend/API_CONTRACT.md](docs/frontend/API_CONTRACT.md).
