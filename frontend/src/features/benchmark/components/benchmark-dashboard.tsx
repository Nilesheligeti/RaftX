'use client'

import { useMemo, useRef, useState } from 'react'
import { NODE_CONFIGS } from '@/config/env'
import {
  DEFAULT_BENCHMARK_CONFIG,
  validateBenchmarkConfig,
} from '../lib/benchmark-config'
import { runBenchmark, type BenchmarkResult } from '../lib/benchmark-engine'
import { deriveEventMetrics } from '../lib/benchmark-metrics'
import { BenchmarkConfigPanel } from './benchmark-config-panel'
import { BenchmarkResults } from './benchmark-results'
import { useClusterStatus } from '@/features/cluster/hooks/use-cluster-status'
import { useConsensusEvents } from '@/features/visualization/hooks/use-consensus-events'

type DashboardStatus =
  | 'idle'
  | 'running'
  | 'completed'
  | 'cancelled'
  | 'duration-exceeded'
  | 'failed'

function statusLabel(status: DashboardStatus): string {
  switch (status) {
    case 'idle':
      return 'Idle'
    case 'running':
      return 'Running'
    case 'completed':
      return 'Completed'
    case 'cancelled':
      return 'Cancelled'
    case 'duration-exceeded':
      return 'Duration limit reached'
    case 'failed':
      return 'Failed'
  }
}

function statusClass(status: DashboardStatus): string {
  switch (status) {
    case 'running':
      return 'border-info/30 bg-info/10 text-info'
    case 'completed':
      return 'border-success/30 bg-success/10 text-success'
    case 'cancelled':
    case 'duration-exceeded':
      return 'border-warning/30 bg-warning/10 text-warning'
    case 'failed':
      return 'border-danger/30 bg-danger/10 text-danger'
    case 'idle':
      return 'border-border/80 bg-background/40 text-muted-foreground'
  }
}

function formatDuration(ms: number): string {
  if (!Number.isFinite(ms) || ms < 0) {
    return '—'
  }
  if (ms < 1000) {
    return `${Math.round(ms)} ms`
  }
  return `${(ms / 1000).toFixed(1)} s`
}

function formatRate(value: number | null): string {
  return value === null ? '—' : `${value.toFixed(2)} ops/s`
}

