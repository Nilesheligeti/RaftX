import type { NodeStatus } from '@/types/api'
import type { ClusterNode, ClusterView } from '@/types/cluster'

type ReachableNode = ClusterNode & { status: NodeStatus }

function hasStatus(node: ClusterNode): node is ReachableNode {
  return node.status !== null
}

/**
 * Derive cluster facts from the three real status replies.
 * No value here is invented: leader requires exactly one node reporting LEADER.
 */
export function deriveCluster(nodes: ClusterNode[]): ClusterView {
  const reachable = nodes.filter(hasStatus)
  const leaders = reachable.filter((node) => node.status.role === 'LEADER')
  const leader = leaders.length === 1 ? (leaders[0] ?? null) : null

  const highestTerm =
    reachable.length === 0
      ? null
      : Math.max(...reachable.map((node) => node.status.currentTerm))
  const commitHeight =
    reachable.length === 0
      ? null
      : Math.max(...reachable.map((node) => node.status.commitIndex))
  const lastUpdatedAt = nodes.reduce(
    (latest, node) => Math.max(latest, node.updatedAt),
    0,
  )

  return {
    nodes,
    reachableCount: reachable.length,
    totalCount: nodes.length,
    leaders,
    leader,
    hasSplitLeaders: leaders.length > 1,
    highestTerm,
    commitHeight,
    lastUpdatedAt: lastUpdatedAt > 0 ? lastUpdatedAt : null,
  }
}
