import type { ControlNodeState, ControlStatus } from '@/types/api'
import type { ClusterNode, ClusterView } from '@/types/cluster'
import { quorumSize } from './cluster-health'

export interface ControlUiState {
  configured: boolean
  controlUrl: string | null
  status: ControlStatus | null
  statusError: string | null
  isLoadingStatus: boolean
  isActionPending: boolean
}

export interface ControlAvailability {
  allowed: boolean
  reason: string | null
}

const ALLOWED: ControlAvailability = { allowed: true, reason: null }

function blocked(reason: string): ControlAvailability {
  return { allowed: false, reason }
}

/**
 * Shared guard explanation for UI controls. The gateway repeats these checks
 * authoritatively; the UI disables impossible actions up front and explains
 * why so users do not trigger a request that is certain to be rejected.
 */
function baseBlock(context: ControlUiState): ControlAvailability | null {
  if (!context.configured) {
    return blocked(
      'Node control is not configured for this build. Set NEXT_PUBLIC_CONTROL_URL to the gateway.',
    )
  }
  if (context.isLoadingStatus) {
    return blocked('Checking node control availability...')
  }
  if (context.statusError) {
    const url = context.controlUrl ? ` Control API: ${context.controlUrl}.` : ''
    return blocked(`${context.statusError}${url}`)
  }
  if (!context.status) {
    return blocked('Waiting for the gateway control status.')
  }
  if (!context.status.enabled) {
    return blocked(
      context.status.message ??
        'Node lifecycle control is not enabled on this gateway. Start it with RAFTX_MANAGE_NODES=true or run scripts/start-supervised-cluster.sh.',
    )
  }
  if (context.status.busy || context.isActionPending) {
    return blocked(
      context.status.activeOperation
        ? `Another lifecycle operation is in progress: ${context.status.activeOperation}.`
        : 'Another lifecycle operation is in progress.',
    )
  }
  return null
}

export function supervisorStateOf(
  context: ControlUiState,
  nodeId: number,
): ControlNodeState | null {
  return (
    context.status?.nodes.find((node) => node.nodeId === nodeId)?.state ?? null
  )
}

function otherReachable(cluster: ClusterView, node: ClusterNode): number {
  return cluster.nodes.filter(
    (candidate) => candidate.id !== node.id && candidate.status !== null,
  ).length
}

export function stopAvailability(
  node: ClusterNode,
  cluster: ClusterView,
  context: ControlUiState,
): ControlAvailability {
  const base = baseBlock(context)
  if (base) {
    return base
  }
  const state = supervisorStateOf(context, node.id)
  if (state === null) {
    return blocked(
      `This gateway does not report a managed process for Node ${node.id}.`,
    )
  }
  if (state === 'STOPPED') {
    return blocked(`Node ${node.id} is already stopped.`)
  }
  if (state === 'STOPPING') {
    return blocked(`Node ${node.id} is already stopping.`)
  }
  if (state === 'CRASHED') {
    return blocked(
      `Node ${node.id} is not running as a managed process. Use Start node to launch it again.`,
    )
  }

  const quorum = quorumSize(cluster.totalCount)
  const remaining = otherReachable(cluster, node)
  if (remaining < quorum) {
    return blocked(
      `Stopping Node ${node.id} would leave ${remaining} of ${cluster.totalCount} nodes reachable, below quorum ${quorum}. Restore a stopped node first.`,
    )
  }
  return ALLOWED
}

export function restartAvailability(
  node: ClusterNode,
  cluster: ClusterView,
  context: ControlUiState,
): ControlAvailability {
  const base = baseBlock(context)
  if (base) {
    return base
  }
  const state = supervisorStateOf(context, node.id)
  if (state === null) {
    return blocked(
      `This gateway does not report a managed process for Node ${node.id}.`,
    )
  }
  if (state === 'STOPPING') {
    return blocked(`Node ${node.id} is still stopping. Wait for it to finish.`)
  }
  if (state === 'RUNNING' || state === 'STARTING') {
    const quorum = quorumSize(cluster.totalCount)
    const remaining = otherReachable(cluster, node)
    if (remaining < quorum) {
      return blocked(
        `Restarting Node ${node.id} would briefly stop it and leave ${remaining} of ${cluster.totalCount} nodes reachable, below quorum ${quorum}. Restore another node first.`,
      )
    }
  }
  return ALLOWED
}

export function leaderFailureAvailability(
  cluster: ClusterView,
  context: ControlUiState,
): ControlAvailability {
  const base = baseBlock(context)
  if (base) {
    return base
  }
  if (cluster.totalCount === 0) {
    return blocked('No nodes are configured.')
  }
  if (cluster.nodes.every((node) => node.isPending)) {
    return blocked('Waiting for the first status replies before finding the leader.')
  }
  if (cluster.hasSplitLeaders) {
    return blocked(
      `Multiple nodes report LEADER (${cluster.leaders
        .map((node) => `Node ${node.id}`)
        .join(', ')}). Resolve the split before simulating leader failure.`,
    )
  }
  if (!cluster.leader?.status) {
    return blocked(
      'No single reachable node reports LEADER yet. Wait for the election to finish.',
    )
  }

  const leader = cluster.leader
  const state = supervisorStateOf(context, leader.id)
  if (state !== 'RUNNING' && state !== 'STARTING') {
    return blocked(
      `Current leader Node ${leader.id} is not managed as a running process by this gateway.`,
    )
  }

  const quorum = quorumSize(cluster.totalCount)
  const remaining = cluster.reachableCount - 1
  if (remaining < quorum) {
    return blocked(
      `Stopping leader Node ${leader.id} would leave ${remaining} of ${cluster.totalCount} nodes reachable, below quorum ${quorum}. Restore a stopped node first.`,
    )
  }
  return ALLOWED
}
