'use client'

import { RoleBadge } from '@/components/shared/role-badge'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import { formatCount } from '@/lib/format'
import { cn } from '@/lib/utils'
import type { ClusterView } from '@/types/cluster'
import { indexProgress } from '../lib/derive'

function ProgressBar({
  label,
  detail,
  percent,
  tone,
}: {
  label: string
  detail: string
  percent: number | null
  tone: string
}) {
  return (
    <div>
      <div className="flex items-baseline justify-between gap-2 text-[11px]">
        <span className="text-muted-foreground">{label}</span>
        <span className="font-mono tabular-nums text-foreground/80">{detail}</span>
      </div>
      <div
        className="mt-1 h-1.5 overflow-hidden rounded-full bg-muted"
        role="progressbar"
        aria-label={`${label}: ${detail}`}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={percent === null ? 0 : Math.round(percent)}
      >
        <div
          className={cn('h-full rounded-full transition-[width] duration-300', tone)}
          style={{ width: `${percent ?? 0}%` }}
        />
      </div>
    </div>
  )
}

export function ProgressPanel({ cluster }: { cluster: ClusterView }) {
  const reachable = cluster.nodes.filter(
    (node): node is typeof node & { status: NonNullable<typeof node.status> } =>
      node.status !== null,
  )
  const allPending = cluster.nodes.every((node) => node.isPending)

  return (
    <Card className="gap-0 border-border/80 bg-card py-0 shadow-none">
      <CardHeader className="px-5 pt-5 pb-0">
        <CardTitle className="text-sm font-semibold">
          Commit and snapshot progress
        </CardTitle>
        <CardDescription className="text-xs text-muted-foreground">
          Index ratios per reachable node, not rates or timings.
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-5 px-5 pt-4 pb-5">
        {allPending && (
          <>
            <div className="space-y-2">
              <Skeleton className="h-3 w-20" />
              <Skeleton className="h-3 w-full" />
              <Skeleton className="h-3 w-full" />
            </div>
            <div className="space-y-2">
              <Skeleton className="h-3 w-20" />
              <Skeleton className="h-3 w-full" />
              <Skeleton className="h-3 w-full" />
            </div>
          </>
        )}

        {!allPending && reachable.length === 0 && (
          <p className="rounded-lg border border-dashed border-border bg-muted/20 px-4 py-5 text-sm text-muted-foreground">
            No node is reachable, so commit and snapshot progress cannot be
            read.
          </p>
        )}

        {reachable.map((node) => {
          const status = node.status
          const progress = indexProgress(status)
          return (
            <div key={node.id} className="space-y-3">
              <div className="flex items-center justify-between gap-2">
                <div className="flex items-center gap-2">
                  <span className="font-mono text-xs font-semibold text-foreground">
                    Node {status.nodeId}
                  </span>
                  <RoleBadge role={status.role} />
                </div>
                <span className="font-mono text-[11px] text-muted-foreground">
                  term {formatCount(status.currentTerm)}
                </span>
              </div>
              <ProgressBar
                label="Committed · commitIndex / lastLogIndex"
                detail={`${formatCount(progress.committed)} / ${formatCount(progress.lastLog)}`}
                percent={progress.commitPercent}
                tone="bg-primary"
              />
              <ProgressBar
                label="Compacted · snapshotIndex / commitIndex"
                detail={`${formatCount(progress.snapshot)} / ${formatCount(progress.committed)}`}
                percent={progress.snapshotPercent}
                tone="bg-info"
              />
              <p className="text-[11px] leading-relaxed text-muted-foreground">
                {progress.lastLog === 0
                  ? 'No log entries yet.'
                  : progress.snapshot === 0
                    ? 'No snapshot yet. The full retained log is still present.'
                    : `${formatCount(Math.max(0, progress.committed - progress.snapshot))} committed entries are after the snapshot.`}
              </p>
            </div>
          )
        })}
      </CardContent>
    </Card>
  )
}
