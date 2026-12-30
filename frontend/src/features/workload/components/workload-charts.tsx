'use client'

import type { ThroughputBucket } from '../lib/workload-engine'

export function WorkloadThroughputChart({ buckets }: { buckets: ThroughputBucket[] }) {
  const max = Math.max(1, ...buckets.map((bucket) => bucket.value))
  return (
    <div className="overflow-x-auto pb-1">
      <div className="flex h-36 min-w-full items-end gap-1">
        {buckets.map((bucket) => (
          <div
            key={bucket.label}
            className="flex min-w-4 flex-1 flex-col items-center gap-1"
            title={`${bucket.label}: ${bucket.value} completed operations`}
          >
            <span className="h-3 font-mono text-[9px] text-muted-foreground">
              {bucket.value > 0 ? bucket.value : ''}
            </span>
            <div className="flex h-24 w-full items-end justify-center">
              {bucket.value > 0 ? (
                <div
                  className="w-full rounded-t bg-primary"
                  style={{
                    height: `${Math.max(4, (bucket.value / max) * 100)}%`,
                  }}
                />
              ) : (
                <div className="h-[2px] w-full bg-border" />
              )}
            </div>
            <span className="text-[9px] text-muted-foreground">{bucket.label}</span>
          </div>
        ))}
      </div>
    </div>
  )
}
