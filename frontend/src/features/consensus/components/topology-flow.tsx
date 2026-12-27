'use client'

import { useMemo, type ComponentType } from 'react'
import {
  Background,
  Controls,
  Handle,
  MarkerType,
  Position,
  ReactFlow,
  type Edge,
  type Node,
  type NodeProps,
  type NodeTypes,
} from '@xyflow/react'
import '@xyflow/react/dist/style.css'
import { RoleBadge, UnreachableBadge } from '@/components/shared/role-badge'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import type { Role } from '@/types/api'
import type { ClusterView } from '@/types/cluster'
import { cn } from '@/lib/utils'

interface TopologyNodeData extends Record<string, unknown> {
  nodeId: number
  address: string
  role: Role | null
  term: number | null
  isLeader: boolean
}

type RaftFlowNode = Node<TopologyNodeData, 'raftNode'>

/** Plain, serializable values read from real /status replies. */
interface TopologySnapshot {
  /** Node id of the single reported leader, or null. */
  leaderId: number | null
  nodes: {
    id: number
    nodeId: number
    address: string
    role: Role | null
    term: number | null
  }[]
  links: {
    sourceId: number
    targetId: number
    matchIndex: number
    lag: number | null
    reachable: boolean
  }[]
}

const COL_WIDTH = 230
const ROW_GAP = 170

function TopologyNodeView({ data }: NodeProps<RaftFlowNode>) {
  return (
    <div
      className={cn(
        'w-[200px] rounded-lg border bg-card px-3 py-2.5 shadow-none',
        data.isLeader ? 'border-success/45' : 'border-border',
      )}
    >
      <Handle
        type="target"
        position={Position.Top}
        className="!size-1.5 !border-0 !bg-transparent"
      />
      <div className="flex items-center justify-between gap-2">
        <span className="font-mono text-xs font-semibold text-foreground">
          Node {data.nodeId}
        </span>
        {data.role ? <RoleBadge role={data.role} /> : <UnreachableBadge />}
      </div>
      <p className="mt-1.5 truncate font-mono text-[10px] text-muted-foreground">
        {data.address}
      </p>
      <p className="mt-0.5 text-[11px] text-muted-foreground">
        {data.role
          ? `Term ${data.term ?? '—'}${data.isLeader ? ' · leader' : ''}`
          : 'No status reply'}
      </p>
      <Handle
        type="source"
        position={Position.Bottom}
        className="!size-1.5 !border-0 !bg-transparent"
      />
    </div>
  )
}

const nodeTypes: NodeTypes = {
  raftNode: TopologyNodeView as ComponentType<NodeProps>,
}

function toSnapshot(cluster: ClusterView): TopologySnapshot {
  const leader = cluster.leader
  const leaderStatus = leader?.status ?? null

  return {
    leaderId: leader ? leader.id : null,
    nodes: cluster.nodes.map((node) => ({
      id: node.id,
      nodeId: node.status?.nodeId ?? node.id,
      address: node.status
        ? `${node.status.host}:${node.status.port}`
        : node.baseUrl,
      role: node.status?.role ?? null,
      term: node.status?.currentTerm ?? null,
    })),
    links: leaderStatus
      ? leaderStatus.peers
          .filter(
            (peer) =>
              peer.id !== leaderStatus.nodeId &&
              cluster.nodes.some((node) => node.id === peer.id),
          )
          .map((peer) => {
            const peerNode = cluster.nodes.find((node) => node.id === peer.id)
            return {
              sourceId: leaderStatus.nodeId,
              targetId: peer.id,
              matchIndex: peer.matchIndex,
              lag:
                peer.matchIndex >= 0
                  ? Math.max(0, leaderStatus.lastLogIndex - peer.matchIndex)
                  : null,
              reachable: peerNode?.status != null,
            }
          })
      : [],
  }
}

