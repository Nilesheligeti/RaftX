# RaftX Console Component Architecture

## 1. Selected Pages and Why

Only pages supported by real backend APIs are in scope. The backend has no
history, metrics, logs, auth, node controls or key-listing API, so pages for
those features are not built.

| Route | Page | Why it exists | Backend source | Status |
| --- | --- | --- | --- | --- |
| `/` | **Cluster Overview** | Shows the whole cluster at a glance: reachability, leader, terms, heartbeat health, log/commit/snapshot progress and leader replication lag. This is the main operational page. | `GET /status` on all three nodes | Implemented |
| `/nodes` | **Nodes** | Read-only detailed view of each node's identity and Raft state, with a detail sheet per node. There is no start/stop/restart API, so this page is intentionally read-only. | `GET /status` | Implemented |
| `/kv` | **Key-Value Explorer** | The only data operations the backend exposes: local GET, linearizable GET, PUT and DELETE on a chosen key and node. Includes delete confirmation, result panel, toast feedback and session history. | `GET/PUT/DELETE /kv/{key}` | Implemented |
| `/consensus` | **Raft Consensus** | A focused view of consensus state: roles, votes, terms, commit and snapshot progress, and a React Flow leader-to-peer topology. Explains how the cluster is behaving using real status fields. | `GET /status` (no `/raft/*` calls from the browser) | Implemented |

Pages **not created** because no backend feature exists:

- Replicated Logs / Activity / History: no log or event API.
- Monitoring: no metrics endpoint and no time-series data; the overview already
  shows live health.
- Settings: no runtime configuration API; only startup flags exist. Client
  connection URLs come from environment variables and are documented in the
  README, not edited in the UI.
- Login/Users: no auth.
- Cluster controls: no start, stop, restart, force-election or snapshot APIs.

## 2. Page Purpose Details

### Cluster Overview (`/`)

- Cluster summary: reachable count, leader summary, split-leader warning,
  highest term, highest commit index.
- Three node cards: identity, role badge, heartbeat freshness, term, leader,
  vote, last/commit/snapshot indexes, uncommitted and retained-entry counts,
  uptime.
