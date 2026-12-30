'use client'

export interface ChartDatum {
  label: string
  value: number
  color?: string
}

function formatChartValue(value: number): string {
  if (!Number.isFinite(value)) {
    return '0'
  }
  if (Math.abs(value) >= 100) {
    return value.toFixed(0)
  }
  if (Math.abs(value) >= 10) {
    return value.toFixed(1).replace(/\.0$/, '')
  }
  return value.toFixed(2).replace(/\.?0+$/, '')
}

export function BarChart({ data, unit = '' }: { data: ChartDatum[]; unit?: string }) {
  if (data.length === 0) {
    return (
      <p className="py-2 text-xs text-muted-foreground">
        No measured data available.
      </p>
    )
  }
  const max = Math.max(1, ...data.map((datum) => datum.value))
  return (
    <div className="flex items-end justify-around gap-3 py-2">
      {data.map((datum) => (
        <div
          key={datum.label}
          className="flex w-16 flex-col items-center gap-1"
          title={`${datum.label}: ${formatChartValue(datum.value)}${unit ? ` ${unit.trim()}` : ''}`}
        >
          <div className="flex h-24 w-full items-end justify-center">
            <div
              className={datum.color ?? 'bg-primary'}
              style={{
                height:
                  datum.value > 0
                    ? `${Math.max(2, (datum.value / max) * 100)}%`
                    : '0%',
              }}
            />
          </div>
          <span className="text-[10px] text-muted-foreground">{datum.label}</span>
        </div>
      ))}
    </div>
  )
}

interface ThroughputChartProps {
  samples: { timestampMs: number; ok: boolean }[]
  startedAt: number
  endedAt: number
  bucketMs?: number
}

function bucketSecondsLabel(ms: number): string {
  const seconds = ms / 1000
  if (Number.isInteger(seconds)) {
    return `${seconds}s`
  }
  return `${seconds.toFixed(1)}s`
}

export function ThroughputChart({
  samples,
  startedAt,
  endedAt,
  bucketMs,
}: ThroughputChartProps) {
  if (samples.length === 0 || endedAt <= startedAt) {
    return (
      <p className="py-2 text-xs text-muted-foreground">
        No completed requests yet.
      </p>
    )
  }
  const durationMs = endedAt - startedAt
  // Keep the chart readable (at most ~20 bars) for both short and long runs.
  const effectiveBucketMs =
    bucketMs ??
    Math.max(500, Math.ceil(durationMs / 20 / 500) * 500)
  const bucketCount = Math.max(1, Math.ceil(durationMs / effectiveBucketMs))
  const successes: number[] = Array.from({ length: bucketCount }, () => 0)
  for (const sample of samples) {
    if (!sample.ok) {
      continue
    }
    const bucketIndex = Math.min(
      bucketCount - 1,
      Math.max(
        0,
        Math.floor((sample.timestampMs - startedAt) / effectiveBucketMs),
      ),
    )
    successes[bucketIndex] = (successes[bucketIndex] ?? 0) + 1
  }
  const buckets: ChartDatum[] = successes.map((value, index) => ({
    label: bucketSecondsLabel(index * effectiveBucketMs),
    value,
  }))
  return <BarChart data={buckets} unit="ops" />
}
