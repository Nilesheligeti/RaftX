'use client'

import { RoleBadge, UnreachableBadge } from '@/components/shared/role-badge'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { formatCount, heartbeatView, nodeLabel } from '@/lib/format'
import { cn } from '@/lib/utils'
import type { ClusterView } from '@/types/cluster'

const heartbeatDot: Record<string, string> = {
  fresh: 'bg-success',
  stale: 'bg-warning',
  lost: 'bg-danger',
  never: 'bg-muted-foreground/50',
}

const headCell =
  'h-9 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground whitespace-nowrap'

export function VoteTable({
  cluster,
  now,
}: {
  cluster: ClusterView
  now: number | null
}) {
  return (
    <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
      <CardHeader className="px-5 pt-5 pb-4">
        <CardTitle className="text-sm font-semibold">Role and vote table</CardTitle>
        <CardDescription className="mt-1 text-xs text-muted-foreground">
          Vote, leader and heartbeat state as each node reports it in /status.
        </CardDescription>
      </CardHeader>
      <CardContent className="px-0 pb-1">
        <div className="overflow-x-auto border-t border-border">
          <Table>
            <TableHeader>
              <TableRow className="border-border hover:bg-transparent">
                <TableHead className={cn(headCell, 'pl-5')}>Node</TableHead>
                <TableHead className={headCell}>Address</TableHead>
                <TableHead className={headCell}>Role</TableHead>
                <TableHead className={cn(headCell, 'text-right')}>Term</TableHead>
                <TableHead className={cn(headCell, 'text-right')}>Voted for</TableHead>
                <TableHead className={cn(headCell, 'text-right')}>Leader</TableHead>
                <TableHead className={cn(headCell, 'pr-5')}>Heartbeat</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {cluster.nodes.map((node) => {
                const status = node.status
                return (
                  <TableRow key={node.id} className="border-border">
                    <TableCell className="py-3 pl-5 font-medium whitespace-nowrap">
                      Node {status?.nodeId ?? node.id}
                    </TableCell>
                    <TableCell className="py-3 font-mono text-xs text-muted-foreground">
                      {status ? `${status.host}:${status.port}` : node.baseUrl}
                    </TableCell>
                    <TableCell className="py-3">
                      {node.isPending ? (
                        <Skeleton className="h-5 w-20 rounded-full" />
                      ) : status ? (
                        <RoleBadge role={status.role} />
                      ) : (
                        <UnreachableBadge />
                      )}
                    </TableCell>
                    <TableCell className="py-3 text-right font-mono text-xs tabular-nums">
                      {status ? formatCount(status.currentTerm) : '—'}
                    </TableCell>
                    <TableCell className="py-3 text-right font-mono text-xs">
                      {status ? nodeLabel(status.votedFor) : '—'}
                    </TableCell>
                    <TableCell className="py-3 text-right font-mono text-xs">
                      {status ? nodeLabel(status.leaderId) : '—'}
                    </TableCell>
                    <TableCell className="py-3 pr-5">
                      {status ? (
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
                      ) : (
                        <span className="text-xs text-muted-foreground">—</span>
                      )}
                    </TableCell>
                  </TableRow>
                )
              })}
            </TableBody>
          </Table>
        </div>
      </CardContent>
    </Card>
  )
}