function buildGraph(snapshot: TopologySnapshot): { nodes: RaftFlowNode[]; edges: Edge[] } {
  const { leaderId } = snapshot
  const ordered =
    leaderId === null
      ? snapshot.nodes
      : [
          ...snapshot.nodes.filter((node) => node.id === leaderId),
          ...snapshot.nodes.filter((node) => node.id !== leaderId),
        ]
  const others = ordered.filter((node) => node.id !== leaderId)
  const leaderX = others.length > 0 ? ((others.length - 1) * COL_WIDTH) / 2 : 0

  const nodes: RaftFlowNode[] = ordered.map((node) => {
    const isLeaderNode = node.id === leaderId
    const position =
      leaderId !== null
        ? isLeaderNode
          ? { x: leaderX, y: 0 }
          : {
              x: others.findIndex((other) => other.id === node.id) * COL_WIDTH,
              y: ROW_GAP,
            }
        : { x: ordered.findIndex((other) => other.id === node.id) * COL_WIDTH, y: 0 }

    return {
      id: `node-${node.id}`,
      type: 'raftNode',
      position,
      draggable: false,
      selectable: false,
      connectable: false,
      data: {
        nodeId: node.nodeId,
        address: node.address,
        role: node.role,
        term: node.term,
        isLeader: isLeaderNode,
      },
    }
  })

  const edges: Edge[] = snapshot.links.map((link) => {
    const label = !link.reachable
      ? 'no reply'
      : link.matchIndex < 0 || link.lag === null
        ? 'match —'
        : `match ${link.matchIndex} · lag ${link.lag}`
    return {
      id: `leader-${link.sourceId}-to-${link.targetId}`,
      source: `node-${link.sourceId}`,
      target: `node-${link.targetId}`,
      type: 'smoothstep',
      label,
      animated: false,
      focusable: false,
      selectable: false,
      markerEnd: { type: MarkerType.ArrowClosed, width: 16, height: 16 },
      style: {
        stroke: 'var(--border)',
        strokeWidth: 1.5,
        strokeDasharray: link.reachable ? undefined : '5 4',
      },
      labelStyle: {
        fontSize: 10,
        fill: 'var(--muted-foreground)',
      },
      labelBgStyle: { fill: 'var(--card)' },
      labelBgPadding: [4, 2] as [number, number],
      labelBgBorderRadius: 4,
    } satisfies Edge
  })

  return { nodes, edges }
}

export function TopologyFlow({ cluster }: { cluster: ClusterView }) {
  // Status poll replies arrive every second as new objects. Key the memo on the
  // topology values so React Flow keeps node/edge identity between polls. New
  // objects on every poll would make it re-measure nodes and flicker edges.
  const snapshot: TopologySnapshot = toSnapshot(cluster)
  const snapshotKey = JSON.stringify(snapshot)
  const { nodes, edges } = useMemo(
    () => buildGraph(JSON.parse(snapshotKey) as TopologySnapshot),
    [snapshotKey],
  )

  return (
    <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
      <CardHeader className="px-5 pt-5 pb-4">
        <CardTitle className="text-sm font-semibold">Cluster topology</CardTitle>
        <CardDescription className="mt-1 text-xs text-muted-foreground">
          Configured nodes and leader-to-peer links from the leader&apos;s peer
          list. Links have no latency values. Move or zoom the canvas to view
          all nodes.
        </CardDescription>
      </CardHeader>
      <CardContent className="px-0 pb-0">
        <div
          role="region"
          aria-label="Cluster topology diagram"
          className="h-[340px] w-full border-t border-border sm:h-[380px]"
        >
          <ReactFlow
            nodes={nodes}
            edges={edges}
            nodeTypes={nodeTypes}
            fitView
            fitViewOptions={{ padding: 0.25 }}
            nodesDraggable={false}
            nodesConnectable={false}
            elementsSelectable={false}
            nodesFocusable={false}
            edgesFocusable={false}
            minZoom={0.4}
            maxZoom={1.2}
            proOptions={{ hideAttribution: true }}
            className="bg-card"
          >
            <Background gap={20} size={1} color="var(--border)" />
            <Controls showInteractive={false} className="!border-border !bg-card !shadow-none" />
          </ReactFlow>
        </div>
        {cluster.leader === null && (
          <p className="border-t border-border px-5 py-3 text-[11px] leading-relaxed text-muted-foreground">
            {cluster.hasSplitLeaders
              ? 'Multiple nodes report LEADER, so no single leader-to-peer links are drawn. Nodes are shown as reported.'
              : "Leader-to-peer links appear when exactly one reachable node reports LEADER. Edges come from that leader's own peer list."}
          </p>
        )}
      </CardContent>
    </Card>
  )
}
