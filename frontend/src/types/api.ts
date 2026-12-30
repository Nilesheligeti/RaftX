/** Types mirror the backend records exactly. See docs/frontend/API_CONTRACT.md. */

export type Role = 'LEADER' | 'FOLLOWER' | 'CANDIDATE'

export interface PeerInfo {
  id: number
  address: string
  /** -1 for every row when this node is not the leader. */
  matchIndex: number
  /** -1 for every row when this node is not the leader. */
  nextIndex: number
}

export type RaftEventType =
  | 'NODE_STARTED'
  | 'ELECTION_TIMEOUT'
  | 'ELECTION_STARTED'
  | 'VOTE_REQUEST_SENT'
  | 'VOTE_REQUEST_RESPONSE'
  | 'VOTE_COUNT_UPDATED'
  | 'ELECTION_FAILED'
  | 'LEADER_ELECTED'
  | 'LEADER_STEPPED_DOWN'
  | 'APPEND_ENTRIES_SENT'
  | 'APPEND_ENTRIES_RECEIVED'
  | 'APPEND_ENTRIES_RESPONSE'
  | 'LOG_REPLICATION_PROGRESS'
  | 'FOLLOWER_LOG_SYNCED'
  | 'COMMIT_INDEX_ADVANCED'
  | 'SNAPSHOT_SENT'
  | 'SNAPSHOT_INSTALLED'

export type RaftEventDetailValue = string | number | boolean | null

export type RaftEventDetails = Record<string, RaftEventDetailValue>

/** One real event from a node's in-memory journal, exposed through /status. */
export interface RaftEvent {
  seq: number
  timestampMs: number
  nodeId: number
  type: RaftEventType
  term: number
  details: RaftEventDetails
}

export interface NodeStatus {
  nodeId: number
  host: string
  port: number
  dataDir: string
  role: Role
  currentTerm: number
  votedFor: number
  leaderId: number
  lastLogIndex: number
  commitIndex: number
  snapshotIndex: number
  lastHeartbeatTime: number
  uptimeMs: number
  peers: PeerInfo[]
  /** Unique per running node process; separates event sequences across restarts. */
  bootId: string
  /** Recent real consensus events in sequence order (oldest first). */
  events: RaftEvent[]
}

export interface KvValueResponse {
  key: string
  value: string
}

export interface KvWriteResponse {
  index: number
  term: number
}

export interface PutRequest {
  value: string
}

/** Error bodies written by the backend controllers. Spring default errors use other fields. */
export interface ApiErrorBody {
  error?: string
  leaderId?: number
  key?: string
  status?: number
  path?: string
  timestamp?: string
}

export interface NodeConfig {
  id: number
  baseUrl: string
}

export type ControlNodeState =
  | 'STOPPED'
  | 'STARTING'
  | 'RUNNING'
  | 'STOPPING'
  | 'CRASHED'

export interface ControlNodeInfo {
  nodeId: number
  port: number
  state: ControlNodeState
}

/** Reply from GET /control/status on the managing gateway. */
export interface ControlStatus {
  enabled: boolean
  busy: boolean
  activeOperation: string | null
  nodes: ControlNodeInfo[]
  /** Present when lifecycle control is disabled on this gateway. */
  message?: string
}

export type ControlActionResultType =
  | 'stopped'
  | 'restarted'
  | 'started'
  | 'leader_failed'

/** Reply from a successful POST control action. */
export interface ControlActionResult {
  ok: true
  action: ControlActionResultType
  nodeId: number
  state: ControlNodeState
  message: string
  leaderId?: number
  term?: number
}

export type ControlActionRequest =
  | { type: 'stop'; nodeId: number }
  | { type: 'restart'; nodeId: number }
  | { type: 'leader-failure' }
