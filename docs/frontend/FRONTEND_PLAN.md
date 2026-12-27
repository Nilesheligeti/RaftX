# RaftDB Frontend Plan

This plan uses only the operations that exist in the backend today (see
`API_CONTRACT.md` and `FEATURE_MATRIX.md`). The project already contains a
dashboard in `frontend/` (React 19, Vite 8, TypeScript 7, Tailwind CSS 4,
one page, polls `/status` every second). This plan describes the page the
dashboard should provide and the gaps in the current one. It does not create or
modify any frontend file in this task.

The API currently supports three kinds of user action:

1. Read the live status of the three nodes (`GET /status`).
2. Local read a key from a chosen node (`GET /kv/{key}`).
3. Write or delete a key through any node (`PUT`/`DELETE /kv/{key}`), and
   linearizable read a key (`GET /kv/{key}?consistent=true`).

Every button below maps to one of these operations.

---

## 1. Pages

One page is enough: **Cluster Overview** (single-page dashboard). The backend
has no routes, no history, no auth pages, and no per-node detail endpoint; all
data fits in one screen and can be polled from three base URLs.

Suggested sections on the page, top to bottom:

1. **Header bar** — title "RaftDB" (the code uses RaftDB), short description,
   "Refresh now" button, last-refresh time, poll status.
2. **Cluster summary strip** — reachable count, leader summary, quorum hint
   from reachable nodes and roles (text only, based on real status data).
3. **Nodes grid** — three node cards (one per node id 1-3).
4. **Leader replication table** — peer `matchIndex`, `nextIndex` and lag.
5. **Key-value operations panel** — node selector, key, value, consistent-read
   option, PUT/GET/DELETE buttons, result box, request history for this session.
6. **Footer note** — data comes from live nodes; no fake state.

Do not add a router or extra pages unless a backend API is added later. A
"node detail" drawer that only shows fields already in `/status` is acceptable
as a presentation choice, but it must not invent new data.

---

## 2. Necessary Buttons and Controls

| Control | Backend operation | Requirement |
| --- | --- | --- |
| **Refresh now** | Calls `GET /status` on all three nodes immediately and restarts the 1 s poll timer | Disabled while a poll is in flight; shows spinner or "refreshing" text |
| **Node selector** (1, 2, 3) | Sets which node receives the KV request | Shows role or "unreachable" for each option |
| **PUT** | `PUT /kv/{key}` on the selected node with `{"value": value}` | Disabled while a KV request is in flight; validates key not blank before sending |
| **GET (local)** | `GET /kv/{key}` on the selected node | Same disabled state; ignores the value field |
| **GET (consistent)** | `GET /kv/{key}?consistent=true` on the selected node | Same; explains that this may take one heartbeat round and needs a majority |
| **DELETE** | `DELETE /kv/{key}` on the selected node | Same; may need a confirmation click or two-step confirm because it removes data |
| **Consistent read checkbox** | Adds `?consistent=true` to GET | Could replace or sit beside the separate GET button; one clear control is enough |
| **Clear form** | Local UI only | Clears key, value and shown result; no backend call |
| **Retry request** (optional) | Repeats the last KV request | Must use the real operation again; warn that a timed-out write may already have committed |

There must be no buttons for actions without an API: start node, stop node,
restart node, force election, take snapshot, view logs, list keys, metrics,
login, add/remove node, change timings, reset cluster.

---

## 3. Required Tables

### 3.1 Leader replication table

Appears when exactly one node reports `role = "LEADER"`. Columns:

