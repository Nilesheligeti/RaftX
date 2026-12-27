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
