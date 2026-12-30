'use client'

import { useMemo } from 'react'
import {
  Background,
  Controls,
  ReactFlow,
  type NodeMouseHandler,
} from '@xyflow/react'
import '@xyflow/react/dist/style.css'
import type { ControlNodeState } from '@/types/api'
import type { ClusterView } from '@/types/cluster'
import {
  buildVisualizationGraph,
  type VisualizationNodeData,
} from '../lib/build-graph'
import { visualizationNodeTypes } from './visualization-node'

export function ClusterCanvas({
  cluster,
  now,
  selectedId,
  supervisorStates,
  onSelect,
}: {
  cluster: ClusterView
  now: number | null
  selectedId: number | null
  supervisorStates: Record<number, ControlNodeState>
  onSelect: (nodeId: number) => void
}) {
  const graph = useMemo(
    () =>
      buildVisualizationGraph(cluster, now, selectedId, supervisorStates),
    [cluster, now, selectedId, supervisorStates],
  )

  const layoutKey = `${graph.leaderId ?? 'no-leader'}-${cluster.nodes.length}`

  const handleNodeClick: NodeMouseHandler = (_, node) => {
    const data = node.data as VisualizationNodeData
    onSelect(data.configId)
  }

  return (
    <div
      role="region"
      aria-label="Interactive Raft cluster graph"
      className="h-[520px] w-full sm:h-[560px]"
    >
      <ReactFlow
        // Re-fit the viewport when the single leader changes, since the layout
        // places the leader above the other nodes. Status polls that keep the
        // same topology do not remount the canvas or reset zoom/pan.
        key={layoutKey}
        nodes={graph.nodes}
        edges={graph.edges}
        nodeTypes={visualizationNodeTypes}
        onNodeClick={handleNodeClick}
        fitView
        fitViewOptions={{ padding: 0.22 }}
        nodesDraggable={false}
        nodesConnectable={false}
        elementsSelectable
        nodesFocusable
        edgesFocusable={false}
        minZoom={0.35}
        maxZoom={1.5}
        proOptions={{ hideAttribution: true }}
        className="bg-card"
      >
        <Background gap={20} size={1} color="var(--border)" />
        <Controls
          showInteractive={false}
          className="!border-border !bg-card !shadow-none"
        />
      </ReactFlow>
    </div>
  )
}
