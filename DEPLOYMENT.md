# Deploying RaftX for ₹0

This guide connects the existing Next.js console on Vercel
(<https://raft-x.vercel.app/>) to a real three-node RaftDB cluster running in one
free Render Web Service container.

> **Current status:** the Dockerfile, Render Blueprint, gateway, CORS, health
> endpoint and console changes are implemented and tested locally. The actual
> Render and Vercel deployments have **not** been performed from this workspace
> because they require the repository owner's accounts. Follow the steps below
> once to make the public URL fully live.

## 1. Architecture and free-tier facts

```text
Browser
  └─ https://raft-x.vercel.app  (Vercel Hobby, Next.js static console)
        └─ HTTPS /nodes/1/status, /nodes/1/kv/{key}, ... (three base URLs)
              └─ Render Free Web Service (one Docker container, one public port $PORT)
                    ├─ PublicGateway  (CORS, rate limit, body limit, allowlist, /healthz)
                    ├─ RaftDB node 1  (127.0.0.1:8081, internal only)
                    ├─ RaftDB node 2  (127.0.0.1:8082, internal only)
                    └─ RaftDB node 3  (127.0.0.1:8083, internal only)
```

Why one container with three nodes instead of three free services:

- The three node processes still use the real Raft HTTP RPCs on localhost, elect
  a real leader and replicate the real log. The gateway maps the three public
  node paths (`/nodes/1`, `/nodes/2`, `/nodes/3`) to the three internal ports so
  the existing console can keep polling each node separately.
- Render's free web services spin down after inactivity and have no persistent
  disk on the free plan. Three independent free services would consume more than
  the free monthly instance-hour allowance if kept alive and would break quorum
  when one sleeps. One container keeps the cluster as a unit.
- The trade-off is explicit: all three nodes share one host, 0.1 CPU, 512 MB RAM
  and an ephemeral filesystem. It demonstrates real Raft behaviour, but it is not
  a multi-host fault-tolerance claim. Data resets when Render spins the service
  down and wakes it, redeploys it, or restarts it.

Hosting facts checked against official documentation on 2026-12-28:

| Platform | Free option | Relevant facts | Used here? |
| --- | --- | --- | --- |
| Render | Free Web Service | 750 instance hours per workspace per month, 0.1 CPU / 512 MB RAM, spins down after 15 minutes without traffic (about a minute to wake), ephemeral filesystem and no persistent disk on free, public HTTPS URL included. | **Yes** — backend container. |
| Vercel | Hobby | Existing Next.js console hosting, HTTPS included. | **Yes** — frontend. |
| Hugging Face Spaces | Docker/Gradio Spaces | Current docs require a paid PRO plan for Docker/Gradio Spaces even on free CPU Basic hardware; only Static Spaces are free. | No. |
| Oracle Cloud | Always Free | Always Free-eligible compute/network resources, including Ampere A1 shapes within home-region limits; account/card verification is required. See the optional alternative in section 7. | Optional. |

Official references:

- Render free plan: <https://render.com/docs/free>
- Render web services and port binding: <https://render.com/docs/web-services>
- Render Blueprint YAML: <https://render.com/docs/blueprint-spec>
- Vercel environment variables: <https://vercel.com/docs/projects/environment-variables>
- Oracle Always Free resources: <https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm>
- Next.js environment variables: <https://nextjs.org/docs/app/guides/environment-variables>

No paid API, database or secret is required.

## 2. Push the repository

The repository is already connected to GitHub
(`https://github.com/Nilesheligeti/RaftX.git`). Commit and push these changes so
Render can see `render.yaml`, `Dockerfile`, `gateway/` and
`scripts/start-container.sh` at the repository root:

```bash
git status
git add .
git commit -m "Add zero-cost deployment gateway and console improvements"
git push origin main
```

The production container is built from the repository root. Do not add any
secrets to the repo; none are needed.

## 3. Deploy the backend on Render Free

### Option A — Blueprint (recommended)

`render.yaml` in the repository root defines a free Docker web service named
`raftx-backend` with health check `/healthz` and the CORS/rate-limit variables.

1. Sign in to <https://dashboard.render.com/> (no credit card is required for a
   free web service).
2. Choose **New +** → **Blueprint**.
3. Connect the GitHub repository (authorize Render for the repo if asked).
4. Select the repository and keep the Blueprint path `render.yaml` at the repo
   root.
