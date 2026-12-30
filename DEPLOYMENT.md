# RaftX Production Deployment Guide

RaftX runs as a **public Next.js console on Vercel Hobby** connected to a **single-container 3-node RaftDB cluster + public gateway on Render Free**. All Raft elections, log replication, snapshots, linearizable reads (`ReadIndex`), workload APIs, benchmarks, and node lifecycle controls run against the real Java 17 RaftDB processes.

> **Live Deployment Status (verified 2026-12-30)**
>
> - **Frontend (Vercel Hobby):** https://raft-x-abn9.vercel.app
> - **Backend (Render Free Docker):** https://raftx-backend-b9su.onrender.com
> - **Repository:** https://github.com/Nilesheligeti/RaftX.git (`main`)

---

## 1. Deployment Architecture

```mermaid
flowchart LR
    U["Browser"]
    FE["Vercel Hobby<br/>Next.js 16 RaftX Console<br/>raft-x-abn9.vercel.app"]
    GW["Render Free Web Service (Docker, 512 MB / 0.1 vCPU)<br/>PublicGateway on 0.0.0.0:$PORT<br/>CORS, rate limit, body limit, route allowlist, /healthz, /control/*"]
    N1["RaftDB Node 1<br/>127.0.0.1:8081<br/>(internal only)"]
    N2["RaftDB Node 2<br/>127.0.0.1:8082<br/>(internal only)"]
    N3["RaftDB Node 3<br/>127.0.0.1:8083<br/>(internal only)"]
    FS[("Ephemeral /app/data/node-{1,2,3}<br/>meta.properties, log.jsonl,<br/>snapshot.json, state.json")]

    U --> FE
    FE -->|"HTTPS /nodes/{1,2,3}/* & /control/*"| GW
    GW --> N1
    GW --> N2
    GW --> N3
    N1 <-->|"HTTP localhost /raft/*"| N2
    N2 <-->|"HTTP localhost /raft/*"| N3
    N1 <-->|"HTTP localhost /raft/*"| N3
    N1 --> FS
    N2 --> FS
    N3 --> FS
```

### Why this hosting architecture?
- **Serverless platforms cannot host RaftDB nodes** because Raft requires 3 persistent JVM processes running election timers, heartbeat loops, and low-latency node-to-node HTTP RPCs.
- **Single container on Render Free** keeps all 3 nodes together within the free `750 hrs/month` allowance (3 separate free web services would exceed free hours and break quorum when one sleeps).
- **No external database or WebSockets** are required: RaftDB stores state in per-node files, and the console uses 1-second HTTP polling (`GET /status`) plus 2-second control polling (`GET /control/status`).

---

## 2. Hosting Platforms & Verified Free-Tier Limitations

| Layer | Platform | Plan | Key limits & caveats |
| --- | --- | --- | --- |
| **Frontend** | Vercel | Hobby (Free, non-commercial) | Automatic HTTPS, native Next.js 16 App Router support, `100 GB/mo` bandwidth. |
| **Backend** | Render | Free Web Service (Docker) | `512 MB RAM`, `0.1 vCPU`, `750 hrs/mo`, sleeps after **15 min** idle (~50–60 s cold start), **ephemeral disk** (data resets on sleep/redeploy/restart). |

**Known trade-offs:**
- All 3 nodes share **one** container (`512 MB RAM`, `0.1 vCPU`). This demonstrates real Raft consensus, replication, failover, and catch-up, but is **not** multi-host fault tolerance.
- `/control/*` (`stop`, `restart`, `leader-failure`) and demo write APIs are intentionally public without authentication for interactive demonstration (guarded by quorum enforcement so nodes cannot be stopped below 2/3 reachable).
- For always-on hosting with persistent disks and higher CPU/RAM, consider deploying the same container on an **Oracle Cloud Always Free** VM.

---

## 3. Public Gateway Route Surface

`gateway/src/main/java/com/raftx/gateway/PublicGateway.java` listens on `$PORT` and enforces per-route HTTP methods, single-segment parameter validation, CORS, body size limits (`65,536` bytes), and rate limiting (`600 req / 10 s` per client IP):

