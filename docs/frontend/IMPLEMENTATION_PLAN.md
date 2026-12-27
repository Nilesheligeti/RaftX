# RaftX Console Implementation Plan

## Scope and Constraints

- Build only from real backend APIs: `GET /status` and `GET/PUT/DELETE
  /kv/{key}` on the three configured nodes. Never call `/raft/*` from the browser.
- No fabricated metrics, nodes, logs, events or cluster states.
- No controls for unsupported actions (node lifecycle, elections, snapshots,
  membership, runtime settings, auth).
- The backend stays untouched. The new console lives in `frontend/` and replaces
  the earlier Vite dashboard (old files kept in a temporary backup outside the
  repo during the change).
- Stack: Next.js App Router, TypeScript strict, Tailwind CSS, shadcn/ui,
  TanStack Query, Axios, Lucide React, Zod, Framer Motion. Recharts and React
  Flow are installed for later use only where data supports them.

## Page Plan

| Phase | Route | Deliverable | Status |
| --- | --- | --- | --- |
| 1 | `/` | Base app + live read-only Cluster Overview | Implemented |
| 2 | `/nodes` | Read-only node table and node detail sheet | Implemented |
| 3 | `/kv` | Key-Value Explorer with local/consistent read, PUT, DELETE confirm, result panel, toast, session history | Implemented |
| 4 | `/consensus` | Consensus roles/terms/votes, commit/snapshot progress, React Flow topology view | Implemented |
| 5 | all | Accessibility pass, keyboard review, responsive checks, visual polish, optional Playwright smoke tests | Not started |

Phases 1-4 are built and use only real backend operations. Recharts was
removed because no metrics or time-series API exists; React Flow is used only
on the Consensus page. Endpoints that do not exist (metrics, logs, key
listing, history, node controls, settings, auth) have no pages or buttons.

## Phase 1: Foundation and Base Application (this task)

1. **Design documents**
   - `DESIGN_SYSTEM.md`, `COMPONENT_ARCHITECTURE.md`, `IMPLEMENTATION_PLAN.md`.
2. **Project setup**
   - Next.js App Router + TypeScript strict + Tailwind CSS 4 in `frontend/`.
   - Pinned compatible versions; `npm install` with lockfile.
   - ESLint flat config with `eslint-config-next`, `npm run lint`.
   - `npm run typecheck` (tsc noEmit), `npm run build`.
   - Components config for shadcn/ui (`components.json`), utility `cn`, tokens.
3. **Theme and layout**
   - Dark default, light option using next-themes with CSS variables.
   - Geist Sans/Mono local fonts.
   - App shell: fixed desktop sidebar, mobile Sheet nav, sticky topbar, skip
     link, responsive main container, footer note.
   - Topbar: page title, live/polling indicator, refresh action (invalidates
     status queries), theme toggle, mobile menu trigger.
   - Toast provider (Sonner), route error and not-found pages.
4. **Reusable design system**
   - shadcn/ui components: button, card, badge, table, input, label, select,
     skeleton, separator, tooltip, dialog, alert-dialog, dropdown-menu, sheet,
     checkbox, tabs.
   - Layout components: AppShell, Sidebar, MobileNav, Topbar, PageHeader,
     PlannedPage, StatCard, EmptyState, StatusDot.
   - Formatting helpers: time, uptime, heartbeat age, number display, labels.
5. **Data layer**
   - `config/env.ts` with `NEXT_PUBLIC_NODE_URLS` parsing and validation.
   - Types matching `StatusController`, `KvController`, records in `kv/`.
   - Zod schemas for `NodeStatus`, KV success responses and error bodies.
   - Axios clients with separate timeouts (900 ms status, 8000 ms KV).
   - TanStack Query setup: default options, query keys, retry policy (queries
     off, mutations off).
   - `useClusterStatus` hook with per-node queries, 1 s polling, manual
     refresh, derived cluster facts.
   - KV service (`getKv`, `putKv`, `deleteKv`) ready for the KV page; no auto
     retry.
6. **Cluster Overview (`/`)**
   - Summary stats: reachable nodes, leader (or none/conflict), highest term,
     commit height.
   - Alerts for no leader, multiple leaders, all nodes unreachable.
   - Node cards with role badge, heartbeat freshness, term/leader/vote,
     lastLogIndex/commitIndex/snapshotIndex, uncommitted and retained counts,
     uptime; skeleton loading and unreachable error state.
   - Leader replication table with peer role, address, match index, next index,
     lag; honest no-leader state.
   - Framer Motion: restrained entry transitions, reduced-motion respected.
7. **Verification**
   - `npm run typecheck`, `npm run lint`, `npm run build` pass.
   - Start production server and check `/`, `/nodes`, `/kv`, `/consensus`
     answer HTTP 200. If nodes are running locally, verify the overview shows
     real status; otherwise verify graceful unreachable states. No fake data.
   - Report exact commands and results; note anything not checked.

