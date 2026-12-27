'use client'

import { Crown, Network } from 'lucide-react'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { formatCount } from '@/lib/format'
import type { ClusterView } from '@/types/cluster'
import { RoleBadge } from '@/components/shared/role-badge'

export function LeaderPeerTable({ cluster }: { cluster: ClusterView }) {
  const leader = cluster.leader
  const leaderStatus = leader?.status ?? null

  if (!leader || !leaderStatus) {
    const split = cluster.hasSplitLeaders
    return (
      <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
        <CardHeader className="px-5 pt-5 pb-0">
          <div className="flex items-center gap-2">
            <Network className="size-4 text-muted-foreground" aria-hidden="true" />
            <CardTitle className="text-sm font-semibold">Replication progress</CardTitle>
          </div>
          <CardDescription className="text-xs text-muted-foreground">
            Per-peer match and next indexes from the current leader.
          </CardDescription>
        </CardHeader>
        <CardContent className="px-5 pt-4 pb-5">
          <p className="rounded-lg border border-dashed border-border bg-muted/20 px-4 py-5 text-sm text-muted-foreground">
            {split
              ? 'Multiple nodes report LEADER, so there is no single replication view. The nodes section below shows each node as it reported.'
              : cluster.reachableCount === 0
                ? 'No node is reachable, so replication progress cannot be read.'
                : 'Replication progress appears when exactly one reachable node reports LEADER.'}
          </p>
        </CardContent>
      </Card>
    )
  }

  const rows = leaderStatus.peers.filter((peer) => peer.id !== leaderStatus.nodeId)

  return (
    <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
      <CardHeader className="px-5 pt-5 pb-4">
        <div className="flex flex-wrap items-start justify-between gap-2">
          <div>
            <div className="flex items-center gap-2">
              <Crown className="size-4 text-success" aria-hidden="true" />
              <CardTitle className="text-sm font-semibold">
                Replication from Node {leaderStatus.nodeId}
              </CardTitle>
            </div>
            <CardDescription className="mt-1 text-xs text-muted-foreground">
              Leader term {leaderStatus.currentTerm} · log head{' '}
              <span className="font-mono text-foreground/80">
                {formatCount(leaderStatus.lastLogIndex)}
              </span>{' '}
              · commit{' '}
              <span className="font-mono text-foreground/80">
                {formatCount(leaderStatus.commitIndex)}
              </span>
            </CardDescription>
          </div>
          <p className="max-w-sm text-[11px] leading-relaxed text-muted-foreground">
            Match index is the highest entry the leader knows is copied on a
            peer. Lag is the leader log head minus match index.
          </p>
        </div>
      </CardHeader>

      <CardContent className="px-0 pb-1">
        <div className="overflow-x-auto border-t border-border">
          <Table>
            <TableHeader>
              <TableRow className="border-border hover:bg-transparent">
                <TableHead className="h-9 pl-5 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Node
                </TableHead>
                <TableHead className="h-9 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Address
                </TableHead>
                <TableHead className="h-9 text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Reported role
                </TableHead>
                <TableHead className="h-9 text-right text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Match index
                </TableHead>
                <TableHead className="h-9 text-right text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Next index
                </TableHead>
                <TableHead className="h-9 pr-5 text-right text-[11px] font-medium uppercase tracking-[0.07em] text-muted-foreground">
                  Lag
                </TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {rows.map((peer) => {
                const peerNode = cluster.nodes.find((node) => node.id === peer.id)
                const peerStatus = peerNode?.status ?? null
                const lag =
                  peer.matchIndex >= 0
                    ? Math.max(0, leaderStatus.lastLogIndex - peer.matchIndex)
                    : null
                return (
                  <TableRow key={peer.id} className="border-border">
                    <TableCell className="py-3 pl-5 font-medium">
                      Node {peer.id}
                    </TableCell>
                    <TableCell className="py-3 font-mono text-xs text-muted-foreground">
                      {peer.address}
                    </TableCell>
                    <TableCell className="py-3">
                      {peerStatus ? (
                        <RoleBadge role={peerStatus.role} />
                      ) : (
                        <span className="text-xs text-muted-foreground">
                          Unreachable
                        </span>
                      )}
                    </TableCell>
                    <TableCell className="py-3 text-right font-mono text-xs tabular-nums">
                      {peer.matchIndex >= 0 ? formatCount(peer.matchIndex) : '—'}
                    </TableCell>
                    <TableCell className="py-3 text-right font-mono text-xs tabular-nums">
                      {peer.nextIndex >= 0 ? formatCount(peer.nextIndex) : '—'}
                    </TableCell>
                    <TableCell className="py-3 pr-5 text-right font-mono text-xs tabular-nums">
                      {lag === null ? (
                        '—'
                      ) : lag === 0 ? (
                        <span className="text-success">0 · in sync</span>
                      ) : (
                        <span className="text-warning">{formatCount(lag)}</span>
                      )}
                    </TableCell>
                  </TableRow>
                )
              })}
              {rows.length === 0 && (
                <TableRow className="border-border hover:bg-transparent">
                  <TableCell
                    colSpan={6}
                    className="py-6 text-center text-sm text-muted-foreground"
                  >
                    The leader has no other peers configured.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </div>
      </CardContent>
    </Card>
  )
}