| Public Path | Methods | Target |
| --- | --- | --- |
| `/healthz` | `GET`, `HEAD` | Gateway liveness |
| `/control/status` | `GET` | Supervised node states (`enabled`, `busy`, `nodes[]`) |
| `/control/leader-failure` | `POST` | Stop current leader (quorum-guarded) |
| `/nodes/{1\|2\|3}/stop`, `/nodes/{1\|2\|3}/restart` | `POST` | Stop or restart one managed node (quorum-guarded) |
| `/nodes/{1\|2\|3}/health`, `/nodes/{1\|2\|3}/status` | `GET` | Node health and Raft status + event journal |
| `/nodes/{1\|2\|3}/kv/{key}` | `GET`, `PUT`, `DELETE` | Key-value store (`?consistent=true` for ReadIndex) |
| `/nodes/{1\|2\|3}/bank/{create-account\|deposit\|withdraw\|transfer}` | `POST` | Banking workload |
| `/nodes/{1\|2\|3}/bank/balance` | `GET` | Banking balance read |
| `/nodes/{1\|2\|3}/cache/entries` | `POST` | Cache insert |
| `/nodes/{1\|2\|3}/cache/entries/{key}` | `GET`, `PUT`, `DELETE` | Cache read/update/delete |
| `/nodes/{1\|2\|3}/ecommerce/{products\|stock/update\|purchase}` | `POST` | E-commerce mutations |
| `/nodes/{1\|2\|3}/ecommerce/products/{productId}` | `GET` | Product lookup |
| `/nodes/{1\|2\|3}/ecommerce/products/{productId}/availability` | `GET` | Stock availability check |
| `/nodes/{1\|2\|3}/sessions` | `POST` | Create session |
| `/nodes/{1\|2\|3}/sessions/{sessionId}` | `GET`, `PUT`, `DELETE` | Read/update/delete session |
| `/nodes/{1\|2\|3}/sessions/{sessionId}/expire` | `POST` | Explicit session expiration |
| `/nodes/{1\|2\|3}/raft/*` | **Blocked (`403`)** | Internal node-to-node RPCs only |

---

## 4. Environment Variables (names only — no secrets required)

### Backend / Gateway (Render & Docker)
| Variable | Default / Production value | Purpose |
| --- | --- | --- |
| `PORT` | `10000` (injected by Render) | Public gateway HTTP port |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:*,http://127.0.0.1:*,https://raft-x-abn9.vercel.app` | Comma-separated allowed browser origins |
| `RAFTX_MANAGE_NODES` | `1` (set by `start-container.sh`) | Enables `/control/*` child-node supervision |
| `RAFTX_RATE_LIMIT_PER_10S` | `600` | Per-IP sliding-window request limit |
| `RAFTX_MAX_BODY_BYTES` | `65536` | Max request body size in bytes |
| `RAFTX_GATEWAY_TIMEOUT_MS` | `8000` | Proxy timeout per node request (ms) |
| `RAFTX_NODE_START_TIMEOUT_MS` | `60000` | Max wait for a restarting node on low CPU (ms) |
| `RAFTX_NODE_STOP_TIMEOUT_MS` | `5000` | Graceful stop wait before force kill (ms) |
| `NODE_RAFT_HEARTBEAT_MS` | `250` (container) / `150` (local) | Leader heartbeat interval |
| `NODE_RAFT_ELECTION_TIMEOUT_MIN_MS` | `1000` (container) / `500` (local) | Election timeout lower bound |
| `NODE_RAFT_ELECTION_TIMEOUT_MAX_MS` | `1800` (container) / `800` (local) | Election timeout upper bound |
| `NODE_RAFT_RPC_TIMEOUT_MS` | `1000` (container) / `300` (local) | Inter-node HTTP RPC timeout |
| `NODE_RAFT_WRITE_TIMEOUT_MS` | `5000` (container) / `3000` (local) | Commit / ReadIndex wait timeout |
| `NODE_JAVA_OPTS` | `-Xms16m -Xmx64m -XX:MaxMetaspaceSize=56m -XX:ReservedCodeCacheSize=20m -Xss512k -XX:+UseSerialGC -XX:TieredStopAtLevel=1` | Per-node JVM tuning for 512 MB containers |
| `GATEWAY_JAVA_OPTS` | `-Xms16m -Xmx48m -XX:MaxMetaspaceSize=32m -XX:ReservedCodeCacheSize=16m -Xss512k -XX:+UseSerialGC -XX:TieredStopAtLevel=1` | Gateway JVM tuning |

### Frontend (Vercel — inlined at build time)
| Variable | Production value | Purpose |
| --- | --- | --- |
| `NEXT_PUBLIC_NODE_URLS` | `https://raftx-backend-b9su.onrender.com/nodes/1,https://raftx-backend-b9su.onrender.com/nodes/2,https://raftx-backend-b9su.onrender.com/nodes/3` | Comma-separated node base URLs |
| `NEXT_PUBLIC_CONTROL_URL` | `https://raftx-backend-b9su.onrender.com` (optional) | Control API origin (auto-derived from `NEXT_PUBLIC_NODE_URLS`) |

---

## 5. Build, Startup & Docker Commands