## Phase 2: Nodes Page (`/nodes`)

- Use the same `useClusterStatus` data.
- Table columns: node, address, role, term, leader, voted for, last log,
  commit, snapshot, uncommitted, uptime, heartbeat age.
- Row click opens a detail Sheet with identity (data dir, host, port), peer
  list and derived values. No lifecycle buttons.
- Empty/unavailable row states stay visible per node.
- Keep the page read-only; doc note explains no control API exists.

## Phase 3: Key-Value Explorer (`/kv`)

- Zod form schema: key non-blank (trim), no `/`; value always string; PUT can be
  empty string; local/consistent read mode.
- Central KV services with structured `KvOutcome` (ok, status, parsed body,
  raw text, duration, error message).
- Use TanStack Query mutations (`retry: false`, `gcTime` not important) or a
  thin request hook; disable all buttons while pending; show toast on result.
- DELETE opens AlertDialog with the key and selected node named.
- Result panel: label, status, formatted JSON, interpretation copy for 400,
  404, 503 (no leader, forward failure, write timeout, read timeout), 500 and
  network timeouts. Write-timeout warning about duplicates.
- Session history table: local to tab, real requests only, with time, node,
  method, key, status, short result; clear local history button (local UI).
- After successful write/delete, invalidate status queries so overview data is
  fresh when visited.
- Node selector shows live role or "unreachable" from cached status.

## Phase 4: Raft Consensus Page (`/consensus`)

- Term/role strip: one card per node, highlighting term disagreement and
  multiple leaders.
- Consensus detail table: role, term, votedFor, leaderId, no-op/commit effect
  is not visible directly, so show only commitIndex vs lastLogIndex.
- Progress panels: applied/committed vs last log and snapshot coverage, drawn
  as simple bars using index arithmetic (clearly labelled).
- Topology: React Flow canvas with configured nodes and leader-to-follower
  edges based on `leaderId`; nodes show role, term, reachability. No fake
  latency or edge weights. Fallback plain list if reduced motion/data missing.
- Heartbeat freshness and leader peer progress summarised.
- No log entry list, no election triggers, no snapshot controls.

## Phase 5: Polish and Verification

- Keyboard navigation audit (skip link, focus order, dialogs, menus, selects).
- Contrast check for both themes on badges and muted text.
- Responsive spot checks at 375, 768, 1280 px.
- Loading, empty, error and partial-cluster states reviewed with real nodes
  stopped/restarted; write timeout and 404/503 messages checked against real
  responses where possible.
- Optional Playwright smoke tests for `/`, `/kv` round trip and delete dialog.
- Update docs and README with `npm` commands and environment variables.
- Final checks: typecheck, lint, build, then production start and route checks.

## Testing Strategy

- Type-level: strict TypeScript with `noUncheckedIndexedAccess`; Zod schemas
  cover backend response shape.
- Build-time: ESLint (Next core-web-vitals + TypeScript) and `next build`.
- Runtime smoke: start `next start` on `127.0.0.1:3000`, request each route.
  With the Java cluster running, confirm live status and KV requests against
  real nodes. Tests do not fabricate node data.
- Future: unit tests for pure derive/format helpers and integration tests with
  a mock HTTP server using real contract bodies from `API_CONTRACT.md`.

## Version Policy

All dependencies are pinned to exact versions in `package.json` with a
lockfile. Upgrades are deliberate and must pass typecheck, lint, build and a
live smoke check. Core stack: Next.js 16.5.x, React 19.3.x, TypeScript 5.9.x,
Tailwind CSS 4.3.x, shadcn/ui (radix-ui), TanStack Query 5.108.x, Axios
1.23.x, Zod 4.6.x, Lucide React 1.96.x, Framer Motion 15.0.x, next-themes
0.4.x, Sonner 2.0.x, Recharts 3.11.x, @xyflow/react 13.1.x.

## Risks and Mitigations

- **Backend CORS in production:** backend allows only `localhost`/`127.0.0.1`
  origins. The console is for local use with the default backend; a different
  host needs backend CORS changes (not part of this frontend work).
- **Browser build-time env:** `NEXT_PUBLIC_NODE_URLS` is inlined at build. Local
  default works without env; other URLs must be set before build. Documented.
- **Clock skew:** heartbeat age assumes browser and nodes are on the same
  machine clock. Displayed as a reported age; no fake synchronization.
- **Slow Spring startup / machine pauses:** status polls have short timeouts
  and recover automatically; no stale node data is frozen as fresh because the
  last updated time and per-node error state are shown.
- **Write retries:** never automatic; UI warns after timeout. A future backend
  deduplication feature can enable safe retry.
