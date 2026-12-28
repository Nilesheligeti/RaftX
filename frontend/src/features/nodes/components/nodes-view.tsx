'use client'

import { useState } from 'react'
import { ChevronRight } from 'lucide-react'
import { PageHeader } from '@/components/layout/page-header'
import { LastUpdateChip } from '@/components/shared/last-update'
import { RoleBadge, UnreachableBadge } from '@/components/shared/role-badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { useClusterStatus } from '@/features/cluster/hooks/use-cluster-status'
import {
  formatCount,
  formatUptime,
  heartbeatView,
  nodeLabel,
} from '@/lib/format'
import { cn } from '@/lib/utils'
import type { ClusterNode } from '@/types/cluster'
import { NodeDetailSheet } from './node-detail-sheet'

const heartbeatDot: Record<string, string> = {
  fresh: 'bg-success',
  stale: 'bg-warning',
  lost: 'bg-danger',
  never: 'bg-muted-foreground/50',
}

const headCell =
  'h-9 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground whitespace-nowrap'

function numericCell(value: string) {
  return (
    <TableCell className="py-3 text-right font-mono text-xs tabular-nums">
      {value}
    </TableCell>
  )
}

export function NodesView() {
  const { cluster, now } = useClusterStatus()
  const [selectedId, setSelectedId] = useState<number | null>(null)

  const selectedNode =
    selectedId === null
      ? null
      : (cluster.nodes.find((node) => node.id === selectedId) ?? null)

  return (
    <div className="space-y-7">
      <PageHeader
        eyebrow="Operations"
        title="Nodes"
        description="Read-only state of each configured node. Every value comes from that node's /status reply. The backend has no start, stop, restart or configuration API."
        actions={
          <LastUpdateChip
            lastUpdatedAt={cluster.lastUpdatedAt}
            pending={cluster.nodes.some((node) => node.isPending)}
          />
        }
      />

      {!cluster.nodes.some((node) => node.isPending) &&
        cluster.reachableCount === 0 && (
          <div className="flex items-start gap-3 rounded-xl border border-danger/25 bg-danger/[0.06] px-4 py-3 text-danger">
            <span className="mt-0.5 size-2 shrink-0 rounded-full bg-danger" aria-hidden="true" />
            <div>
              <p className="text-[13px] font-medium">No nodes responded</p>
              <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
                None of the configured nodes returned a status reply. The free
                backend may be waking up (30–60 seconds); otherwise check that
                the cluster is running and that NEXT_PUBLIC_NODE_URLS is
                correct.
              </p>
            </div>
          </div>
        )}

      <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
        <CardContent className="px-0 pb-1">
          <div className="overflow-x-auto">
            <Table>
              <TableHeader>
                <TableRow className="border-border hover:bg-transparent">
                  <TableHead className={cn(headCell, 'pl-5')}>Node</TableHead>
                  <TableHead className={headCell}>Address</TableHead>
                  <TableHead className={headCell}>Role</TableHead>
                  <TableHead className={cn(headCell, 'text-right')}>Term</TableHead>
                  <TableHead className={cn(headCell, 'text-right')}>Leader</TableHead>
                  <TableHead className={cn(headCell, 'text-right')}>Voted for</TableHead>
                  <TableHead className={cn(headCell, 'text-right')}>Last log</TableHead>
                  <TableHead className={cn(headCell, 'text-right')}>Commit</TableHead>
                  <TableHead className={cn(headCell, 'text-right')}>Snapshot</TableHead>
                  <TableHead className={cn(headCell, 'text-right')}>Uncommitted</TableHead>
                  <TableHead className={cn(headCell, 'text-right')}>Uptime</TableHead>
                  <TableHead className={headCell}>Heartbeat</TableHead>
                  <TableHead className={cn(headCell, 'pr-5')}>
                    <span className="sr-only">Details</span>
                  </TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {cluster.nodes.map((node) => (
                  <NodeRow
                    key={node.id}
                    node={node}
                    now={now}
                    onInspect={() => setSelectedId(node.id)}
                  />
                ))}
              </TableBody>
            </Table>
          </div>
        </CardContent>
      </Card>

      <NodeDetailSheet node={selectedNode} now={now} onClose={() => setSelectedId(null)} />
    </div>
  )
}

function NodeRow({
  node,
  now,
  onInspect,
}: {
  node: ClusterNode
  now: number | null
  onInspect: () => void
}) {
  const status = node.status

  if (node.isPending) {
    return (
      <TableRow className="border-border hover:bg-transparent">
        {Array.from({ length: 12 }).map((_, index) => (
          <TableCell key={index} className={index === 0 ? 'py-3 pl-5' : 'py-3'}>
            <Skeleton className={cn('h-4', index === 0 ? 'w-16' : 'w-10')} />
          </TableCell>
        ))}
        <TableCell className="py-3 pr-5">
          <Skeleton className="h-4 w-6" />
        </TableCell>
      </TableRow>
    )
  }

  return (
    <TableRow className="border-border">
      <TableCell className="py-3 pl-5">
        <button
          type="button"
          onClick={onInspect}
          className="font-medium text-foreground underline-offset-4 hover:underline focus-visible:ring-2 focus-visible:ring-ring focus-visible:outline-none"
        >
          Node {status?.nodeId ?? node.id}
        </button>
        {!status && node.error && (
          <p className="mt-0.5 max-w-[220px] text-[11px] leading-snug text-warning">
            {node.error}
          </p>
        )}
      </TableCell>
      <TableCell className="py-3 font-mono text-xs text-muted-foreground">
        {status ? `${status.host}:${status.port}` : node.baseUrl}
      </TableCell>
      <TableCell className="py-3">
        {status ? <RoleBadge role={status.role} /> : <UnreachableBadge />}
      </TableCell>
      {status ? (
        <>
          {numericCell(formatCount(status.currentTerm))}
          {numericCell(nodeLabel(status.leaderId))}
          {numericCell(nodeLabel(status.votedFor))}
          {numericCell(formatCount(status.lastLogIndex))}
          {numericCell(formatCount(status.commitIndex))}
          {numericCell(formatCount(status.snapshotIndex))}
          {numericCell(
            formatCount(Math.max(0, status.lastLogIndex - status.commitIndex)),
          )}
          <TableCell className="py-3 text-right font-mono text-xs whitespace-nowrap tabular-nums">
            {formatUptime(status.uptimeMs)}
          </TableCell>
          <TableCell className="py-3">
            <div className="flex items-center gap-1.5 text-xs whitespace-nowrap text-muted-foreground">
              <span
                className={cn(
                  'size-1.5 shrink-0 rounded-full',
                  heartbeatDot[heartbeatView(status, now).level] ??
                    'bg-muted-foreground/50',
                )}
                aria-hidden="true"
              />
              <span>{heartbeatView(status, now).label}</span>
            </div>
          </TableCell>
        </>
      ) : (
        <>
          {Array.from({ length: 8 }).map((_, index) => (
            <TableCell
              key={index}
              className="py-3 text-right font-mono text-xs text-muted-foreground"
            >
              —
            </TableCell>
          ))}
          <TableCell className="py-3 text-xs text-muted-foreground">—</TableCell>
        </>
      )}
      <TableCell className="py-3 pr-5 text-right">
        <Button
          type="button"
          variant="ghost"
          size="icon-sm"
          onClick={onInspect}
          aria-label={`Open details for Node ${status?.nodeId ?? node.id}`}
        >
          <ChevronRight className="size-4" aria-hidden="true" />
        </Button>
      </TableCell>
    </TableRow>
  )
}
