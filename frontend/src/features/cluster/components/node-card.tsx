'use client'

import { motion } from 'framer-motion'
import { AlertCircle, WifiOff } from 'lucide-react'
import { Card, CardContent, CardHeader } from '@/components/ui/card'
import {
  formatCount,
  formatUptime,
  heartbeatView,
  nodeLabel,
} from '@/lib/format'
import { cn } from '@/lib/utils'
import type { ClusterNode } from '@/types/cluster'
import { RoleBadge, UnreachableBadge } from '@/components/shared/role-badge'

const heartbeatDot: Record<string, string> = {
  fresh: 'bg-success',
  stale: 'bg-warning',
  lost: 'bg-danger',
  never: 'bg-muted-foreground/50',
}

function Stat({
  label,
  value,
  title,
}: {
  label: string
  value: string
  title?: string
}) {
  return (
    <div className="min-w-0">
      <dt className="truncate text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
        {label}
      </dt>
      <dd
        className="mt-1 truncate font-mono text-[13px] font-medium tabular-nums text-foreground"
        title={title ?? value}
      >
        {value}
      </dd>
    </div>
  )
}

export function NodeCard({
  node,
  now,
  index,
}: {
  node: ClusterNode
  now: number | null
  index: number
}) {
  const status = node.status

  return (
    <motion.div
      initial={{ opacity: 0, y: 6 }}
      animate={{ opacity: 1, y: 0 }}
      transition={{ duration: 0.18, delay: Math.min(index, 5) * 0.03, ease: 'easeOut' }}
      className="h-full"
    >
      <Card className="h-full gap-0 border-border/80 bg-card py-0 shadow-none transition-colors hover:border-border">
        <CardHeader className="px-5 pt-5 pb-0">
          <div className="flex items-start justify-between gap-3">
            <div className="min-w-0">
              <h3 className="text-sm font-semibold tracking-tight text-foreground">
                Node {status?.nodeId ?? node.id}
              </h3>
              <p className="mt-0.5 truncate font-mono text-[11px] text-muted-foreground">
                {status ? `${status.host}:${status.port}` : node.baseUrl}
              </p>
            </div>
            {status ? <RoleBadge role={status.role} /> : <UnreachableBadge />}
          </div>
        </CardHeader>

        <CardContent className="px-5 pt-4 pb-5">
          {!status ? (
            <UnreachableNodeError error={node.error} />
          ) : (
            <>
              <div className="flex items-center gap-2 text-xs text-muted-foreground">
                <span
                  className={cn(
                    'size-2 shrink-0 rounded-full',
                    heartbeatDot[heartbeatView(status, now).level] ??
                      'bg-muted-foreground/50',
                  )}
                  aria-hidden="true"
                />
                <span className="truncate">
                  {heartbeatView(status, now).label}
                </span>
              </div>

              <SeparatorLine />

              <dl className="grid grid-cols-3 gap-x-3 gap-y-4">
                <Stat label="Term" value={formatCount(status.currentTerm)} />
                <Stat label="Leader" value={nodeLabel(status.leaderId)} />
                <Stat label="Voted for" value={nodeLabel(status.votedFor)} />
                <Stat
                  label="Last log"
                  value={formatCount(status.lastLogIndex)}
                />
                <Stat label="Commit" value={formatCount(status.commitIndex)} />
                <Stat
                  label="Snapshot"
                  value={formatCount(status.snapshotIndex)}
                />
                <Stat
                  label="Uncommitted"
                  value={formatCount(
                    Math.max(0, status.lastLogIndex - status.commitIndex),
                  )}
                  title="lastLogIndex minus commitIndex"
                />
                <Stat
                  label="Retained"
                  value={formatCount(
                    Math.max(0, status.lastLogIndex - status.snapshotIndex),
                  )}
                  title="Log entries retained after the snapshot index"
                />
                <Stat label="Uptime" value={formatUptime(status.uptimeMs)} />
              </dl>

              <p
                className="mt-4 truncate font-mono text-[10px] text-muted-foreground/60"
                title={status.dataDir}
              >
                {status.dataDir}
              </p>

              {node.error && (
                <p className="mt-3 flex items-start gap-1.5 text-[11px] leading-snug text-warning">
                  <AlertCircle
                    className="mt-px size-3 shrink-0"
                    aria-hidden="true"
                  />
                  Last refresh failed: {node.error}
                </p>
              )}
            </>
          )}
        </CardContent>
      </Card>
    </motion.div>
  )
}

function UnreachableNodeError({ error }: { error: string | null }) {
  return (
    <div role="status">
      <div className="flex items-center gap-2 text-xs text-muted-foreground">
        <WifiOff className="size-3.5 shrink-0" aria-hidden="true" />
        <span>No status reply from this node</span>
      </div>
      <p className="mt-3 rounded-lg border border-border/70 bg-muted/30 p-3 text-xs leading-relaxed text-muted-foreground">
        {error ?? 'The node did not answer.'}
      </p>
      <p className="mt-3 text-[11px] leading-relaxed text-muted-foreground/80">
        The console keeps retrying every second. On the hosted demo the free
        backend may be waking up; otherwise check that the node process is
        running and that the address in{' '}
        <code className="font-mono text-foreground/80">
          NEXT_PUBLIC_NODE_URLS
        </code>{' '}
        is correct. The other nodes stay visible.
      </p>
    </div>
  )
}

function SeparatorLine() {
  return <div className="my-4 h-px bg-border" aria-hidden="true" />
}
