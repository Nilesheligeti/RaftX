'use client'

import { AlertCircle } from 'lucide-react'
import { RoleBadge, UnreachableBadge } from '@/components/shared/role-badge'
import {
  Sheet,
  SheetContent,
  SheetDescription,
  SheetHeader,
  SheetTitle,
} from '@/components/ui/sheet'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import {
  formatCount,
  formatUptime,
  heartbeatView,
  nodeLabel,
} from '@/lib/format'
import type { ClusterNode } from '@/types/cluster'

function Field({
  label,
  value,
  mono = true,
}: {
  label: string
  value: string
  mono?: boolean
}) {
  return (
    <div className="min-w-0">
      <dt className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
        {label}
      </dt>
      <dd
        className={
          mono
            ? 'mt-1 font-mono text-[13px] break-words text-foreground'
            : 'mt-1 text-[13px] break-words text-foreground'
        }
      >
        {value}
      </dd>
    </div>
  )
}

export function NodeDetailSheet({
  node,
  now,
  onClose,
}: {
  node: ClusterNode | null
  now: number | null
  onClose: () => void
}) {
  if (!node) {
    return null
  }

  const status = node.status
  const number = status?.nodeId ?? node.id

  return (
    <Sheet open onOpenChange={(open) => !open && onClose()}>
      <SheetContent side="right" className="w-full overflow-y-auto p-0 sm:max-w-md">
        <SheetHeader className="border-b border-border px-5 py-4 text-left">
          <div className="flex items-center gap-2 pr-8">
            <SheetTitle className="text-base">Node {number}</SheetTitle>
            {status ? <RoleBadge role={status.role} /> : <UnreachableBadge />}
          </div>
          <SheetDescription className="font-mono text-xs">
            {status ? `${status.host}:${status.port}` : node.baseUrl}
          </SheetDescription>
        </SheetHeader>

        <div className="space-y-6 px-5 py-5">
          {!status ? (
            <div className="rounded-lg border border-border bg-muted/25 p-3">
              <p className="text-xs text-muted-foreground">
                No status reply from this node.
              </p>
              <p className="mt-2 text-xs leading-relaxed text-warning">
                {node.error ?? 'The node did not answer.'}
              </p>
              <p className="mt-2 text-[11px] leading-relaxed text-muted-foreground">
                The console keeps retrying. On the hosted demo the free backend
                may be waking up; otherwise check that the node process is
                running and that the address in NEXT_PUBLIC_NODE_URLS is correct.
              </p>
            </div>
          ) : (
            <>
              <section aria-label="Identity" className="space-y-3">
                <h3 className="text-xs font-semibold uppercase tracking-[0.07em] text-muted-foreground">
                  Identity
                </h3>
                <dl className="grid grid-cols-2 gap-x-3 gap-y-4">
                  <Field label="Node id" value={String(status.nodeId)} />
                  <Field label="Uptime" value={formatUptime(status.uptimeMs)} />
                  <Field label="Host" value={status.host} />
                  <Field label="Port" value={String(status.port)} />
                  <div className="col-span-2">
                    <Field label="Data folder" value={status.dataDir} />
                  </div>
                  <div className="col-span-2">
                    <Field
                      label="Heartbeat"
                      value={heartbeatView(status, now).label}
                      mono={false}
                    />
                  </div>
                </dl>
              </section>

              <section aria-label="Raft state" className="space-y-3">
                <h3 className="text-xs font-semibold uppercase tracking-[0.07em] text-muted-foreground">
                  Raft state
                </h3>
                <dl className="grid grid-cols-2 gap-x-3 gap-y-4">
                  <Field label="Current term" value={formatCount(status.currentTerm)} />
                  <Field label="Voted for" value={nodeLabel(status.votedFor)} />
                  <Field label="Leader" value={nodeLabel(status.leaderId)} />
                  <Field label="Role" value={status.role} />
                  <Field label="Last log index" value={formatCount(status.lastLogIndex)} />
                  <Field label="Commit index" value={formatCount(status.commitIndex)} />
                  <Field label="Snapshot index" value={formatCount(status.snapshotIndex)} />
                  <Field
                    label="Uncommitted entries"
                    value={formatCount(
                      Math.max(0, status.lastLogIndex - status.commitIndex),
                    )}
                  />
                  <Field
                    label="Retained after snapshot"
                    value={formatCount(
                      Math.max(0, status.lastLogIndex - status.snapshotIndex),
                    )}
                  />
                </dl>
              </section>

              <section aria-label="Configured peers" className="space-y-2">
                <h3 className="text-xs font-semibold uppercase tracking-[0.07em] text-muted-foreground">
                  Configured peers
                </h3>
                <div className="overflow-hidden rounded-lg border border-border">
                  <Table>
                    <TableHeader>
                      <TableRow className="border-border hover:bg-transparent">
                        <TableHead className="h-8 pl-3 text-[10px] uppercase tracking-[0.07em] text-muted-foreground">
                          Peer
                        </TableHead>
                        <TableHead className="h-8 text-[10px] uppercase tracking-[0.07em] text-muted-foreground">
                          Address
                        </TableHead>
                        <TableHead className="h-8 pr-3 text-right text-[10px] uppercase tracking-[0.07em] text-muted-foreground">
                          Match
                        </TableHead>
                        <TableHead className="h-8 pr-3 text-right text-[10px] uppercase tracking-[0.07em] text-muted-foreground">
                          Next
                        </TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {status.peers.map((peer) => (
                        <TableRow key={peer.id} className="border-border">
                          <TableCell className="py-2 pl-3 font-mono text-xs">
                            Node {peer.id}
                          </TableCell>
                          <TableCell className="py-2 font-mono text-[11px] text-muted-foreground">
                            {peer.address}
                          </TableCell>
                          <TableCell className="py-2 pr-3 text-right font-mono text-xs tabular-nums">
                            {peer.matchIndex >= 0 ? formatCount(peer.matchIndex) : '—'}
                          </TableCell>
                          <TableCell className="py-3 pr-3 text-right font-mono text-xs tabular-nums">
                            {peer.nextIndex >= 0 ? formatCount(peer.nextIndex) : '—'}
                          </TableCell>
                        </TableRow>
                      ))}
                      {status.peers.length === 0 && (
                        <TableRow className="border-border hover:bg-transparent">
                          <TableCell
                            colSpan={4}
                            className="py-4 text-center text-xs text-muted-foreground"
                          >
                            This node reports no configured peers.
                          </TableCell>
                        </TableRow>
                      )}
                    </TableBody>
                  </Table>
                </div>
                {status.role !== 'LEADER' && (
                  <p className="text-[11px] leading-relaxed text-muted-foreground">
                    This node is not the leader. Match and next indexes are only
                    reported by the leader; -1 is shown as a dash.
                  </p>
                )}
              </section>

              {node.error && (
                <p className="flex items-start gap-1.5 text-[11px] leading-snug text-warning">
                  <AlertCircle className="mt-px size-3 shrink-0" aria-hidden="true" />
                  Last refresh failed: {node.error}
                </p>
              )}
            </>
          )}
        </div>
      </SheetContent>
    </Sheet>
  )
}
