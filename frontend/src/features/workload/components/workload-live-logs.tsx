'use client'

import type { WorkloadLogEntry } from '../lib/workload-engine'

function pad(value: number, size = 2): string {
  return String(value).padStart(size, '0')
}

function formatClock(timestampMs: number): string {
  const date = new Date(timestampMs)
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}.${pad(
    date.getMilliseconds(),
    3,
  )}`
}

export function WorkloadLiveLogs({ logs }: { logs: WorkloadLogEntry[] }) {
  return (
    <section
      aria-label="Live operation logs"
      className="rounded-xl border border-border/80 bg-card p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="text-sm font-semibold">Live operation logs</h2>
        <span className="font-mono text-[11px] text-muted-foreground">
          {logs.length} shown (newest first)
        </span>
      </div>
      {logs.length === 0 ? (
        <p className="mt-3 text-xs text-muted-foreground">
          Start a workload to see live operation results from the cluster.
        </p>
      ) : (
        <div className="mt-3 max-h-96 overflow-auto rounded-lg border border-border/70">
          <table className="w-full min-w-[760px] text-left text-xs">
            <thead className="sticky top-0 bg-card text-muted-foreground">
              <tr>
                <th className="px-3 py-2 font-medium">Time</th>
                <th className="px-3 py-2 font-medium">Client</th>
                <th className="px-3 py-2 font-medium">Operation</th>
                <th className="px-3 py-2 font-medium">Target</th>
                <th className="px-3 py-2 font-medium">Result</th>
                <th className="px-3 py-2 font-medium">Duration</th>
                <th className="px-3 py-2 font-medium">Details</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border/60">
              {logs.map((entry) => (
                <tr key={entry.seq} className="align-top">
                  <td className="whitespace-nowrap px-3 py-1.5 font-mono text-[11px] text-muted-foreground">
                    {formatClock(entry.timestampMs)}
                  </td>
                  <td className="whitespace-nowrap px-3 py-1.5 font-mono">
                    C{entry.clientId}
                  </td>
                  <td className="whitespace-nowrap px-3 py-1.5 font-medium">
                    {entry.operation}
                  </td>
                  <td
                    className="max-w-[200px] truncate px-3 py-1.5 font-mono text-[11px]"
                    title={entry.target}
                  >
                    {entry.target}
                  </td>
                  <td className="whitespace-nowrap px-3 py-1.5">
                    <span
                      className={
                        entry.ok
                          ? 'rounded bg-success/15 px-1.5 py-0.5 font-mono text-[10px] text-success'
                          : 'rounded bg-danger/15 px-1.5 py-0.5 font-mono text-[10px] text-danger'
                      }
                    >
                      {entry.ok ? 'OK' : 'FAIL'}
                      {entry.status !== null ? ` ${entry.status}` : ''}
                    </span>
                  </td>
                  <td className="whitespace-nowrap px-3 py-1.5 font-mono text-[11px] text-muted-foreground">
                    {entry.durationMs.toFixed(1)} ms
                  </td>
                  <td className="px-3 py-1.5 text-[11px] text-muted-foreground">
                    {entry.message}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}
