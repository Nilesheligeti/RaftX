import { termsAgree } from '@/lib/format'
import type { ClusterView } from '@/types/cluster'
import type { TimelineEvent } from '../hooks/use-consensus-events'

export type SyncState = 'in_sync' | 'syncing' | 'disconnected' | 'unknown'

/** Replication view of one leader peer, derived only from /status fields. */
export interface PeerSyncInfo {
  nodeId: number
  address: string
  connected: boolean
  state: SyncState
  matchIndex: number | null
  leaderLastLogIndex: number
  /** Leader lastLogIndex - peer matchIndex when the peer is reachable. */
  lag: number | null
  /** 0..1 progress of matchIndex over the leader's lastLogIndex, when known. */
  progress: number | null
}

export function quorumSize(totalCount: number): number {
  return totalCount <= 0 ? 0 : Math.floor(totalCount / 2) + 1
}

/**
 * The leader's own peer table reports matchIndex per follower. Comparing it
 * with the leader's lastLogIndex shows how many entries are still missing.
 * Nothing is inferred when there is no single leader or the peer has not
 * answered the latest status poll.
 */
export function derivePeerSync(cluster: ClusterView): Map<number, PeerSyncInfo> {
  const result = new Map<number, PeerSyncInfo>()
  const leader = cluster.leader
  const leaderStatus = leader?.status
  if (!leader || !leaderStatus) {
    return result
  }

  for (const peer of leaderStatus.peers) {
    if (peer.id === leaderStatus.nodeId) {
      continue
    }
    const target = cluster.nodes.find(
      (node) => node.id === peer.id || node.status?.nodeId === peer.id,
    )
    const key = target?.id ?? peer.id
    const connected = target?.status !== null && target?.status !== undefined
    const matchIndex = peer.matchIndex >= 0 ? peer.matchIndex : null
    const lag =
      connected && matchIndex !== null
        ? Math.max(0, leaderStatus.lastLogIndex - matchIndex)
        : null
    const state: SyncState = !connected
      ? 'disconnected'
      : lag === null
        ? 'unknown'
        : lag > 0
          ? 'syncing'
          : 'in_sync'
    const progress =
      state === 'in_sync'
        ? 1
        : lag !== null && leaderStatus.lastLogIndex > 0
          ? Math.min(
              1,
              Math.max(0, (matchIndex ?? 0) / leaderStatus.lastLogIndex),
            )
          : null

    result.set(key, {
      nodeId: peer.id,
      address: peer.address,
      connected,
      state,
      matchIndex,
      leaderLastLogIndex: leaderStatus.lastLogIndex,
      lag,
      progress,
    })
  }
  return result
}

export type ClusterHealthLevel =
  | 'unconfigured'
  | 'checking'
  | 'healthy'
  | 'degraded'
  | 'warning'
  | 'critical'

export interface ClusterHealth {
  level: ClusterHealthLevel
  label: string
  summary: string
  quorum: number
  quorumMet: boolean
  reachableCount: number
  totalCount: number
  termsConsistent: boolean
}

/**
 * Summarize real cluster status into an at-a-glance health state:
 * reachability/quorum first, then single leadership and term agreement.
 */