5. Review the service: runtime **Docker**, plan **Free**, health check path
   `/healthz`, Dockerfile path `./Dockerfile`, Docker context `.`.
6. Click **Apply** / **Create**. The first build compiles the Maven jar, compiles
   the gateway class, pulls the JRE image and starts three JVM nodes plus the
   gateway. It can take several minutes on the free CPU.
7. Wait until the service shows **Live**. Copy its public URL, usually
   `https://raftx-backend.onrender.com` (Render appends a suffix if the name is
   already taken).

### Option B — Manual Web Service

If you prefer not to use the Blueprint:

1. **New +** → **Web Service** → connect the same repository.
2. Name: `raftx-backend` (or any available name).
3. Runtime: **Docker**.
4. Dockerfile path: `./Dockerfile`; Docker build context: `.`.
5. Instance type: **Free**.
6. Health check path: `/healthz`.
7. Add environment variables:
   - `CORS_ALLOWED_ORIGINS` =
     `https://raft-x.vercel.app,http://localhost:*,http://127.0.0.1:*`
   - `RAFTX_RATE_LIMIT_PER_10S` = `240` (optional; this is the default)
8. Click **Create Web Service**.

Render injects `PORT` automatically. The gateway listens on `0.0.0.0:$PORT`;
the three nodes bind inside the container to ports 8081, 8082 and 8083 and are
not directly reachable from the internet.

### First-deploy checks

Replace `<backend>` with your Render URL (no trailing slash):

```bash
# 1. Gateway liveness: 200 {"status":"UP","service":"raftx-gateway"}
curl -i https://<backend>/healthz

# 2. Three real nodes; one should be LEADER and two FOLLOWERS
curl -s https://<backend>/nodes/1/status
curl -s https://<backend>/nodes/2/status
curl -s https://<backend>/nodes/3/status

# 3. Write through node 1, read consistently from node 2, delete through node 3
curl -s -X PUT https://<backend>/nodes/1/kv/deploy-check \
  -H 'Content-Type: application/json' -d '{"value":"hello raftx"}'
curl -s "https://<backend>/nodes/2/kv/deploy-check?consistent=true"
curl -s -X DELETE https://<backend>/nodes/3/kv/deploy-check

# 4. Internal Raft RPC must be blocked by the public gateway (expect 403)
curl -i -X POST https://<backend>/nodes/1/raft/append-entries \
  -H 'Content-Type: application/json' -d '{}'

# 5. CORS preflight for the Vercel origin (expect 204 + access-control-allow-origin)
curl -i -X OPTIONS https://<backend>/nodes/1/kv/deploy-check \
  -H 'Origin: https://raft-x.vercel.app' \
  -H 'Access-Control-Request-Method: PUT' \
  -H 'Access-Control-Request-Headers: content-type'

# 6. Safety limits (expect 400 for oversized value; 429 only after spamming)
python - <<'PY'
import json, urllib.request
body = json.dumps({"value": "v" * 8193}).encode()
req = urllib.request.Request("https://<backend>/nodes/1/kv/too-big", data=body,
    headers={"Content-Type": "application/json"}, method="PUT")
try:
    urllib.request.urlopen(req)
except urllib.error.HTTPError as e:
    print(e.code, e.read().decode())
PY
```

Notes:

- If the service has been idle for 15 minutes, the first request wakes it and
  can take ~30–60 seconds. `/healthz` and node `/status` may fail or return 503
  while the container starts; wait and retry. The console shows a "Backend is
  starting or unreachable" banner with a Retry button.
- On a free service, `/app/data` is ephemeral. Every restart or wake from sleep
  starts with empty KV data and a fresh Raft term/log.
- The container runs as a non-root user and logs are visible in the Render
  **Logs** tab. The launcher prints one line per node and the gateway port.
- If Render reports the container out of memory during startup, the usual fix is
  lower JVM limits: add `NODE_JAVA_OPTS` in Render's environment with smaller
  values such as
  `-Xms8m -Xmx48m -XX:MaxMetaspaceSize=56m -XX:ReservedCodeCacheSize=20m -Xss512k -XX:+UseSerialGC -XX:TieredStopAtLevel=1`
  (or use the Oracle VM option in section 7 for more memory).

## 4. Connect the Vercel frontend

The existing Vercel project is at <https://raft-x.vercel.app/>. Next.js inlines
`NEXT_PUBLIC_*` variables at **build time**, so changing the variable alone is
not enough — you must trigger a new deployment.