export function BenchmarkDashboard() {
  const { cluster } = useClusterStatus()
  const events = useConsensusEvents(cluster.nodes)
  const [config, setConfig] = useState(DEFAULT_BENCHMARK_CONFIG)
  const [result, setResult] = useState<BenchmarkResult | null>(null)
  const [isRunning, setIsRunning] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [lastStatus, setLastStatus] = useState<DashboardStatus>('idle')
  const abortRef = useRef<AbortController | null>(null)
  const runningRef = useRef(false)

  const targetBaseUrl = useMemo(() => {
    const node = cluster.leader ?? cluster.nodes.find((node) => node.status !== null)
    return node?.baseUrl ?? null
  }, [cluster])

  const eventMetrics = useMemo(
    () =>
      deriveEventMetrics(
        events,
        result
          ? { startMs: result.startedAt, endMs: result.endedAt }
          : undefined,
      ),
    [events, result],
  )

  const start = async () => {
    if (runningRef.current) {
      return
    }
    setError(null)
    const configProblem = validateBenchmarkConfig(config)
    if (configProblem !== null) {
      setError(configProblem)
      return
    }
    if (!targetBaseUrl) {
      setLastStatus('failed')
      setError('No reachable node is available to benchmark.')
      return
    }
    runningRef.current = true
    setIsRunning(true)
    setResult(null)
    setLastStatus('running')
    const controller = new AbortController()
    abortRef.current = controller
    try {
      const runResult = await runBenchmark(config, targetBaseUrl, {
        signal: controller.signal,
        nodeBaseUrls: NODE_CONFIGS.map((node) => node.baseUrl),
        onProgress: (progress) => {
          if (abortRef.current === controller) {
            setResult(progress)
          }
        },
      })
      setResult(runResult)
      setLastStatus(runResult.status)
    } catch (runError) {
      setResult(null)
      setLastStatus('failed')
      setError(
        runError instanceof Error && runError.message.length > 0
          ? runError.message
          : 'Benchmark failed.',
      )
    } finally {
      if (abortRef.current === controller) {
        abortRef.current = null
      }
      runningRef.current = false
      setIsRunning(false)
    }
  }

  const stop = () => {
    abortRef.current?.abort()
  }

  const reset = () => {
    if (runningRef.current) {
      return
    }
    setResult(null)
    setConfig(DEFAULT_BENCHMARK_CONFIG)
    setError(null)
    setLastStatus('idle')
  }

  const status: DashboardStatus = isRunning ? 'running' : lastStatus
  const metrics = result?.metrics ?? null
  const elapsedMs =
    result === null
      ? null
      : Math.max(0, result.endedAt - result.startedAt)
  const progressPercent =
    metrics !== null && metrics.totalRequests > 0
      ? Math.min(100, (metrics.attempted / metrics.totalRequests) * 100)
      : 0

  return (
    <div className="space-y-7">
      <BenchmarkConfigPanel
        config={config}
        onChange={setConfig}
        isRunning={isRunning}
        onStart={() => {
          void start()
        }}
        onStop={stop}
        onReset={reset}
      />

      {status !== 'idle' && (
        <section
          aria-label="Benchmark progress"
          className="rounded-xl border border-border/80 bg-card p-4"
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-sm font-semibold">Benchmark progress</h2>
            <span
              className={`rounded-full border px-2 py-0.5 text-[10px] font-medium ${statusClass(status)}`}
            >
              {statusLabel(status)}
            </span>
          </div>

          {metrics !== null && result !== null ? (
            <>
              <div
                role="progressbar"
                aria-label="Benchmark request progress"
                aria-valuemin={0}
                aria-valuemax={metrics.totalRequests}
                aria-valuenow={metrics.attempted}
                className="mt-3 h-2 w-full overflow-hidden rounded-full bg-muted"
              >
                <div
                  className="h-full rounded-full bg-primary transition-[width] duration-150"
                  style={{ width: `${progressPercent}%` }}
                />
              </div>
              <div className="mt-2 flex flex-wrap justify-between gap-2 text-xs text-muted-foreground">
                <span>
                  {metrics.attempted} / {metrics.totalRequests} started
                  {' · '}
                  {metrics.successful} successful, {metrics.failed} failed
                </span>
                <span>Elapsed {formatDuration(elapsedMs ?? 0)}</span>
              </div>
              <div className="mt-3 grid grid-cols-2 gap-3 text-xs sm:grid-cols-4">
                <div>
                  <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
                    Completed
                  </p>
                  <p className="mt-0.5 font-mono">{metrics.completed}</p>
                </div>
                <div>
                  <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
                    Cancelled / Unattempted
                  </p>
                  <p className="mt-0.5 font-mono">
                    {metrics.cancelled} / {metrics.unattempted}
                  </p>
                </div>
                <div>
                  <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
                    Timeouts
                  </p>
                  <p className="mt-0.5 font-mono">{metrics.timeoutCount}</p>
                </div>
                <div>
                  <p className="text-[10px] font-medium uppercase tracking-[0.07em] text-muted-foreground/80">
                    Successful throughput
                  </p>
                  <p className="mt-0.5 font-mono">
                    {formatRate(metrics.successfulThroughputPerSecond)}
                  </p>
                </div>
              </div>
            </>
          ) : (
            <p className="mt-2 text-xs text-muted-foreground">
              {status === 'running'
                ? 'Preparing benchmark keys through the leader…'
                : 'The benchmark did not produce measured results.'}
            </p>
          )}
        </section>
      )}

      {error && (
        <div
          role="alert"
          className="rounded-xl border border-danger/25 bg-danger/[0.06] px-4 py-3 text-sm text-danger"
        >
          {error}
        </div>
      )}
      {result && <BenchmarkResults result={result} eventMetrics={eventMetrics} />}
    </div>
  )
}
