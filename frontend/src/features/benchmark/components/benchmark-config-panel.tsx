'use client'

import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import {
  MAX_CONCURRENT_CLIENTS,
  MAX_KEY_SIZE,
  MAX_VALUE_SIZE,
  MIN_BENCHMARK_DURATION_MS,
  MIN_KEY_SIZE,
  validateBenchmarkConfig,
  type BenchmarkConfig,
} from '../lib/benchmark-config'

interface BenchmarkConfigPanelProps {
  config: BenchmarkConfig
  onChange: (config: BenchmarkConfig) => void
  isRunning: boolean
  onStart: () => void
  onStop: () => void
  onReset: () => void
  disabled?: boolean
}

export function BenchmarkConfigPanel({
  config,
  onChange,
  isRunning,
  onStart,
  onStop,
  onReset,
  disabled,
}: BenchmarkConfigPanelProps) {
  const update = (patch: Partial<BenchmarkConfig>) => {
    onChange({ ...config, ...patch })
  }
  const validationError = validateBenchmarkConfig(config)
  const inputsDisabled = isRunning || Boolean(disabled)

  return (
    <section
      aria-label="Benchmark configuration"
      className="rounded-xl border border-border/80 bg-card p-4"
    >
      <h2 className="text-sm font-semibold">Benchmark configuration</h2>
      <p className="mt-1 text-xs text-muted-foreground">
        Requests are real HTTP GET/PUT calls to the cluster KV API. Reads use
        linearizable ReadIndex and writes go through Raft consensus. Keys are
        isolated under a per-run prefix; read keys are seeded through the
        leader before measurement and are not counted in the results.
      </p>
      <div className="mt-4 grid gap-4 sm:grid-cols-2">
        <div className="space-y-1.5">
          <Label htmlFor="bench-total">Total requests</Label>
          <Input
            id="bench-total"
            type="number"
            min={1}
            step={1}
            value={config.totalRequests}
            disabled={inputsDisabled}
            onChange={(event) =>
              update({ totalRequests: Number(event.target.value) })
            }
          />
        </div>
        <div className="space-y-1.5">
          <Label htmlFor="bench-concurrent">Concurrent clients</Label>
          <Input
            id="bench-concurrent"
            type="number"
            min={1}
            max={MAX_CONCURRENT_CLIENTS}
            step={1}
            value={config.concurrentClients}
            disabled={inputsDisabled}
            onChange={(event) =>
              update({ concurrentClients: Number(event.target.value) })
            }
          />
        </div>
        <div className="space-y-1.5">
          <Label htmlFor="bench-ratio">Read/write ratio (0..1)</Label>
          <Input
            id="bench-ratio"
            type="number"
            step={0.1}
            min={0}
            max={1}
            value={config.readWriteRatio}
            disabled={inputsDisabled}
            onChange={(event) =>
              update({ readWriteRatio: Number(event.target.value) })
            }
          />
          <p className="text-[10px] text-muted-foreground">
            0 = read-only, 1 = write-only; values between mix reads and writes.
          </p>
        </div>
        <div className="space-y-1.5">
          <Label htmlFor="bench-duration">Benchmark duration (ms)</Label>
          <Input
            id="bench-duration"
            type="number"
            min={MIN_BENCHMARK_DURATION_MS}
            step={500}
            value={config.benchmarkDurationMs}
            disabled={inputsDisabled}
            onChange={(event) =>
              update({ benchmarkDurationMs: Number(event.target.value) })
            }
          />
          <p className="text-[10px] text-muted-foreground">
            No new requests start after this limit; in-flight requests finish.
          </p>
        </div>
        <div className="space-y-1.5">
          <Label htmlFor="bench-key-size">Key size (characters)</Label>
          <Input
            id="bench-key-size"
            type="number"
            min={MIN_KEY_SIZE}
            max={MAX_KEY_SIZE}
            step={1}
            value={config.keySize}
            disabled={inputsDisabled}
            onChange={(event) =>
              update({ keySize: Number(event.target.value) })
            }
          />
        </div>
        <div className="space-y-1.5">
          <Label htmlFor="bench-value-size">Value size (characters)</Label>
          <Input
            id="bench-value-size"
            type="number"
            min={1}
            max={MAX_VALUE_SIZE}
            step={1}
            value={config.valueSize}
            disabled={inputsDisabled}
            onChange={(event) =>
              update({ valueSize: Number(event.target.value) })
            }
          />
        </div>
      </div>
      <div className="mt-4 flex flex-wrap gap-2">
        <Button
          type="button"
          onClick={onStart}
          disabled={isRunning || disabled || validationError !== null}
        >
          Start benchmark
        </Button>
        <Button
          type="button"
          variant="outline"
          onClick={onStop}
          disabled={!isRunning || disabled}
        >
          Stop benchmark
        </Button>
        <Button
          type="button"
          variant="outline"
          onClick={onReset}
          disabled={isRunning || disabled}
        >
          Reset benchmark
        </Button>
      </div>
      {validationError !== null && (
        <p role="alert" className="mt-2 text-[11px] leading-relaxed text-danger">
          {validationError}
        </p>
      )}
    </section>
  )
}
