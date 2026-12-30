'use client'

import type { WorkloadProgress } from '../lib/workload-engine'

export type WorkloadStatus =
  | 'idle'
  | 'running'
  | 'paused'
  | 'completed'
  | 'stopped'
  | 'error'

interface WorkloadMetricsProps {
  progress: WorkloadProgress | null
  status: WorkloadStatus
  configuredTotal: number
}

function formatDuration(ms: number): string {
  if (ms < 1000) {
    return `${Math.round(ms)} ms`
  }
  return `${(ms / 1000).toFixed(2)} s`
}

const STATUS_LABELS: Record<WorkloadStatus, string> = {
  idle: 'Ready',
  running: 'Running',
  paused: 'Paused',
  completed: 'Completed',
  stopped: 'Stopped',
  error: 'Failed',
}

export function WorkloadMetrics({
  progress,
  status,
  configuredTotal,
}: WorkloadMetricsProps) {
  const completed = progress?.completed ?? 0
  const success = progress?.success ?? 0
  const failure = progress?.failure ?? 0
  const total = progress?.total ?? configuredTotal
  const elapsedMs = progress?.elapsedMs ?? 0
  const throughput = progress?.throughputPerSecond ?? 0
  const percent = total > 0 ? Math.min(100, (completed / total) * 100) : 0

  return (
    <section
      aria-label="Workload progress"
      className="rounded-xl border border-border/80 bg-card p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="text-sm font-semibold">Execution summary</h2>
        <span className="rounded-full border border-border bg-background/50 px-2.5 py-0.5 text-[11px] font-medium text-muted-foreground">
          {STATUS_LABELS[status]}
        </span>
      </div>

      <div className="mt-4 grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-5">
        <div className="rounded-lg border border-border/70 bg-background/40 p-3">
          <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
            Success
          </p>
          <p className="mt-1 font-mono text-xl text-success">{success}</p>
        </div>
        <div className="rounded-lg border border-border/70 bg-background/40 p-3">
          <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
            Failure
          </p>
          <p className="mt-1 font-mono text-xl text-danger">{failure}</p>
        </div>
        <div className="rounded-lg border border-border/70 bg-background/40 p-3">
          <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
            Completed
          </p>
          <p className="mt-1 font-mono text-xl">
            {completed}
            <span className="text-sm text-muted-foreground"> / {total}</span>
          </p>
        </div>
        <div className="rounded-lg border border-border/70 bg-background/40 p-3">
          <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
            Duration
          </p>
          <p className="mt-1 font-mono text-xl">{formatDuration(elapsedMs)}</p>
        </div>
        <div className="rounded-lg border border-border/70 bg-background/40 p-3">
          <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
            Throughput
          </p>
          <p className="mt-1 font-mono text-xl">
            {throughput.toFixed(2)}
            <span className="text-sm text-muted-foreground"> ops/s</span>
          </p>
        </div>
      </div>

      <div className="mt-4">
        <div
          className="h-2 w-full overflow-hidden rounded-full bg-muted"
          role="progressbar"
          aria-valuemin={0}
          aria-valuemax={total}
          aria-valuenow={completed}
          aria-label="Workload completion"
        >
          <div
            className="h-full rounded-full bg-primary transition-[width] duration-150"
            style={{ width: `${percent}%` }}
          />
        </div>
      </div>
    </section>
  )
}
