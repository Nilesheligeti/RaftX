'use client'

import { BarChart, ThroughputChart, type ChartDatum } from './benchmark-charts'
import type { BenchmarkResult, BenchmarkRunStatus } from '../lib/benchmark-engine'
import type { EventDerivedMetrics } from '../lib/benchmark-metrics'

interface BenchmarkResultsProps {
  result: BenchmarkResult
  eventMetrics: EventDerivedMetrics
}

function formatMs(value: number | null): string {
  return value === null ? '—' : `${value.toFixed(1)} ms`
}

function formatPercent(value: number | null): string {
  return value === null ? '—' : `${value.toFixed(1)}%`
}

function formatRate(value: number | null): string {
  return value === null ? '—' : `${value.toFixed(2)} ops/s`
}

function statusLabel(status: BenchmarkRunStatus): string {
  switch (status) {
    case 'running':
      return 'Running (live)'
    case 'completed':
      return 'Completed'
    case 'cancelled':
      return 'Cancelled'
    case 'duration-exceeded':
      return 'Duration limit reached'
  }
}

function statusClass(status: BenchmarkRunStatus): string {
  switch (status) {
    case 'running':
      return 'border-info/30 bg-info/10 text-info'
    case 'completed':
      return 'border-success/30 bg-success/10 text-success'
    case 'cancelled':
    case 'duration-exceeded':
      return 'border-warning/30 bg-warning/10 text-warning'
  }
}