1. Open the project in <https://vercel.com/dashboard>.
2. Go to **Settings** → **Environment Variables**.
3. Add a new variable:
   - Key: `NEXT_PUBLIC_NODE_URLS`
   - Value (exact, comma-separated, no spaces needed):
     ```text
     https://<backend>/nodes/1,https://<backend>/nodes/2,https://<backend>/nodes/3
     ```
   - Environments: **Production** (and **Preview** only if you will also add the
     preview origin to `CORS_ALLOWED_ORIGINS`; otherwise previews show the
     "Backend not configured" banner).
4. Save.
5. Go to **Deployments** → open the latest deployment → **⋯** → **Redeploy**.
   Confirm **Use existing Build Cache** is off if the old value still appears so
   the new public env is inlined into the client bundle.
6. Wait for the deployment to become Ready, then open
   <https://raft-x.vercel.app/> and hard-refresh.

You should see:

- Cluster page: **Nodes reachable 3 / 3**, one **LEADER**, real terms/indexes and
  replication rows. No values are fake or illustrative.
- Browser DevTools → Network: requests go to
  `https://<backend>/nodes/1/status` etc., **not** `http://localhost:8081`.
- KV page: "Public demo data" notice; Save/Read/Delete work through the gateway.
  A write sent to a follower is forwarded to the leader by the backend.
- Stop the backend or wait for Render sleep and reload: the console shows
  "Backend is starting or unreachable" and a **Retry now** button; after the
  service wakes, the next poll reconnects automatically.

Important details:

- Never use `http://` backend URLs on the HTTPS Vercel page; browsers block mixed
  content. Always use the `https://<backend>/...` URLs.
- If you later add a custom frontend domain, add its exact origin (or a safe
  pattern) to `CORS_ALLOWED_ORIGINS` on Render and save/deploy the service. The
  default allowlist covers `https://raft-x.vercel.app` and localhost only.
- If the page shows **Backend not configured**, `NEXT_PUBLIC_NODE_URLS` was
  missing/invalid at build time. Fix the Vercel variable and redeploy; the
  production build deliberately refuses to fall back to localhost.
- If the page shows 403/CORS errors in the browser console, check that
  `CORS_ALLOWED_ORIGINS` on Render contains `https://raft-x.vercel.app` and that
  Render finished restarting after the env change.
- If new variables are added to Vercel for Production, remember that every
  change requires a new deployment to affect the client bundle.

## 5. Local verification without cloud accounts

You can exercise exactly the same request path locally before deploying:

```bash
# Build backend + gateway
cd backend && mvn -B package -DskipTests && cd ..
mkdir -p gateway/classes
javac -d gateway/classes gateway/src/main/java/com/raftx/gateway/PublicGateway.java

# Start 3 internal nodes + gateway on port 10000
PORT=10000 \
RAFT_JAR="$PWD/backend/target/raftdb-0.1.0.jar" \
RAFT_GATEWAY_CLASSES="$PWD/gateway/classes" \
RAFT_DATA_DIR="$PWD/data-container" \
RAFT_LOG_DIR="$PWD/logs-container" \
sh scripts/start-container.sh

# In another terminal: build and run the console against the gateway
cd frontend
NEXT_PUBLIC_NODE_URLS=http://localhost:10000/nodes/1,http://localhost:10000/nodes/2,http://localhost:10000/nodes/3 npm run build
npm run start
# open http://127.0.0.1:3000
```

If Docker is installed, the same container can be built and run with:

```bash
docker build -t raftx-backend .
docker run --rm -p 10000:10000 -e PORT=10000 \
  -e CORS_ALLOWED_ORIGINS=http://localhost:3000,http://localhost:10000 \
  raftx-backend
```

The local launcher was run and browser-tested in this workspace. The Docker
image build itself was **not** executed here because Docker was not installed in
the authoring environment.

## 6. Updating, rollback and data

- **Update backend:** push to the connected branch; Render rebuilds and
  redeploys. On the free plan, the new deploy replaces the container and starts
  with empty ephemeral data.
- **Rollback backend:** Render Dashboard → service → **Deploys** → choose a
  previous deploy → **Rollback**.
- **Update frontend:** push or change Vercel env → redeploy. Use Vercel's
  deployment history to roll back the console.
- **Reset local data:** stop the local cluster and delete `data/` (or
  `data-container/` when using the container launcher).
