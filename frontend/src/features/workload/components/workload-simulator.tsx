'use client'

import { useMemo, useRef, useState } from 'react'
import { useClusterStatus } from '@/features/cluster/hooks/use-cluster-status'
import {
  DEFAULT_WORKLOAD_CONFIG,
  validateWorkloadConfig,
  type WorkloadConfig,
} from '../lib/workload-config'
import {
  WorkloadControl,
  runWorkload,
  type WorkloadLogEntry,
  type WorkloadProgress,
} from '../lib/workload-engine'
import { getWorkloadProfile } from '../lib/workload-profiles'
import { WorkloadConfigPanel } from './workload-config-panel'
import { WorkloadThroughputChart } from './workload-charts'
import { WorkloadLiveLogs } from './workload-live-logs'
import { WorkloadMetrics, type WorkloadStatus } from './workload-metrics'

const MAX_LOG_ENTRIES = 200

export function WorkloadSimulator() {
  const { cluster } = useClusterStatus()
  const [config, setConfig] = useState<WorkloadConfig>(DEFAULT_WORKLOAD_CONFIG)
  const [status, setStatus] = useState<WorkloadStatus>('idle')
  const [progress, setProgress] = useState<WorkloadProgress | null>(null)
  const [logs, setLogs] = useState<WorkloadLogEntry[]>([])
  const [error, setError] = useState<string | null>(null)
  const controlRef = useRef<WorkloadControl | null>(null)

  const nodeBaseUrls = useMemo(
    () => cluster.nodes.map((node) => node.baseUrl),
    [cluster.nodes],
  )
  const hasReachableNode = cluster.nodes.some((node) => node.status !== null)

  const start = () => {
    if (status === 'running' || status === 'paused' || controlRef.current) {
      return
    }
    const validation = validateWorkloadConfig(config)
    if (validation !== null) {
      setError(validation)
      return
    }
    if (!hasReachableNode) {
      setError('No reachable node is available to run workload operations.')
      return
    }
    const profile = getWorkloadProfile(config.profileId)
    const control = new WorkloadControl()
    controlRef.current = control
    setError(null)
    setLogs([])
    setProgress(null)
    setStatus('running')

    void (async () => {
      try {
        const result = await runWorkload(config, profile, {
          control,
          nodeBaseUrls,
          onLog: (entry) => {
            setLogs((previous) => [entry, ...previous].slice(0, MAX_LOG_ENTRIES))
          },
          onProgress: (next) => {
            setProgress(next)
          },
        })
        setProgress(result)
        setStatus(result.status)
      } catch (runError) {
        if (control.isStopped) {
          setStatus('stopped')
        } else {
          setError(
            runError instanceof Error ? runError.message : 'Workload failed.',
          )
          setStatus('error')
        }
      } finally {
        if (controlRef.current === control) {
          controlRef.current = null
        }
      }
    })()
  }

  const pause = () => {
    if (status !== 'running' || !controlRef.current) {
      return
    }
    controlRef.current.pause()
    setStatus('paused')
  }

  const resume = () => {
    if (status !== 'paused' || !controlRef.current) {
      return
    }
    controlRef.current.resume()
    setStatus('running')
  }

  const stop = () => {
    if (!controlRef.current) {
      return
    }
    controlRef.current.stop()
  }

  const reset = () => {
    if (status === 'running' || status === 'paused' || controlRef.current) {
      return
    }
    setStatus('idle')
    setProgress(null)
    setLogs([])
    setError(null)
  }

  return (
    <div className="space-y-7">
      <div className="space-y-1.5">
        <p className="text-[11px] font-medium uppercase tracking-[0.1em] text-primary">
          Workload simulator
        </p>
        <h1 className="text-2xl font-semibold tracking-tight text-foreground">
          Workload Simulator
        </h1>
        <p className="max-w-3xl text-sm leading-relaxed text-muted-foreground">
          Run concurrent Banking, E-commerce Inventory, Distributed Cache and
          User Session workloads against the live RaftX APIs. Start, pause and
          stop execution, watch per-operation results arrive in real time, and
          measure actual duration and throughput.
        </p>
      </div>

      <WorkloadConfigPanel
        config={config}
        onChange={setConfig}
        status={status}
        hasReachableNode={hasReachableNode}
        onStart={start}
        onPause={pause}
        onResume={resume}
        onStop={stop}
        onReset={reset}
      />

      {error && (
        <div
          role="alert"
          className="rounded-xl border border-danger/25 bg-danger/[0.06] px-4 py-3 text-sm text-danger"
        >
          {error}
        </div>
      )}

      <WorkloadMetrics
        progress={progress}
        status={status}
        configuredTotal={config.operationCount}
      />

      <section
        aria-label="Workload throughput"
        className="rounded-xl border border-border/80 bg-card p-4"
      >
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <h2 className="text-sm font-semibold">Throughput visualization</h2>
          <span className="font-mono text-[11px] text-muted-foreground">
            completed operations per second
          </span>
        </div>
        <div className="mt-3">
          <WorkloadThroughputChart
            buckets={
              progress?.buckets ?? [{ label: '0s', value: 0 }]
            }
          />
        </div>
      </section>

      <WorkloadLiveLogs logs={logs} />
    </div>
  )
}