export function deriveClusterHealth(cluster: ClusterView): ClusterHealth {
  const totalCount = cluster.totalCount
  const reachableCount = cluster.reachableCount
  const quorum = quorumSize(totalCount)
  const quorumMet = reachableCount >= quorum && quorum > 0
  const statuses = cluster.nodes
    .map((node) => node.status)
    .filter((status): status is NonNullable<typeof status> => status !== null)
  const termsConsistent = termsAgree(statuses)

  if (totalCount === 0) {
    return {
      level: 'unconfigured',
      label: 'Not configured',
      summary: 'No node URLs are configured for this build, so there is no cluster health to report.',
      quorum: 0,
      quorumMet: false,
      reachableCount,
      totalCount,
      termsConsistent,
    }
  }

  if (cluster.nodes.every((node) => node.isPending)) {
    return {
      level: 'checking',
      label: 'Checking',
      summary: `Waiting for the first status replies from ${totalCount} configured ${totalCount === 1 ? 'node' : 'nodes'}.`,
      quorum,
      quorumMet: false,
      reachableCount,
      totalCount,
      termsConsistent,
    }
  }

  if (reachableCount === 0) {
    return {
      level: 'critical',
      label: 'Unreachable',
      summary: `No node answered the latest poll. Quorum needs ${quorum} of ${totalCount} nodes, so no writes can commit.`,
      quorum,
      quorumMet: false,
      reachableCount,
      totalCount,
      termsConsistent,
    }
  }

  if (!quorumMet) {
    return {
      level: 'critical',
      label: 'No quorum',
      summary: `${reachableCount} of ${totalCount} nodes reachable; quorum needs ${quorum}. Writes cannot commit until another node returns.`,
      quorum,
      quorumMet: false,
      reachableCount,
      totalCount,
      termsConsistent,
    }
  }

  if (cluster.hasSplitLeaders) {
    const ids = cluster.leaders.map((node) => `Node ${node.id}`).join(', ')
    return {
      level: 'critical',
      label: 'Split leaders',
      summary: `${ids} all report LEADER at the same time. No single leader is selected for replication or controls.`,
      quorum,
      quorumMet: true,
      reachableCount,
      totalCount,
      termsConsistent,
    }
  }

  const leader = cluster.leader
  if (!leader || !leader.status) {
    const candidates = statuses.filter((status) => status.role === 'CANDIDATE')
    return {
      level: 'warning',
      label: 'Election in progress',
      summary:
        candidates.length > 0
          ? `Quorum is met (${reachableCount} of ${totalCount} reachable), and ${candidates.length} ${candidates.length === 1 ? 'node is' : 'nodes are'} CANDIDATE. A leader election is under way.`
          : `Quorum is met (${reachableCount} of ${totalCount} reachable), but no node currently reports LEADER. An election may be about to start.`,
      quorum,
      quorumMet: true,
      reachableCount,
      totalCount,
      termsConsistent,
    }
  }
  const leaderStatus = leader.status
  if (!termsConsistent) {
    return {
      level: 'warning',
      label: 'Converging',
      summary: `Leader Node ${leader.id} is reported at term ${leaderStatus.currentTerm}, but reachable nodes report different terms while the election settles.`,
      quorum,
      quorumMet: true,
      reachableCount,
      totalCount,
      termsConsistent,
    }
  }

  const unreachable = totalCount - reachableCount
  if (unreachable > 0) {
    return {
      level: 'degraded',
      label: 'Degraded',
      summary: `${reachableCount} of ${totalCount} nodes reachable; quorum of ${quorum} is met and Node ${leader.id} leads at term ${leaderStatus.currentTerm}. ${unreachable} ${unreachable === 1 ? 'node is' : 'nodes are'} unreachable.`,
      quorum,
      quorumMet: true,
      reachableCount,
      totalCount,
      termsConsistent,
    }
  }

  return {
    level: 'healthy',
    label: 'Healthy',
    summary: `All ${totalCount} nodes reachable; quorum of ${quorum} is met and Node ${leader.id} is the single leader at term ${leaderStatus.currentTerm}.`,
    quorum,
    quorumMet: true,
    reachableCount,
    totalCount,
    termsConsistent,
  }
}

export interface LatestElection {
  leaderId: number
  term: number
  votes: number | null
  quorum: number | null
  nodeId: number
  timestampMs: number
}

function numericDetail(details: Record<string, unknown>, key: string): number | null {
  const value = details[key]
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}

/** Newest real LEADER_ELECTED event seen in the node journals. */
export function deriveLatestElection(
  events: TimelineEvent[],
): LatestElection | null {
  let latest: LatestElection | null = null
  for (const event of events) {
    if (event.type !== 'LEADER_ELECTED') {
      continue
    }
    const leaderId = numericDetail(event.details, 'leaderId') ?? event.nodeId
    latest = {
      leaderId,
      term: event.term,
      votes: numericDetail(event.details, 'votes'),
      quorum: numericDetail(event.details, 'quorum'),
      nodeId: event.nodeId,
      timestampMs: event.timestampMs,
    }
  }
  return latest
}
