[RaftX_README (2).md](https://github.com/user-attachments/files/36892690/RaftX_README.2.md)
# RaftX

### Distributed Key-Value Store & Raft Consensus Dashboard

RaftX is a Java-based distributed key-value store that implements the
Raft consensus algorithm across three nodes. It includes a Next.js
dashboard for observing leader elections, log replication, cluster
health, and key-value operations.

Built with **Java 17 · Spring Boot · Next.js · TypeScript**

> Educational distributed systems project for local execution. Features
> below are documented by the project; see the verification report for
> recorded test results and limitations.

## Why RaftX?

In a distributed system, multiple servers must agree on data even when a
server fails. RaftX demonstrates how three independent nodes coordinate
through leader election, replicated logs, and majority-based commits,
while persisting state across restarts.

## Key Features

| Feature              | What it does                                       |
|----------------------|----------------------------------------------------|
| Leader election      | Elects a leader using randomized election timeouts |
| Log replication      | Replicates writes across the cluster               |
| Quorum commits       | Requires a majority (2 of 3 nodes) to commit       |
| Fault recovery       | Supports leader re-election and follower recovery  |
| Persistent storage   | Stores node state and logs on disk                 |
| Snapshots            | Compacts logs and synchronizes lagging followers   |
| Consistent reads     | Supports linearizable reads through ReadIndex      |
| REST API             | Reads, writes, deletes and forwards requests       |
| Operations dashboard | Visualizes cluster and consensus state             |

## Dashboard

| Page      | Capabilities                                              |
|-----------|-----------------------------------------------------------|
| Cluster   | Leader, term, commit index, health and replication status |
| Nodes     | Node roles, peers, votes and availability                 |
| Key-Value | Write, read locally, read consistently and delete keys    |
| Consensus | Cluster topology, replication lag and snapshot progress   |

The dashboard polls the backend every second while visible and provides
dark/light themes, responsive layouts and error states.

## Architecture

``` mermaid
flowchart TB
    U[User / Browser] --> UI[RaftX Console - Next.js :3000]
    UI --> N1[Node 1 - Spring Boot :8081]
    UI --> N2[Node 2 - Spring Boot :8082]
    UI --> N3[Node 3 - Spring Boot :8083]
    N1 <--> |Raft RPC| N2
    N2 <--> |Raft RPC| N3
    N1 <--> |Raft RPC| N3
    N1 --> D1[(Node 1 storage)]
    N2 --> D2[(Node 2 storage)]
    N3 --> D3[(Node 3 storage)]
```

Each node has its own persistent storage. Nodes communicate through
RequestVote, AppendEntries and InstallSnapshot RPCs.

### How a write works

1.  A client sends a PUT request to any node.
2.  If necessary, the receiving follower forwards it to the leader.
3.  The leader appends the operation to its log and replicates it.
4.  A majority acknowledges the entry, allowing it to be committed.
5.  Nodes apply committed entries to their key-value state machines.

### What happens when a leader fails?

1.  Followers stop receiving heartbeats.
2.  Election timeouts trigger a new election.
3.  A candidate obtains votes from a majority and becomes leader.
4.  The remaining cluster can continue operating with a quorum.
5.  A recovering node catches up through log replication or snapshot
    transfer.

## Technology Stack

| Layer               | Technologies                              |
|---------------------|-------------------------------------------|
| Backend             | Java 17, Spring Boot 3, Maven             |
| Distributed systems | Raft, HTTP RPC, replicated log, ReadIndex |
| Storage             | File-based persistence, JSON snapshots    |
| Frontend            | Next.js App Router, React, TypeScript     |
| Styling             | Tailwind CSS, shadcn/ui                   |
| Visualization       | React Flow                                |
| Data and validation | TanStack Query, Axios, Zod                |
| Testing             | JUnit, integration tests, API smoke tests |

## Getting Started

### Prerequisites

- Java 17
- Maven 3.9.11
- Node.js and npm (documented versions: Node.js 26.15.1 and npm 11.21.3)
- Bash or Git Bash on Windows
- Ports 3000 and 8081–8083 available

### 1. Clone the repository

``` bash
git clone https://github.com/Nilesheligeti/RaftX.git
cd RaftX
```

### 2. Build and start the cluster

``` bash
cd backend
mvn -B package -DskipTests
cd ..
bash scripts/start-cluster.sh
```

This starts three backend nodes.

| Node   | Address               |
|--------|-----------------------|
| Node 1 | http://localhost:8081 |
| Node 2 | http://localhost:8082 |
| Node 3 | http://localhost:8083 |

### 3. Start the dashboard

Open a separate terminal:

``` bash
cd frontend
npm install
npm run dev
```

Open **http://127.0.0.1:3000**

To stop the backend cluster:

``` bash
bash scripts/stop-cluster.sh
```

Node data and logs are retained across restarts.

## API Examples

### Check node status

``` bash
curl http://localhost:8081/status
```

### Write a key

``` bash
curl -X PUT http://localhost:8081/kv/name \
  -H 'Content-Type: application/json' \
  -d '{"value":"RaftX"}'
```

### Read from another node consistently

``` bash
curl "http://localhost:8082/kv/name?consistent=true"
```

### Read local state

``` bash
curl http://localhost:8082/kv/name
```

Local follower reads may be stale; use `consistent=true` when
linearizable reads are required.

### Delete a key

``` bash
curl -X DELETE http://localhost:8083/kv/name
```

Writes and consistent reads sent to followers are forwarded to the
leader when possible.

## Testing & Verification

### Backend tests

``` bash
cd backend
mvn -B test
```

The project documentation reports **146 backend tests**, covering
storage, Raft RPCs, election, replication, recovery and invalid
requests.

### Frontend checks

``` bash
cd frontend
npm run typecheck
npm run lint
npm run build
```

### API smoke tests

Start the cluster first, then:

``` bash
cd frontend
npm run test:smoke
```

The documented smoke suite covers 10 HTTP checks, including election,
follower forwarding, consistent reads, deletion and invalid requests.

### Cluster verification

After building the backend JAR, run from the repository root:

``` bash
node scripts/verify-cluster.mjs
```

The verification script is documented to exercise:

- Three-process cluster startup
- Leader failure and recovery
- Quorum loss
- Replication and invalid requests
- Concurrent writes and reads

**Recorded results and environment-specific limitations:** [Verification
report](docs/RAFTX_VERIFICATION_REPORT.md).

The counts above come from project documentation, not a fresh test run
for this README.

## Project Structure

``` text
RaftX/
├── backend/
│   └── src/
│       ├── main/java/com/raftdb/
│       └── test/java/com/raftdb/
├── frontend/
│   ├── src/app/          # Dashboard routes
│   ├── src/features/     # Feature modules
│   ├── src/components/   # UI and layout
│   ├── src/lib/          # API clients
│   └── scripts/          # API smoke tests
├── scripts/              # Cluster startup and verification
├── docs/                 # Contracts, design and verification
├── ARCHITECTURE.md
└── README.md
```

## Current Limitations

- Fixed three-node configuration; no dynamic membership.
- Local development only; no authentication, TLS or Docker support.
- No key listing, prefix search or bulk operations.
- No automatic write retries or idempotency keys.
- Snapshots are transferred as a single JSON message.
- No frontend unit or end-to-end test suite is documented.
- Short default timeouts may cause instability under heavy host load.

## Future Improvements

- Docker and Docker Compose deployment
- Cluster metrics and historical charts
- Dynamic node management
- Authentication and TLS
- Write idempotency
- Key listing, TTL and bulk operations
- WebSocket or server-sent event updates

These are planned ideas, not implemented features.

## Documentation

- [Backend architecture](ARCHITECTURE.md)
- [API contract](docs/frontend/API_CONTRACT.md)
- [Feature matrix](docs/frontend/FEATURE_MATRIX.md)
- [Frontend design system](docs/frontend/DESIGN_SYSTEM.md)
- [Verification report](docs/RAFTX_VERIFICATION_REPORT.md)

------------------------------------------------------------------------

**RaftX** — Explore how distributed systems agree, replicate and
recover.