- **Persistence on Render Free:** not available. If durable demo data is
  required, use the Oracle VM alternative or a paid Render disk/service; do not
  assume data survives sleep.

## 7. Alternative: Oracle Cloud Always Free VM

Oracle Cloud's Always Free tier can host the same Docker container on an
always-on VM with more RAM and persistent disk. This is optional and not
required for the Render path. Check the current Always Free limits and home
region rules on Oracle's official page before provisioning; Oracle requires
account and card verification even for Always Free resources.

High-level steps:

1. Create an account and choose an Always Free-eligible compute shape/region
   (check the current Ampere A1 allowances in the console and docs).
2. Launch an Ubuntu VM and allow inbound TCP 80/443 in the security list/NSG.
3. Install Docker, clone this repo, and build the image:
   `docker build -t raftx-backend .`
4. Run the container with a persistent named volume and a restart policy:
   ```bash
   docker run -d --name raftx --restart unless-stopped \
     -p 127.0.0.1:10000:10000 \
     -e PORT=10000 \
     -e CORS_ALLOWED_ORIGINS=https://raft-x.vercel.app \
     -v raftx-data:/app/data \
     raftx-backend
   ```
   Using `-v raftx-data:/app/data` preserves Raft node data across container
   restarts on the VM's persistent disk.
5. Put an HTTPS reverse proxy in front of the container. Vercel is HTTPS, so the
   backend must also be HTTPS; plain `http://<vm-ip>:10000` would be blocked as
   mixed content. For example, install Caddy and point a domain at the VM:
   ```caddyfile
   backend.example.com {
     reverse_proxy 127.0.0.1:10000
   }
   ```
   Caddy obtains and renews the TLS certificate; then use
   `https://backend.example.com/nodes/1,...` as `NEXT_PUBLIC_NODE_URLS` and add
   the frontend origin to `CORS_ALLOWED_ORIGINS`.
6. Remember this is still three processes on one VM: it survives process
   crashes and traffic spikes, but a VM failure is still a single failure
   domain for the whole cluster.

## 8. Security limits and known limitations

What is protected:

- Public gateway allowlist: only `/status`, `/kv/*`, `/healthz`; `/raft/*` is
  never routed (returns 403).
- CORS allowlist via `CORS_ALLOWED_ORIGINS`; unknown browser origins get 403.
- Key ≤ 256 chars, value ≤ 8192 chars (backend), body ≤ 65,536 bytes (gateway).
- Best-effort per-client rate limit (default 240 requests per 10 s).
- Container runs as a non-root user; no secrets are stored in the repo; Render
  terminates TLS.

What is **not** protected / not provided:

- No user accounts or authentication. Anyone can write/delete public demo keys
  within the rate limit. Do not store private or sensitive data.
- Rate limiting is in-memory per container and uses `X-Forwarded-For`; it is a
  basic abuse guard, not a hardened billing-grade limiter.
- No durable storage on Render Free; data resets on spin-down/redeploy.
- Single-host deployment on Render; no multi-node high availability across
  machines.
- No key listing, metrics, audit log, idempotency or admin API.
- The three JVMs share 0.1 CPU / 512 MB on Render Free; startup is slow compared
  with local runs and first requests after sleep can take ~30–60 seconds.

## 9. Verification status (be honest about what was and wasn't run)

| Item | Status |
| --- | --- |
| Backend unit/integration tests (149 tests) | **Passed locally** with `mvn -B test` on 2026-12-28. |
| Gateway compile and local 3-node container launcher | **Passed locally** with temp data/log dirs on port 8090. |
| API smoke test through gateway | **Passed** — 10/10 checks. |
| Gateway security/CORS/limit checks | **Passed** — 10/10 checks; rate limit produced 240 × 200 and 80 × 429. |
| Frontend typecheck, lint, production builds | **Passed** with and without `NEXT_PUBLIC_NODE_URLS`. |
| Browser UI test (Chromium) against local gateway stack | **Passed** — 3/3 nodes, live status, write via follower forwarded, cold-start banner; production build without env shows configuration banner. |
| Docker image build | **Not run** — Docker was unavailable in the authoring environment. |
| Live Render deployment | **Not run** — requires your Render account; follow section 3. |
| Live Vercel env update/redeploy | **Not run** — requires your Vercel account; follow section 4. |

After completing sections 3 and 4, mark the live verification checks in section
3 (First-deploy checks) and section 4 (browser checks) as done in your own notes.
Until then, the existing public Vercel site is not connected to a backend.
