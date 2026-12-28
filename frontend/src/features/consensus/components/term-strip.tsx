'use client'

import { AlertTriangle, Info, WifiOff } from 'lucide-react'
import { RoleBadge, UnreachableBadge } from '@/components/shared/role-badge'
import { Card, CardContent } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import {
  formatCount,
  heartbeatView,
  nodeLabel,
  termsAgree,
} from '@/lib/format'
import { cn } from '@/lib/utils'
import type { ClusterView } from '@/types/cluster'

const heartbeatDot: Record<string, string> = {
  fresh: 'bg-success',
  stale: 'bg-warning',
  lost: 'bg-danger',
  never: 'bg-muted-foreground/50',
}

interface Notice {
  key: string
  tone: 'warning' | 'danger' | 'info'
  title: string
  text: string
}

export function TermStrip({
  cluster,
  now,
}: {
  cluster: ClusterView
  now: number | null
}) {
  const statuses = cluster.nodes
    .map((node) => node.status)
    .filter((status): status is NonNullable<typeof status> => status !== null)
  const allPending = cluster.nodes.every((node) => node.isPending)

  const notices: Notice[] = []

  if (!allPending && cluster.reachableCount === 0) {
    notices.push({
      key: 'none',
      tone: 'danger',
      title: 'No nodes responded',
      text: 'None of the configured nodes returned a status reply, so no consensus state can be read. The free backend may be waking up; the console keeps retrying.',
    })
  }
  if (cluster.hasSplitLeaders) {
    notices.push({
      key: 'split',
      tone: 'danger',
      title: 'Multiple leaders reported',
      text: `${cluster.leaders.map((node) => `Node ${node.id}`).join(', ')} report LEADER at the same time. This can happen during a partition or election.`,
    })
  } else if (!allPending && cluster.reachableCount > 0 && cluster.leaders.length === 0) {
    const candidates = statuses.filter((status) => status.role === 'CANDIDATE')
    notices.push({
      key: 'no-leader',
      tone: 'warning',
      title: 'No single leader reported',
      text:
        candidates.length > 0
          ? `${candidates.length} node${candidates.length === 1 ? ' is' : 's are'} CANDIDATE. An election appears to be in progress.`
          : 'Reachable nodes report no LEADER. An election may be about to start or no majority is available.',
    })
  }
  if (!allPending && statuses.length > 1 && !termsAgree(statuses)) {
    notices.push({
      key: 'terms',
      tone: 'info',
      title: 'Nodes report different terms',
      text: statuses
        .map((status) => `Node ${status.nodeId}: term ${status.currentTerm}`)
        .join(' · '),
    })
  }

  return (
    <section aria-label="Roles and terms" className="space-y-3">
      <div className="grid gap-4 md:grid-cols-2 xl:grid-cols-3">
        {cluster.nodes.map((node) => {
          const status = node.status

          if (node.isPending) {
            return (
              <Card
                key={node.id}
                className="gap-0 border-border/80 bg-card py-0 shadow-none"
              >
                <CardContent className="space-y-3 p-5">
                  <div className="flex items-center justify-between">
                    <Skeleton className="h-4 w-16" />
                    <Skeleton className="h-5 w-20 rounded-full" />
                  </div>
                  <Skeleton className="h-7 w-24" />
                  <Skeleton className="h-3 w-40" />
                  <Skeleton className="h-3 w-32" />
                </CardContent>
              </Card>
            )
          }

          const behind = status?.currentTerm !== undefined && cluster.highestTerm !== null && status.currentTerm < cluster.highestTerm

          return (
            <Card
              key={node.id}
              className={cn(
                'gap-0 bg-card py-0 shadow-none transition-colors',
                !status
                  ? 'border-border/80'
                  : behind
                    ? 'border-warning/40'
                    : 'border-border/80',
              )}
            >
              <CardContent className="p-5">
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

                {status ? (
                  <>
                    <div className="mt-4 flex items-baseline gap-2">
                      <span className="font-mono text-2xl font-semibold tabular-nums tracking-tight text-foreground">
                        {formatCount(status.currentTerm)}
                      </span>
                      <span className="text-[11px] uppercase tracking-[0.07em] text-muted-foreground">
                        Term
                      </span>
                      {behind && (
                        <span className="ml-auto text-[11px] text-warning">
                          Below highest term
                        </span>
                      )}
                    </div>
                    <dl className="mt-3 grid grid-cols-2 gap-x-3 gap-y-2 text-xs">
                      <div>
                        <dt className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
                          Voted for
                        </dt>
                        <dd className="mt-0.5 font-mono text-foreground">
                          {nodeLabel(status.votedFor)}
                        </dd>
                      </div>
                      <div>
                        <dt className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
                          Leader
                        </dt>
                        <dd className="mt-0.5 font-mono text-foreground">
                          {nodeLabel(status.leaderId)}
                        </dd>
                      </div>
                    </dl>
                    <div className="mt-4 flex items-center gap-2 text-xs text-muted-foreground">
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
                  </>
                ) : (
                  <p className="mt-4 rounded-lg border border-border/70 bg-muted/30 p-3 text-xs leading-relaxed text-muted-foreground">
                    {node.error ?? 'The node did not answer.'}
                  </p>
                )}
              </CardContent>
            </Card>
          )
        })}
      </div>

      {notices.length > 0 && (
        <div className="space-y-2" role="status" aria-live="polite">
          {notices.map((notice) => {
            const tone = {
              danger: 'border-danger/25 bg-danger/[0.06] text-danger',
              warning: 'border-warning/25 bg-warning/[0.06] text-warning',
              info: 'border-info/25 bg-info/[0.06] text-info',
            }[notice.tone]
            const Icon =
              notice.tone === 'danger' && notice.key === 'none'
                ? WifiOff
                : notice.tone === 'info'
                  ? Info
                  : AlertTriangle
            return (
              <div
                key={notice.key}
                className={cn('flex items-start gap-3 rounded-xl border px-4 py-3', tone)}
              >
                <Icon className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
                <div className="min-w-0">
                  <p className="text-[13px] font-medium">{notice.title}</p>
                  <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
                    {notice.text}
                  </p>
                </div>
              </div>
            )
          })}
        </div>
      )}
    </section>
  )
}
