'use client'

import { useMemo, useState } from 'react'
import {
  AlertTriangle,
  Loader2,
  RefreshCw,
  ServerOff,
} from 'lucide-react'
import { PageHeader } from '@/components/layout/page-header'
import { LastUpdateChip } from '@/components/shared/last-update'
import { Button } from '@/components/ui/button'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/components/ui/card'
import { ClusterSummary } from '@/features/cluster/components/cluster-summary'
import { useClusterStatus } from '@/features/cluster/hooks/use-cluster-status'
import { useNodeControl } from '../hooks/use-node-control'
import type { ControlNodeState } from '@/types/api'
import { cn } from '@/lib/utils'
import { useConsensusEvents } from '../hooks/use-consensus-events'
import { ClusterCanvas } from './cluster-canvas'
import { ClusterHealthPanel } from './cluster-health-panel'
import { EventTimeline } from './event-timeline'
import { NodeInspector } from './node-inspector'

const legendItems = [
  {
    label: 'Leader',
    dot: 'border-success/60 bg-success/20',
    dotInner: 'bg-success',
  },
  {
    label: 'Follower',
    dot: 'border-info/60 bg-info/20',
    dotInner: 'bg-info',
  },
  {
    label: 'Candidate',
    dot: 'border-warning/60 bg-warning/20',
    dotInner: 'bg-warning',
  },
  {
    label: 'Disconnected',
    dot: 'border-dashed border-muted-foreground/60 bg-transparent',
    dotInner: '',
  },
]

function VisualizationLegend() {
  return (
    <div
      aria-label="Node state and connectivity legend"
      className="flex flex-wrap items-center gap-x-3 gap-y-1.5"
    >
      {legendItems.map((item) => (
        <span
          key={item.label}
          className="inline-flex items-center gap-1.5 text-[11px] text-muted-foreground"
        >
          <span
            className={cn(
              'flex size-3 items-center justify-center rounded-full border',
              item.dot,
            )}
            aria-hidden="true"
          >
            {item.dotInner && (
              <span
                className={cn('size-1.5 rounded-full', item.dotInner)}
              />
            )}
          </span>
          {item.label}
        </span>
      ))}
    </div>
  )
}

function AllPendingNotice({ count }: { count: number }) {
  return (
    <div
      role="status"
      aria-live="polite"
      className="flex items-start gap-3 rounded-xl border border-info/25 bg-info/[0.06] px-4 py-3"
    >
      <Loader2
        className="mt-0.5 size-4 shrink-0 animate-spin text-info"
        aria-hidden="true"
      />
      <div className="min-w-0">
        <p className="text-[13px] font-medium text-foreground">
          Loading cluster state
        </p>
        <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
          Waiting for the first status reply from{' '}
          {count === 1 ? 'the configured node' : `${count} configured nodes`}.
          Each node is already placed on the map in its connecting state.
        </p>
      </div>
    </div>
  )
}

function SomeNodesUnreachable({
  nodeIds,
  total,
}: {
  nodeIds: number[]
  total: number
}) {
  return (
    <div
      role="status"
      aria-live="polite"
      className="flex items-start gap-3 rounded-xl border border-warning/25 bg-warning/[0.06] px-4 py-3"
    >
      <AlertTriangle
        className="mt-0.5 size-4 shrink-0 text-warning"
        aria-hidden="true"
      />
      <div className="min-w-0">
        <p className="text-[13px] font-medium text-foreground">
          {nodeIds.length} of {total} nodes{' '}
          {nodeIds.length === 1 ? 'is' : 'are'} unreachable
        </p>
        <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
          Node {nodeIds.join(', Node ')} did not answer the latest poll.{' '}
          {nodeIds.length === 1 ? 'It remains' : 'They remain'} on the map as
          disconnected; the other nodes keep updating.
        </p>
      </div>
    </div>
  )
}