- Leader replication table: peer role (from that peer's own status), address,
  `matchIndex`, `nextIndex`, lag. Shows no table when there is no single leader.
- Refresh now in the top bar; auto-poll every second.
- No write controls on this page.

### Nodes (`/nodes`, implemented)

- Read-only table of all configured nodes with identity, role, term, leader,
  vote, log/commit/snapshot, uncommitted entries, uptime and heartbeat age.
- Per-node detail sheet using the same `/status` payload. No actions that the
  backend cannot do.
- Unreachable nodes stay as rows with a role badge, the error text and dashes.

### Key-Value Explorer (`/kv`, implemented)

- Node selector showing live role or unreachable state from cached status,
  with a suggestion to switch to the reported leader.
- Actions: PUT, GET local, GET consistent, DELETE, plus a local Clear form.
- Delete opens an AlertDialog confirmation naming the key and node.
- Result panel with interpreted errors (400, 404, 503 leader hints, write and
  read timeouts, network failures, malformed replies).
- Toasts for every request outcome.
- Session request history table from real requests in this browser tab.
- Find key is manual entry only: there is no list/scan API, so no fake key tree.

### Raft Consensus (`/consensus`, implemented)

- Role and term strip across nodes; term disagreement and split-leader notices.
- Commit/snapshot progress per node (CSS progress bars derived from real
  indexes, not fabricated percentages beyond index arithmetic).
- Topology drawn with React Flow: configured nodes with role, term and
  reachability; leader-to-peer links from the leader's peer list labeled with
  match index and lag. No invented latency or health edges.
- Role and vote table. No log entry list, because no API exposes entries.

## 3. Directory Structure

```
frontend/
  package.json, next.config.ts, tsconfig.json, eslint.config.mjs
  postcss.config.mjs, components.json, .env.example
  src/
    app/
      layout.tsx            root layout, fonts, providers, app shell
      page.tsx              Cluster Overview
      nodes/page.tsx        planned route shell
      kv/page.tsx           planned route shell
      consensus/page.tsx    planned route shell
      globals.css           Tailwind 4, tokens, base styles
    components/
      layout/
        app-shell.tsx       sidebar + topbar + main
        sidebar.tsx         desktop navigation
        mobile-nav.tsx      mobile sheet navigation
        topbar.tsx          page title, live/refresh, theme
        page-header.tsx     reusable page heading
        planned-page.tsx    honest next-phase empty state
      ui/                   shadcn/ui components (button, card, badge, ...)
      theme-provider.tsx    next-themes wrapper
      theme-toggle.tsx
      providers.tsx         QueryClientProvider + ThemeProvider + Toaster
    hooks/
      use-now.ts            ticking clock for heartbeat age
      use-mounted.ts        hydration-safe client-only flag
    features/
      cluster/
        components/
          cluster-overview.tsx
          cluster-summary.tsx
          node-card.tsx
          leader-peer-table.tsx
          node-skeleton.tsx
        hooks/
          use-cluster-status.ts
        lib/
          derive.ts         derived cluster facts (leader, reachable, lag)
        components/         (future feature components)
    config/
      env.ts                node URL configuration from env
      nav.ts                single source for navigation items
    lib/
      api/
        http.ts             axios factories and error helpers
        nodes.ts            GET /status service
        kv.ts               KV service (ready for KV page)
      query/
        query-client.ts
        query-keys.ts
      schemas/
        status.ts           Zod schema for NodeStatus
        kv.ts               Zod schemas for KV replies/errors
      utils.ts              cn()
      format.ts             number/time/uptime/heartbeat formatting
    types/
      api.ts                backend response interfaces
      cluster.ts            UI cluster view models (real + derived only)
```

Rules:
- Routes stay thin; data and presentation live in feature modules.
- Shared primitives live in `components/ui`; layout chrome in `components/layout`.
- API calls exist only in `lib/api`. Components never call axios directly.
- Zod schemas validate all successful backend payloads and key error bodies.
- Feature hooks own TanStack Query; UI components receive plain props.
- No barrel files that hide dependency direction; direct imports are fine.

## 4. Component Hierarchy (Base Phase)

```
RootLayout
  Providers (QueryClientProvider + ThemeProvider + MotionConfig + Toaster)
    AppShell
      SkipLink
      Sidebar (desktop)
        Brand
        NavItem[] (active by usePathname, planned routes clearly shown)
        Cluster env note (configured node URLs)
      MobileNav (Sheet, same nav)
      Topbar
        Mobile menu trigger
        Breadcrumb / page title
        Live status chip (isFetching)
        Refresh button (invalidate status queries)
        ThemeToggle
      Main
        ClusterOverviewPage (/)
          PageIntro (title, description, auto-refresh note)
          ClusterSummary
            StatCard[Reachable, Leader, Highest term, Commit height]
            StatusAlert (no leader / split leaders / all unreachable)
          NodeGrid
            NodeCard × configured nodes
              NodeSkeleton (loading)
              UnreachableState (error)
              RoleBadge, HeartbeatIndicator, StatGrid
          LeaderPeerTable (single leader) | NoLeaderState
        NodesPage / KvPage / ConsensusPage (PlannedPage shell for now)
```

## 5. API-to-Component Mapping

| API call | Service | Hook / query key | Consumers | Refresh |
| --- | --- | --- | --- | --- |
| `GET /status` per configured node | `fetchNodeStatus(baseUrl)` in `lib/api/nodes.ts`, validated by `nodeStatusSchema` | `useClusterStatus()`; `['status','nodes']` via `useQueries` one query per node `['status', 'node', id]` | ClusterSummary, NodeCard, LeaderPeerTable (also planned Nodes and Consensus pages) | `refetchInterval: 1000` (read-only), `retry: false`, topbar manual invalidate |
| `GET /kv/{key}?consistent=true` | `readKv()` in `lib/api/kv.ts` | `useKvRead` (planned on KV page) | KV result panel | No auto-refresh, mutation-style manual request |
| `GET /kv/{key}` | `readKv()` (local flag) | `useKvRead` (planned) | KV result panel | Manual only |
| `PUT /kv/{key}` | `writeKv()` | `useKvWrite` (planned, `retry: false`) | KV form toast + result panel + refresh status | Never auto-retry writes; invalidate status after success |
| `DELETE /kv/{key}` | `deleteKv()` | `useKvDelete` (planned, `retry: false`, behind AlertDialog) | KV form toast + result panel + refresh status | Never auto-retry writes; invalidate status after success |

Raft RPC endpoints `/raft/*` are never called by the frontend.

## 6. State and Data Strategy

- **Server state:** TanStack Query only. One query per node so one unreachable
  node does not fail the other two.
- **Polling:** 1 second interval for `/status`, automatically paused in
  background tabs by TanStack Query default. No overlapping request problem
  because each query owns one in-flight request. Per-request timeout is 900 ms
  (status) and 8000 ms (KV), matching the plan.
- **Retries:** status queries use `retry: false` so a down node is shown at once
  and recovers on the next poll. KV mutations explicitly set `retry: false`,
  because the backend has no deduplication; a retried write can create a second
  log entry.
- **Zod validation:** `nodeStatusSchema` parses every successful `/status`
  response. A valid JSON body with missing or wrong-typed fields is treated as
  an invalid response error, not displayed as partial data. KV success bodies
  have schemas; error bodies are parsed leniently as `{error?, leaderId?, key?}`.
- **Client state:** theme (next-themes), local form state, local session history
  (KV page, in-memory only), shadcn open/close state. No Redux, no global store.
- **Timestamps:** heartbeat age is computed from `lastHeartbeatTime` and the
  browser clock. This assumes browser and nodes share a clock (the intended
  local setup). The UI does not fake sync when clocks differ.

## 7. Error Handling Strategy

1. **Transport errors** (Axios timeout, connection refused, no network):
   - status: converted to `NodeUnavailableError` with a clear message
     ("No reply within 900 ms" or "Node unreachable").
   - KV: returned as an outcome object `{ok:false, status:null, message}` so the
     form can show it without throwing into an error boundary.
2. **HTTP errors with JSON body:** parse the backend body. Use `error` and
   `leaderId` fields. Map to human text:
   - 404: key not found (consistent read = authoritative at read index).
   - 503 no leader / not leader: show `leaderId` if >= 0 and offer the real next
     step (select that node) on the KV page.
   - 503 write timeout: warn that the entry may still commit later; retrying can
     duplicate it.
   - 503 read timeout: no value was returned.
   - 400/500: show backend `error` text.
3. **Unexpected response shape:** Zod failure -> "Unexpected response from
   node" error in that node's card; never crash the page.
4. **Error boundaries:** route-level `app/error.tsx` and `app/not-found.tsx`
   for unexpected rendering errors and bad URLs; polling errors are handled
   locally and do not reach the boundary.
5. **Toasts:** Sonner for action outcomes (write/delete success or failure,
   manual refresh errors if needed). No toast spam from repeated poll failures.
6. **No automatic write retries** anywhere.
7. **Partial cluster:** each node independent; cluster summary reports "N of 3
   reachable" and warns on zero or multiple leaders. Split-leader view is never
   hidden.

## 8. Responsive Behavior

| Breakpoint | Layout |
| --- | --- |
| `< 640px` | Hidden sidebar; topbar with menu button opening a Sheet; single-column cards and stats; tables scroll horizontally inside their card; controls stack full width |
| `640-1024px` | Same mobile nav (or compact sidebar at `lg`); 2-column node/stat grids |
| `>= 1024px` | Fixed 248 px sidebar; topbar and content offset; node grid 3 columns at `xl` (2 at `lg`); stat grid 4 columns at `xl` (2 at `md`) |
| Large screens | Content capped at 1440 px; no stretched cards; tables use available width |

Touch targets stay at least 32 px. Long keys, addresses and error text wrap or
truncate with title/tooltip; the layout does not overflow horizontally.

## 9. Environment Configuration

- `NEXT_PUBLIC_NODE_URLS` = comma-separated base URLs, default
  `http://localhost:8081,http://localhost:8082,http://localhost:8083`.
- Node IDs are assigned in list order (1, 2, 3). The backend peers are fixed, so
  three nodes is the default; more configured URLs render as more cards without
  code changes.
- `.env.example` documents the variable. No secrets exist in this backend.
- Because Next.js inlines `NEXT_PUBLIC_*` at build time, a deployment with
  different node URLs must set the variable before `npm run build` (or use the
  default localhost URLs for local use).

## 10. Charts and Topology Libraries

- **Recharts is not installed.** The backend exposes only current snapshots of
  status. There is no time-series metrics API, so a chart would be fake or
  client-side history. Instead, the Consensus page uses CSS progress bars with
  exact index text labels. If a metrics API is added later, Recharts can be
  added then with real series data.
- **React Flow is used on the Consensus page.** It shows the configured nodes
  and the leader-to-peer edges from the leader's own peer list. Node positions
  are layout only. Edge labels use real `matchIndex` and lag values, or
  `no reply` for an unreachable peer.