export function BenchmarkResults({ result, eventMetrics }: BenchmarkResultsProps) {
  const metrics = result.metrics

  const latencyData: ChartDatum[] = []
  if (metrics.p50 !== null) {
    latencyData.push({ label: 'P50', value: metrics.p50, color: 'bg-info' })
  }
  if (metrics.p95 !== null) {
    latencyData.push({ label: 'P95', value: metrics.p95, color: 'bg-warning' })
  }
  if (metrics.p99 !== null) {
    latencyData.push({ label: 'P99', value: metrics.p99, color: 'bg-danger' })
  }

  const readWriteData: ChartDatum[] = []
  if (metrics.readAverageLatencyMs !== null) {
    readWriteData.push({
      label: 'Read avg',
      value: metrics.readAverageLatencyMs,
      color: 'bg-info',
    })
  }
  if (metrics.writeAverageLatencyMs !== null) {
    readWriteData.push({
      label: 'Write avg',
      value: metrics.writeAverageLatencyMs,
      color: 'bg-success',
    })
  }

  const replicationData = (() => {
    const sorted = [...eventMetrics.replicationDelays].sort((a, b) => a - b)
    if (sorted.length === 0) {
      return []
    }
    const mean =
      sorted.reduce((sum, value) => sum + value, 0) / sorted.length
    const mid = Math.floor(sorted.length / 2)
    const median =
      sorted.length % 2 === 1
        ? (sorted[mid] ?? 0)
        : ((sorted[mid - 1] ?? 0) + (sorted[mid] ?? 0)) / 2
    const max = sorted[sorted.length - 1] ?? 0
    return [
      { label: 'Mean', value: mean, color: 'bg-success' },
      { label: 'Median', value: median, color: 'bg-info' },
      { label: 'Max', value: max, color: 'bg-warning' },
    ]
  })()

  const successData = [
    { label: 'Success', value: metrics.successful, color: 'bg-success' },
    { label: 'Failed', value: metrics.failed, color: 'bg-danger' },
  ]

  return (
    <section
      aria-label="Benchmark results"
      className="rounded-xl border border-border/80 bg-card p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="text-sm font-semibold">Benchmark results</h2>
        <span
          className={`rounded-full border px-2 py-0.5 text-[10px] font-medium ${statusClass(result.status)}`}
        >
          {statusLabel(result.status)}
        </span>
      </div>
      <p className="mt-1 text-xs text-muted-foreground">
        Measurements are from actual request latencies and matched event
        timestamps. Latencies cover completed requests; percentiles use the
        nearest-rank method.
      </p>

      <div className="mt-4 grid gap-4 sm:grid-cols-2">
        <div className="rounded-lg border border-border/70 bg-background/40 p-3">
          <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
            Request latency summary
          </p>
          <dl className="mt-2 space-y-1 text-xs">
            <div className="flex justify-between gap-2">
              <dt className="text-muted-foreground">Average</dt>
              <dd className="font-mono">{formatMs(metrics.averageLatencyMs)}</dd>
            </div>
            <div className="flex justify-between gap-2">
              <dt className="text-muted-foreground">Minimum</dt>
              <dd className="font-mono">{formatMs(metrics.minLatencyMs)}</dd>
            </div>
            <div className="flex justify-between gap-2">
              <dt className="text-muted-foreground">Maximum</dt>
              <dd className="font-mono">{formatMs(metrics.maxLatencyMs)}</dd>
            </div>
            <div className="flex justify-between gap-2">
              <dt className="text-muted-foreground">P50</dt>
              <dd className="font-mono">{formatMs(metrics.p50)}</dd>
            </div>
            <div className="flex justify-between gap-2">
              <dt className="text-muted-foreground">P95</dt>
              <dd className="font-mono">{formatMs(metrics.p95)}</dd>
            </div>
            <div className="flex justify-between gap-2">
              <dt className="text-muted-foreground">P99</dt>
              <dd className="font-mono">{formatMs(metrics.p99)}</dd>
            </div>
            <div className="flex justify-between gap-2">
              <dt className="text-muted-foreground">Successful ops / second</dt>
              <dd className="font-mono">
                {formatRate(metrics.successfulThroughputPerSecond)}
              </dd>
            </div>
          </dl>
        </div>

        <div className="rounded-lg border border-border/70 bg-background/40 p-3">
          <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
            Read/write latency
          </p>
          {readWriteData.length > 0 ? (
            <BarChart data={readWriteData} unit="ms" />
          ) : (
            <p className="py-2 text-xs text-muted-foreground">
              No completed read or write requests yet.
            </p>
          )}
          <p className="text-[11px] text-muted-foreground">
            Reads ({metrics.readCount}): {formatMs(metrics.readAverageLatencyMs)}
            {' · '}
            Writes ({metrics.writeCount}):{' '}
            {formatMs(metrics.writeAverageLatencyMs)}
          </p>
        </div>
      </div>

      <div className="mt-4 rounded-lg border border-border/70 bg-background/40 p-3">
        <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
          P50 / P95 / P99 latency
        </p>
        {latencyData.length > 0 ? (
          <BarChart data={latencyData} unit="ms" />
        ) : (
          <p className="py-2 text-xs text-muted-foreground">
            No completed requests yet.
          </p>
        )}
      </div>

      <div className="mt-4 rounded-lg border border-border/70 bg-background/40 p-3">
        <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
          Replication delay (ms)
        </p>
        {replicationData.length > 0 ? (
          <BarChart data={replicationData} unit="ms" />
        ) : (
          <p className="py-2 text-xs text-muted-foreground">
            No reliable matched leader-send to follower-sync timestamps are
            available in this run window.
          </p>
        )}
      </div>

      <div className="mt-4 rounded-lg border border-border/70 bg-background/40 p-3">
        <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
          Successful and failed requests
        </p>
        {metrics.completed > 0 ? (
          <BarChart data={successData} />
        ) : (
          <p className="py-2 text-xs text-muted-foreground">
            No completed requests yet.
          </p>
        )}
      </div>

      <div className="mt-4 overflow-x-auto">
        <table className="w-full text-xs">
          <thead>
            <tr className="text-left text-muted-foreground">
              <th className="pb-1 pr-4 font-medium">Metric</th>
              <th className="pb-1 pr-4 font-medium">Value</th>
            </tr>
          </thead>
          <tbody className="text-muted-foreground">
            <tr>
              <td className="py-1">Total requests (planned)</td>
              <td className="py-1 font-mono">{metrics.totalRequests}</td>
            </tr>
            <tr>
              <td className="py-1">Attempted</td>
              <td className="py-1 font-mono">{metrics.attempted}</td>
            </tr>
            <tr>
              <td className="py-1">Completed</td>
              <td className="py-1 font-mono">{metrics.completed}</td>
            </tr>
            <tr>
              <td className="py-1">Successful</td>
              <td className="py-1 font-mono">{metrics.successful}</td>
            </tr>
            <tr>
              <td className="py-1">Failed</td>
              <td className="py-1 font-mono">{metrics.failed}</td>
            </tr>
            <tr>
              <td className="py-1">Timeouts</td>
              <td className="py-1 font-mono">{metrics.timeoutCount}</td>
            </tr>
            <tr>
              <td className="py-1">Cancelled in flight</td>
              <td className="py-1 font-mono">{metrics.cancelled}</td>
            </tr>
            <tr>
              <td className="py-1">Unattempted</td>
              <td className="py-1 font-mono">{metrics.unattempted}</td>
            </tr>
            <tr>
              <td className="py-1">Success rate</td>
              <td className="py-1 font-mono">{formatPercent(metrics.successRate)}</td>
            </tr>
            <tr>
              <td className="py-1">Error rate</td>
              <td className="py-1 font-mono">{formatPercent(metrics.errorRate)}</td>
            </tr>
            <tr>
              <td className="py-1">Successful ops / second</td>
              <td className="py-1 font-mono">
                {formatRate(metrics.successfulThroughputPerSecond)}
              </td>
            </tr>
            <tr>
              <td className="py-1">Completed ops / second</td>
              <td className="py-1 font-mono">
                {formatRate(metrics.completedThroughputPerSecond)}
              </td>
            </tr>
            {result.setupRequests > 0 && (
              <tr>
                <td className="py-1">Seed writes before measurement</td>
                <td className="py-1 font-mono">{result.setupRequests}</td>
              </tr>
            )}
          </tbody>
        </table>
      </div>

      <div className="mt-4 rounded-lg border border-border/70 bg-background/40 p-3">
        <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
          Throughput over time (successful operations)
        </p>
        <div className="overflow-x-auto">
          <ThroughputChart
            samples={result.samples}
            startedAt={result.startedAt}
            endedAt={result.endedAt}
          />
        </div>
      </div>
    </section>
  )
}