### Cloud build & startup
- **Render backend:** uses `render.yaml` (`runtime: docker`, `dockerfilePath: ./Dockerfile`, `healthCheckPath: /healthz`, entrypoint `/app/start-container.sh`).
- **Vercel frontend:** Root Directory `frontend`, Framework Preset `Next.js`, Build Command `npm run build`, default output directory (`.next`).

### Local Docker test (production parity, 512 MB cap)
```bash
docker compose up --build
```
Starts the single-container gateway + 3 managed RaftDB nodes on `http://localhost:10000` with a persistent local volume (`raftx-data:/app/data`) and healthcheck `GET /healthz`.

### Local development (without Docker)
```bash
# Backend + gateway (supervised mode with /control/* enabled)
bash scripts/start-supervised-cluster.sh
bash scripts/stop-supervised-cluster.sh

# Frontend console
cd frontend
npm install
npm run dev   # http://127.0.0.1:3000
```

---

## 6. Verified Production Smoke Test Summary (2026-12-30)

- `GET /healthz` → `200 {"status":"UP","service":"raftx-gateway"}`
- All 3 nodes healthy with 1 elected leader (`FOLLOWER / LEADER / FOLLOWER`)
- CORS `OPTIONS` (`GET`/`POST`/`PUT`/`DELETE`) + `GET /nodes/1/status` allow `https://raft-x-abn9.vercel.app`; unknown origins return `403`
- Internal `/nodes/1/raft/append-entries` and traversal paths return `403`; wrong HTTP methods return `405`
- Cross-node replicated APIs verified: **KV**, **Banking**, **Cache**, **E-commerce**, **Sessions**
- Leader failure (`POST /control/leader-failure`) → new leader elected in **1 s** → writes succeeded during 2/3 quorum → restarted old leader rejoined in **34.7 s** and caught up to committed state
- Mini benchmark (10 writes + 10 consistent reads through leader): **10/10 writes** (avg `381 ms`) and **10/10 reads** (avg `469 ms`)
- All 8 Vercel frontend routes (`/`, `/nodes`, `/kv`, `/consensus`, `/benchmark`, `/visualization`, `/banking`, `/workloads`) returned HTTP `200`

---

## 7. Troubleshooting Guide

| Symptom | Cause | Fix |
| --- | --- | --- |
| Console shows **"Backend not configured"** | `NEXT_PUBLIC_NODE_URLS` missing at build time | Set `NEXT_PUBLIC_NODE_URLS` in Vercel Environment Variables and **redeploy** (Next.js inlines `NEXT_PUBLIC_*` at build time). |
| Browser console shows **CORS / `403 Origin is not allowed`** | Frontend origin not in `CORS_ALLOWED_ORIGINS` | Add the exact HTTPS origin (no trailing slash, no spaces) to `CORS_ALLOWED_ORIGINS` on Render and save to redeploy. |
| Console shows **"Backend is starting or unreachable"** for ~30–60 s | Render Free spun down after 15 min idle | Wait ~30–60 s and click **Retry now**; `/nodes/{id}/status` may return `503` while the 3 JVMs finish booting. |
| **`504 Gateway Timeout`** on node restart | Node restart on `0.1 vCPU` exceeded default 20 s timeout | Ensure `RAFTX_NODE_START_TIMEOUT_MS=60000` is set on Render (included in `render.yaml` and `start-container.sh`). |
| **`/banking` or `/workloads` returns `403` or `405`** | Running an older gateway build | Ensure `PublicGateway.java` includes the `/bank/*`, `/cache/*`, `/ecommerce/*`, `/sessions*` allowlist and `POST` in `PROXY_METHODS`. |
| Container crashes with `exec /app/start-container.sh: no such file or directory` | CRLF (`\r\n`) line endings in shell script | `.gitattributes` enforces LF and `Dockerfile` runs `sed -i 's/\r$//' /app/start-container.sh`. |
| Container killed with **OOM** on startup | Memory spike across 4 JVMs on 512 MB | Lower `NODE_JAVA_OPTS` on Render (e.g., `-Xms8m -Xmx48m -XX:MaxMetaspaceSize=52m -XX:ReservedCodeCacheSize=20m -Xss512k -XX:+UseSerialGC -XX:TieredStopAtLevel=1`). |
| Data disappeared after idle period | Render Free ephemeral filesystem | Expected on the free tier. Use an always-on host with persistent volumes (e.g., Oracle Always Free) for durable restarts. |
| **`429 Rate limit exceeded`** during heavy benchmark | Per-IP rate limit hit (`600 req / 10 s`) | Reduce benchmark concurrency or raise `RAFTX_RATE_LIMIT_PER_10S` on Render. |
