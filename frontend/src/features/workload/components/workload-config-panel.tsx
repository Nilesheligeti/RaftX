'use client'

import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/components/ui/select'
import {
  MAX_CONCURRENT_CLIENTS,
  MAX_OPERATION_COUNT,
  MIN_CONCURRENT_CLIENTS,
  MIN_OPERATION_COUNT,
  validateWorkloadConfig,
  type WorkloadConfig,
  type WorkloadProfileId,
} from '../lib/workload-config'
import { WORKLOAD_PROFILES, getWorkloadProfile } from '../lib/workload-profiles'
import type { WorkloadStatus } from './workload-metrics'

interface WorkloadConfigPanelProps {
  config: WorkloadConfig
  onChange: (config: WorkloadConfig) => void
  status: WorkloadStatus
  hasReachableNode: boolean
  onStart: () => void
  onPause: () => void
  onResume: () => void
  onStop: () => void
  onReset: () => void
}

export function WorkloadConfigPanel({
  config,
  onChange,
  status,
  hasReachableNode,
  onStart,
  onPause,
  onResume,
  onStop,
  onReset,
}: WorkloadConfigPanelProps) {
  const update = (patch: Partial<WorkloadConfig>) => {
    onChange({ ...config, ...patch })
  }
  const isActive = status === 'running' || status === 'paused'
  const validation = validateWorkloadConfig(config)
  const profile = getWorkloadProfile(config.profileId)

  return (
    <section
      aria-label="Workload configuration"
      className="rounded-xl border border-border/80 bg-card p-4"
    >
      <h2 className="text-sm font-semibold">Workload configuration</h2>
      <p className="mt-1 text-xs leading-relaxed text-muted-foreground">
        Every operation is a real HTTP call to a RaftX node API. Writes are
        proposed through Raft consensus; reads use linearizable ReadIndex or
        are forwarded to the leader. Each run uses isolated keys under{' '}
        <span className="font-mono">{profile.namespace}</span>.
      </p>

      <div className="mt-4 grid gap-4 sm:grid-cols-3">
        <div className="space-y-1.5">
          <Label htmlFor="workload-profile">Workload profile</Label>
          <Select
            value={config.profileId}
            onValueChange={(value) =>
              update({ profileId: value as WorkloadProfileId })
            }
            disabled={isActive}
          >
            <SelectTrigger id="workload-profile" className="w-full">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              {WORKLOAD_PROFILES.map((item) => (
                <SelectItem key={item.id} value={item.id}>
                  {item.label}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>

        <div className="space-y-1.5">
          <Label htmlFor="workload-count">Operation count</Label>
          <Input
            id="workload-count"
            type="number"
            min={MIN_OPERATION_COUNT}
            max={MAX_OPERATION_COUNT}
            value={config.operationCount}
            disabled={isActive}
            onChange={(event) =>
              update({ operationCount: Number(event.target.value) })
            }
          />
        </div>

        <div className="space-y-1.5">
          <Label htmlFor="workload-clients">Concurrent clients</Label>
          <Input
            id="workload-clients"
            type="number"
            min={MIN_CONCURRENT_CLIENTS}
            max={MAX_CONCURRENT_CLIENTS}
            value={config.concurrentClients}
            disabled={isActive}
            onChange={(event) =>
              update({ concurrentClients: Number(event.target.value) })
            }
          />
        </div>
      </div>

      <div className="mt-4 rounded-lg border border-border/70 bg-background/40 p-3">
        <p className="text-xs text-muted-foreground">{profile.description}</p>
        <div className="mt-2 flex flex-wrap gap-1.5">
          {profile.operations.map((operation) => (
            <span
              key={operation}
              className="rounded border border-border bg-card px-1.5 py-0.5 font-mono text-[10px] text-muted-foreground"
            >
              {operation}
            </span>
          ))}
        </div>
      </div>

      <div className="mt-4 flex flex-wrap gap-2">
        <Button
          type="button"
          onClick={onStart}
          disabled={isActive || !hasReachableNode || validation !== null}
        >
          Start workload
        </Button>
        <Button
          type="button"
          variant="outline"
          onClick={onPause}
          disabled={status !== 'running'}
        >
          Pause
        </Button>
        <Button
          type="button"
          variant="outline"
          onClick={onResume}
          disabled={status !== 'paused'}
        >
          Resume
        </Button>
        <Button
          type="button"
          variant="destructive"
          onClick={onStop}
          disabled={!isActive}
        >
          Stop
        </Button>
        <Button
          type="button"
          variant="outline"
          onClick={onReset}
          disabled={isActive}
        >
          Reset
        </Button>
      </div>

      {!hasReachableNode && (
        <p role="alert" className="mt-2 text-[11px] leading-relaxed text-danger">
          No reachable node is available to run workload operations.
        </p>
      )}
      {validation !== null && (
        <p role="alert" className="mt-2 text-[11px] leading-relaxed text-danger">
          {validation}
        </p>
      )}
    </section>
  )
}
