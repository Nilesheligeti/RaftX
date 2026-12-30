import { MarkerType, type Edge, type Node } from '@xyflow/react'
import {
  formatCount,
  heartbeatView,
  type HeartbeatLevel,
} from '@/lib/format'
import type { ControlNodeState, Role } from '@/types/api'
import type { ClusterNode, ClusterView } from '@/types/cluster'
import { derivePeerSync, type SyncState } from './cluster-health'

export type ConnectionState = 'connected' | 'connecting' | 'disconnected'

export interface VisualizationNodeData extends Record<string, unknown> {
  /** Configured node id, used for selection. */
  configId: number
  /** Node id reported by the backend, falling back to the configured id. */
  nodeId: number
  address: string
  role: Role | null
  term: number | null
  commitIndex: number | null
  lastLogIndex: number | null
  connection: ConnectionState
  heartbeatLabel: string
  heartbeatLevel: HeartbeatLevel | 'none'
  /** True when the node itself reports role LEADER. */
  reportsLeader: boolean
  /** True only when this is the single leader derived from all replies. */
  isCurrentLeader: boolean
  isSelected: boolean
  error: string | null
  /** Replication state reported by the leader's peer table, if known. */
  syncState: SyncState | null
  syncLag: number | null
  /** Supervisor process state when the gateway control plane is available. */
  supervisorState: ControlNodeState | null
}

export type VisualizationFlowNode = Node<VisualizationNodeData, 'raftNode'>

export interface VisualizationGraph {
  leaderId: number | null
  nodes: VisualizationFlowNode[]
  edges: Edge[]
}

const NODE_WIDTH = 280
const NODE_HEIGHT = 214
const COL_GAP = 72
const ROW_GAP = 104
const MAX_PER_ROW = 3
const COL_STEP = NODE_WIDTH + COL_GAP
const ROW_STEP = NODE_HEIGHT + ROW_GAP

/** Derive the connection state from the real status poll result. */
export function resolveConnectionState(node: ClusterNode): ConnectionState {
  if (node.status !== null) {
    return 'connected'
  }
  return node.isPending ? 'connecting' : 'disconnected'
}

function centeredRowX(count: number, index: number): number {
  const totalWidth = count * NODE_WIDTH + Math.max(0, count - 1) * COL_GAP
  return -totalWidth / 2 + index * COL_STEP
}

function splitRows<T>(items: T[], maxPerRow: number): T[][] {
  const rows: T[][] = []
  for (let index = 0; index < items.length; index += maxPerRow) {
    rows.push(items.slice(index, index + maxPerRow))
  }
  return rows
}

/**
 * Place the single leader above its followers when one is known. Otherwise
 * arrange all configured nodes in centered rows. This uses only configured
 * node ids and the reported single-leader state; no node facts are invented.
 */
function layoutPositions(cluster: ClusterView): Map<number, { x: number; y: number }> {
  const positions = new Map<number, { x: number; y: number }>()
  const leader = cluster.leader

  if (leader) {
    positions.set(leader.id, { x: centeredRowX(1, 0), y: 0 })
    const others = cluster.nodes.filter((node) => node.id !== leader.id)
    splitRows(others, MAX_PER_ROW).forEach((row, rowIndex) => {
      row.forEach((node, index) => {
        positions.set(node.id, {
          x: centeredRowX(row.length, index),
          y: (rowIndex + 1) * ROW_STEP,
        })
      })
    })
  } else {
    splitRows(cluster.nodes, MAX_PER_ROW).forEach((row, rowIndex) => {
      row.forEach((node, index) => {
        positions.set(node.id, {
          x: centeredRowX(row.length, index),
          y: rowIndex * ROW_STEP,
        })
      })
    })
  }

  const minX = Math.min(...Array.from(positions.values()).map((position) => position.x), 0)
  const shiftX = minX < 0 ? -minX : 0
  for (const [nodeId, position] of positions.entries()) {
    if (shiftX > 0) {
      positions.set(nodeId, { x: position.x + shiftX, y: position.y })
    }
  }
  return positions
}

/**
 * Build the graph from real cluster status replies.
 * - Every configured node becomes a node card, including disconnected ones.
 * - Leader-to-peer edges come only from the leader's own peer list.
 * - Lagging followers are labeled with the real number of missing entries.
 */