| Column | Source | Format |
| --- | --- | --- |
| Node | `peers[].id` (skip the leader's own row, which has `-1`) | `Node 2` |
| Address | `peers[].address` | `localhost:8082` |
| Role | Other node's `/status.role` if reachable, else `UNREACHABLE` | Badge |
| Match index | `peers[].matchIndex` | Number or `—` |
| Next index | `peers[].nextIndex` | Number or `—` |
| Lag | `leader.lastLogIndex - matchIndex` | `0 (in sync)` or number, or `—` |

When there is no leader, show a plain message instead of an empty table.
If more than one node claims LEADER (split view during a transition), show a
warning and the leader table for each leader candidate, or the latest-term one,
rather than hiding the conflict.

### 3.2 Session request history table (optional but useful)

A client-side list of requests made in this browser session. Columns:
time, node, method, key, result status, short result/error. It is derived only
from real requests made by the user and is not persisted or shared. It must not
pretend to be server log history.

No other tables are possible: there is no API for nodes list (fixed three
nodes), keys list, logs, snapshots, or metrics.

---

## 4. Required Forms

### 4.1 Key-value form

- **Node** — select one of nodes 1, 2, 3. Default to the current leader if one
  is known, else node 1.
- **Key** — text input, required. Trim check for blank. Send in the path with
  `encodeURIComponent`. Avoid `/` in keys; tell the user if the key contains a
  slash or the request fails.
- **Value** — text input, used by PUT only. Required for PUT as a JSON string;
  an empty string is valid. Disable or dim it for GET and DELETE, but keep the
  distinction clear.
- **Consistent read** — checkbox, off by default; applies to GET only. Show a
  short help line: "Asks the leader to confirm with a majority. Needs 2 of 3
  nodes. Returns 503 if no majority confirms."
- **Submit buttons** — PUT, GET (local), GET (consistent), DELETE. One primary
  action per request; disable all while `busy`.

Validation that matches the backend:

- Blank key: show a local error, do not send (backend also returns 400).
- PUT value missing: the form always sends `{"value": value}`; an empty input
  sends `""`, which is accepted. Do not send JSON `null`.
- Key longer than any practical limit: no backend limit; do not invent one.

### 4.2 Result display

After each KV request show:

- Request label (`PUT /kv/name via node 2`, `GET consistent /kv/name via node 3`).
- HTTP status, or "No reply within 8 s" for a timeout.
- Parsed JSON body in a code block (formatted), or raw text.
- Specific hints for common failures:
  - 404: "Key not found" (for consistent GET: "absent at the confirmed read
    index").
  - 503 with `leaderId`: "This node could not answer. Try the leader node N",
    or "No leader right now".
  - 503 "Write timed out before commit": "The write may still commit later on a
    new leader. Retrying can create a second entry."
  - 503 "Read timed out before a majority confirmed leadership": "No majority
    confirmed leadership. No value was returned."

---

## 5. Required Visualizations

All visualizations must use live values from `/status` polls. No invented
time-series data is available.

1. **Node cards** (three, one per node id):
   - identity: `Node 1`, host:port, data folder;
   - role badge: LEADER / FOLLOWER / CANDIDATE / unreachable / checking;
   - term, known leader (`leaderId`, `-1` -> "none"), `votedFor` (`-1` -> "none");
   - log position: `lastLogIndex`, `commitIndex`, `snapshotIndex`, and
     uncommitted count `lastLogIndex - commitIndex` (derived, useful);
   - uptime (`uptimeMs` formatted);
   - heartbeat indicator from `lastHeartbeatTime`: green < 1 s old, amber
     1-3 s, red >= 3 s or no heartbeat yet. State clearly that this is based on
     the reported time; the browser clock and node clock must be on the same
     machine for this to be exact.
2. **Cluster summary**:
   - "N of 3 nodes reachable" based on successful `/status` calls;
   - leader line: "Node 2 is leader at term 5" only when exactly one reachable
     node reports LEADER; otherwise "No single leader right now" with counts;
   - optional split warning if two reachable nodes report LEADER;
   - do not show a quorum badge as a backend fact; if shown, label it as
     inferred from reachable roles, or leave it out.
3. **Heartbeat indicator** on each node card (color dot + "last heartbeat X s ago").
4. **Peer lag table** as in Section 3.1.

Do **not** add charts of CPU, memory, request rate, elections over time, term
history or commit index over time unless the backend later exposes metrics or
the client keeps its own real poll samples and labels them as client-side
samples. Client-side history of polled values (role/term/indexes over the last
few minutes) is possible from real `/status` polls, but it is a future
enhancement, not required now. There is no SSE/WebSocket, so updates arrive
only on the next 1 s poll.

---

## 6. Cluster Monitoring Features

From `GET /status` on all three nodes every 1 second (900 ms request timeout,
parallel requests, `cache: 'no-store'`):

- Reachability per node with a clear error ("No reply within 900 ms",
  "Node is unreachable", or "HTTP xxx").
- Role, term, known leader, vote per node.
- Term agreement: all reachable nodes show the same `currentTerm` normally;
  show the terms per card and highlight differences, without faking resolution.
- Index agreement: compare `commitIndex` / `lastLogIndex` across nodes; show
  lag directly in the leader peer table.
- Snapshot state: `snapshotIndex` per node, and `snapshotIndex > 0` means the
  node has compacted its log (it is a fact from status). Do not show snapshot
  file content or a "take snapshot" action.
- Leader peer progress: `matchIndex`, `nextIndex`, lag.
- Heartbeat freshness per node.
- Poll controls: start/stop polling, refresh now (frontend timers only).

The dashboard must tolerate partial data: one node down, no leader yet, a
candidate mid-election, more than one leader during a partition/old leader
window, and nodes in different terms. Show what was actually returned; never
fill missing fields with guessed values.

---

## 7. Key-Value Operations in the UI

- **PUT** — sends the value to the selected node. If the selected node is a
  follower, the backend forwards to the leader. On 200, show `index` and `term`.
  On 400/503/500, show the error and `leaderId` if present.
- **GET (local)** — reads the selected node's local state. Label it clearly as
  "local (may be stale on a follower)". A 404 here means absent in that node's
  applied state at that moment.
- **GET (consistent)** — sends `?consistent=true`. Label it as linearizable.
  A follower forwards to the leader. Show 404 as authoritative; show 503 as
  "could not confirm leadership; no value returned".
- **DELETE** — sends delete to the selected node; follower forwards. Show
  `index` and `term` on 200. A 200 for a missing key is normal: say "delete
  entry committed" rather than "key existed".
- **After a successful write or delete**, optionally trigger one immediate
  `/status` refresh so cards and peer table update without waiting for the next
  poll tick. This is a real refresh, not fake data.
- **Data type limits:** keys and values are strings only. Do not promise JSON
  objects, numbers, TTL or multi-key operations.

---

## 8. Error and Loading States

Match the current frontend behavior and extend it for the new controls:

| State | Where | Expected UI |
| --- | --- | --- |
| First load, no reply yet | Node cards | "Checking" badge, "Waiting for the first reply from this node." |
| Poll in progress | Header | Small "refreshing" indicator; keep last known values visible |
| Node unreachable / timeout / HTTP error | Node card | "Unreachable" badge and the real error text; keep the card in place |
| No leader | Summary and peer table | "No leader right now. N of 3 reachable." Peer table replaced by message |
| Two leaders seen | Summary | Warning text with node ids/terms; do not hide it |
| KV request busy | KV panel | All action buttons disabled; selected button shows busy text |
| Blank key | KV panel | Local error "Enter a key first." No request sent |
| 404 | Result box | Show key not found and the raw body |
| 400 | Result box | Show backend error, e.g. blank key or bad JSON |
| 503 no leader / not leader | Result box | Show message and known `leaderId`; suggest selecting the leader node if known |
| 503 write timeout | Result box | Show error and the warning that the entry may still commit later; no automatic retry |
| 503 consistent read timeout | Result box | Show error: no value returned |
| 500 | Result box | Show raw error text |
| Network error / 8 s frontend timeout | Result box | "No reply within 8000 ms" or "No reply from the node" |
| Leader forwarding fails | Result box | Show 503 body from the selected node; keep selected node unchanged |

Do not automatically retry writes, because the backend has no deduplication.

---

## 9. Navigation Structure

Single-page, no router required:

```
Header: RaftDB | Refresh now | last refresh | poll status
  Cluster summary (reachable count, leader state)
  Nodes (3 cards)
  Leader replication table
  Key-value operations (form, result, session history)
  Footer
```

Optional in-page links (anchors) to "Nodes", "Replication", "Key-value" are
fine. No sidebar with dead links. If the app is later split into pages, only
pages backed by real APIs should be added.

---

## 10. API Integration Requirements

- **Node base URLs:** `http://localhost:8081`, `http://localhost:8082`,
  `http://localhost:8083`. Fixed list (backend has no discovery endpoint).
  If a configurable base URL list is added later, keep this default.
- **Status polling:** parallel `GET /status` calls every 1000 ms, per-request
  timeout 900 ms, `cache: 'no-store'`. If a poll is still running when the next
  tick starts, skip the overlapping tick or let the previous result be replaced
  safely; avoid unbounded concurrent polls.
- **KV calls:** timeout 8000 ms in the client (backend write wait is
  `write-timeout-ms = 3000`; follower forwarding read timeout is 4000 ms;
  snapshot/RPC delays may add a little). Use `encodeURIComponent(key)`.
- **Request formats:**
  - PUT: `Content-Type: application/json`, body `{"value": "<string>"}`.
  - GET consistent: query `?consistent=true`.
  - DELETE: no body.
- **Response parsing:** read as text first, then try `JSON.parse` so a
  non-JSON error body can still be shown. Show HTTP status and parsed body.
- **CORS:** the backend already allows `http://localhost:*` and
  `http://127.0.0.1:*` on all paths and methods. The dashboard dev server
  (`127.0.0.1:5173`) and preview (`127.0.0.1:4173`) work without a proxy.
- **Auth:** none. Do not add a fake login screen or token field.
- **Types:** update the TypeScript `NodeStatus` to include
  `snapshotIndex: number` and keep all other fields in sync with
  `StatusController.StatusResponse`.
- **Boundaries:** never call `/raft/*` from the frontend. Never start, stop or
  reconfigure nodes from the browser.

---

## 11. Gaps in the Existing Frontend

The existing `frontend/` already covers the basic dashboard. Compared with
this plan, it is missing:

1. `snapshotIndex` in `types.ts` and on node cards (backend already returns it).
2. A consistent-read option and a distinct "GET consistent" action.
3. Guidance text for 404 vs 503 and the write-timeout retry warning.
4. A clear "no single leader / multiple leaders" presentation beyond a basic
   count line (it currently shows "Leaders seen: node X ..." for the first
   leader only).
5. Optional manual refresh and session request history.
6. Explicit local vs consistent read labels and a "Clear form" control.

These are frontend-only changes that use existing APIs. They are listed here
for a later task and were not implemented in this discovery task.

---

## 12. Future Enhancements (Not Implemented, Not for the Current UI)

These need backend work first, or are clearly optional later additions:

- Dashboard `snapshotIndex` display and consistent-read control (frontend-only;
  first gap above).
- Key listing / scan API and a table of all keys (needs new backend endpoint;
  current backend has no list API and no safe way to enumerate keys).
- Log viewer and event history (needs new backend API).
- Metrics endpoint and charts (needs Actuator/Micrometer or custom metrics).
- Server-Sent Events or WebSocket push instead of polling.
- Cluster controls: start/stop/restart node, force election, manual snapshot
  (need new, secured backend APIs; currently only scripts/manual).
- Membership changes through the API (needs Raft membership change support).
- Write deduplication/idempotency keys so retries are safe.
- Pre-vote to reduce election disruption on slow machines.
- Authentication/authorization and HTTPS before exposing beyond localhost.
- Chunked snapshot transfer for large state.
- Optional client-side history sparkline of polled indexes/roles, clearly
  labelled as client-collected samples (only if wanted later).

---

## 13. Acceptance Checklist for a Future Frontend Task

1. All three nodes' `/status` data is shown, including `snapshotIndex`.
2. Each node card handles loading, unreachable and live states with real error text.
3. Peer table appears only from a real leader's `peers[]` data and shows lag.
4. PUT, DELETE, local GET and consistent GET work on any selected node, with
   follower forwarding visible only through real responses.
5. Empty/blank key checks are client-side only where they match backend rules;
   all other errors show the real HTTP status and body.
6. No button exists without a real backend operation.
7. The app builds with `npm run build` and was tried against three running nodes.
