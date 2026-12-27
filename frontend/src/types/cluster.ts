import type { NodeConfig, NodeStatus } from './api'

/** One configured node plus the result of its last status request. */
export interface ClusterNode extends NodeConfig {
  status: NodeStatus | null
  error: string | null
  /** True while there is no data and the first request is still running. */
  isPending: boolean
  /** Epoch ms of the last successful status reply, or 0. */
  updatedAt: number
}

/** Derived cluster view. Every field comes from real status replies. */
export interface ClusterView {
  nodes: ClusterNode[]
  reachableCount: number
  totalCount: number
  /** Reachable nodes that report role LEADER. More than one means a split view. */
  leaders: ClusterNode[]
  /** The leader only when exactly one reachable node reports LEADER. */
  leader: ClusterNode | null
  hasSplitLeaders: boolean
  /** Highest currentTerm across reachable nodes, or null when none answered. */
  highestTerm: number | null
  /** Highest commitIndex across reachable nodes, or null when none answered. */
  commitHeight: number | null
  /** Latest updatedAt across nodes, or null when no node has answered. */
  lastUpdatedAt: number | null
}