export function buildVisualizationGraph(
  cluster: ClusterView,
  now: number | null,
  selectedId: number | null,
  supervisorStates: Record<number, ControlNodeState> = {},
): VisualizationGraph {
  const positions = layoutPositions(cluster)
  const currentLeaderId = cluster.leader?.id ?? null
  const peerSync = derivePeerSync(cluster)

  const nodes: VisualizationFlowNode[] = cluster.nodes.map((node) => {
    const status = node.status
    const connection = resolveConnectionState(node)
    const heartbeat = status ? heartbeatView(status, now) : null
    const supervisorState = supervisorStates[node.id] ?? null
    const sync = peerSync.get(node.id) ?? null
    const connectionText =
      connection === 'connecting'
        ? 'Contacting /status...'
        : connection === 'disconnected'
          ? supervisorState === 'STOPPED'
            ? 'Stopped by supervisor (data preserved)'
            : supervisorState === 'CRASHED'
              ? 'Node process is not running'
              : (node.error ?? 'No status reply')
          : ''

    return {
      id: `node-${node.id}`,
      type: 'raftNode',
      position: positions.get(node.id) ?? { x: 0, y: 0 },
      draggable: false,
      selectable: true,
      connectable: false,
      data: {
        configId: node.id,
        nodeId: status?.nodeId ?? node.id,
        address: status ? `${status.host}:${status.port}` : node.baseUrl,
        role: status?.role ?? null,
        term: status?.currentTerm ?? null,
        commitIndex: status?.commitIndex ?? null,
        lastLogIndex: status?.lastLogIndex ?? null,
        connection,
        heartbeatLabel: heartbeat?.label ?? connectionText,
        heartbeatLevel: heartbeat?.level ?? 'none',
        reportsLeader: status?.role === 'LEADER',
        isCurrentLeader: node.id === currentLeaderId,
        isSelected: node.id === selectedId,
        error: node.error,
        syncState: sync?.state ?? null,
        syncLag: sync?.lag ?? null,
        supervisorState,
      },
    }
  })

  const edges: Edge[] = []
  const leader = cluster.leader
  const leaderStatus = leader?.status ?? null

  if (leader && leaderStatus) {
    for (const peer of leaderStatus.peers) {
      if (peer.id === leaderStatus.nodeId) {
        continue
      }
      const target = cluster.nodes.find(
        (node) => node.id === peer.id || node.status?.nodeId === peer.id,
      )
      if (!target) {
        continue
      }

      const targetConnected = target.status !== null
      const sync = peerSync.get(target.id) ?? null
      const syncing = sync?.state === 'syncing'
      const lag = sync?.lag ?? null
      const label = !targetConnected
        ? 'no reply'
        : syncing && lag !== null
          ? `syncing ${formatCount(lag)} missing ${lag === 1 ? 'entry' : 'entries'}`
          : sync && sync.state !== 'unknown' && sync.matchIndex !== null
            ? `in sync / match ${formatCount(sync.matchIndex)}`
            : 'match -'
      const stroke = !targetConnected
        ? 'var(--muted-foreground)'
        : syncing
          ? 'var(--warning)'
          : sync?.state === 'in_sync'
            ? 'var(--success)'
            : 'var(--muted-foreground)'

      edges.push({
        id: `leader-${leader.id}-to-${target.id}`,
        source: `node-${leader.id}`,
        target: `node-${target.id}`,
        type: 'smoothstep',
        label,
        animated: syncing,
        focusable: false,
        selectable: false,
        markerEnd: { type: MarkerType.ArrowClosed, width: 16, height: 16 },
        style: {
          stroke,
          strokeWidth: syncing ? 2 : 1.5,
          strokeDasharray: targetConnected ? undefined : '5 4',
          opacity: targetConnected ? (syncing ? 0.95 : 0.75) : 0.55,
        },
        labelStyle: {
          fontSize: 10,
          fill: syncing ? 'var(--warning)' : 'var(--muted-foreground)',
        },
        labelBgStyle: { fill: 'var(--card)' },
        labelBgPadding: [4, 2] as [number, number],
        labelBgBorderRadius: 4,
      })
    }
  }

  return { leaderId: cluster.leader?.id ?? null, nodes, edges }
}