export function ClusterVisualizationView() {
  const { cluster, now, isFetching, refetch } = useClusterStatus()
  const control = useNodeControl()
  const events = useConsensusEvents(cluster.nodes)
  const [selectedId, setSelectedId] = useState<number | null>(null)

  const supervisorStates = useMemo(() => {
    const result: Record<number, ControlNodeState> = {}
    for (const node of control.status?.nodes ?? []) {
      result[node.nodeId] = node.state
    }
    return result
  }, [control.status])

  const noNodesConfigured = cluster.totalCount === 0
  const allPending =
    !noNodesConfigured && cluster.nodes.every((node) => node.isPending)
  const unreachableNodes = cluster.nodes.filter(
    (node) => !node.isPending && node.status === null,
  )
  const selectedNode =
    (selectedId === null
      ? null
      : cluster.nodes.find((node) => node.id === selectedId)) ??
    cluster.leader ??
    cluster.nodes.find((node) => node.status !== null) ??
    cluster.nodes[0] ??
    null

  const retry = () => {
    void refetch()
  }

  return (
    <div className="space-y-7">
      <PageHeader
        eyebrow="Cluster map"
        title="Interactive cluster visualization"
        description="Every configured Raft node is placed and labeled only from its live /status reply. The same one-second poll carries each node's real Raft event journal into the chronological timeline below: no WebSocket endpoint and no simulated events. Pan, zoom and select a node to inspect it."
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <LastUpdateChip
              lastUpdatedAt={cluster.lastUpdatedAt}
              pending={cluster.nodes.some((node) => node.isPending)}
            />
            <Button
              type="button"
              variant="outline"
              size="sm"
              className="h-[34px]"
              onClick={retry}
              disabled={isFetching || noNodesConfigured}
            >
              {isFetching ? (
                <Loader2 className="size-3.5 animate-spin" aria-hidden="true" />
              ) : (
                <RefreshCw className="size-3.5" aria-hidden="true" />
              )}
              Refresh
            </Button>
          </div>
        }
      />

      {noNodesConfigured ? (
        <div
          role="alert"
          className="flex items-start gap-3 rounded-xl border border-danger/25 bg-danger/[0.06] px-4 py-3 text-danger"
        >
          <ServerOff className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
          <div className="min-w-0">
            <p className="text-[13px] font-medium">No Raft nodes configured</p>
            <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
              This build has no node URLs, so there is no real cluster state to
              visualize. Set{' '}
              <code className="font-mono text-foreground/80">
                NEXT_PUBLIC_NODE_URLS
              </code>{' '}
              before building the frontend, then reload the console.
            </p>
          </div>
        </div>
      ) : (
        <>
          {allPending && (
            <AllPendingNotice count={cluster.totalCount} />
          )}

          {!allPending &&
            cluster.reachableCount > 0 &&
            unreachableNodes.length > 0 && (
              <SomeNodesUnreachable
                nodeIds={unreachableNodes.map((node) => node.id)}
                total={cluster.totalCount}
              />
            )}

          <ClusterSummary cluster={cluster} />
          <ClusterHealthPanel
            cluster={cluster}
            events={events}
            now={now}
            control={control}
            onRunAction={control.runAction}
          />

          <div className="grid gap-5 xl:grid-cols-[minmax(0,1fr)_360px]">
            <section aria-label="Cluster visualization" className="min-w-0">
              <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
                <CardHeader className="gap-3 border-b border-border px-5 py-4">
                  <div className="flex flex-wrap items-start justify-between gap-3">
                    <div className="min-w-0">
                      <CardTitle className="text-sm font-semibold">
                        Live Raft topology
                      </CardTitle>
                      <CardDescription className="mt-1 text-xs leading-relaxed">
                        {cluster.nodes.length} configured{' '}
                        {cluster.nodes.length === 1 ? 'node' : 'nodes'} ·{' '}
                        {cluster.reachableCount} reachable. Click a node to
                        inspect it.
                      </CardDescription>
                    </div>
                    <VisualizationLegend />
                  </div>
                </CardHeader>

                <CardContent className="px-0 pb-0">
                  <ClusterCanvas
                    cluster={cluster}
                    now={now}
                    selectedId={selectedNode?.id ?? null}
                    supervisorStates={supervisorStates}
                    onSelect={setSelectedId}
                  />
                  <p className="border-t border-border px-5 py-3 text-[11px] leading-relaxed text-muted-foreground">
                    {cluster.hasSplitLeaders
                      ? 'Multiple nodes report LEADER, so no single leader is highlighted or used as the edge source. Nodes are shown as reported.'
                      : cluster.leader?.status
                        ? `Node ${cluster.leader.id} is the single reported leader and is highlighted in green above the other nodes. Arrows come from its peer list and show each peer's match index and lag behind the leader's last log index.`
                        : allPending
                          ? 'Leader-to-peer links appear once one reachable node reports LEADER. Each node is shown while its first status request is in flight.'
                          : cluster.reachableCount === 0
                            ? 'No node has answered yet, so no roles or leader-to-peer links can be shown. The map keeps every configured node visible.'
                            : 'No single node currently reports LEADER. All reachable nodes are shown with their latest reported roles; leader-to-peer links appear when one leader is known.'}
                  </p>
                </CardContent>
              </Card>
            </section>

            <aside aria-label="Selected node details" className="min-w-0">
              <NodeInspector
                node={selectedNode}
                now={now}
                cluster={cluster}
                control={control}
                onRunAction={control.runAction}
              />
            </aside>
          </div>

          <EventTimeline events={events} isLoading={allPending} />
        </>
      )}
    </div>
  )
}
