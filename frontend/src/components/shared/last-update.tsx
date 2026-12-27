import { Activity } from 'lucide-react'
import { formatClock } from '@/lib/format'

/**
 * Page header chip. Shows the clock time of the last status reply, or why
 * there is none yet. No aria-live: the time changes every second.
 */
export function LastUpdateChip({
  lastUpdatedAt,
  pending,
}: {
  lastUpdatedAt: number | null
  pending: boolean
}) {
  const label =
    lastUpdatedAt !== null
      ? `Last update ${formatClock(lastUpdatedAt)}`
      : pending
        ? 'Waiting for first status reply'
        : 'No status reply yet'

  return (
    <div className="flex items-center gap-2 rounded-lg border border-border bg-card px-3 py-2 text-xs text-muted-foreground">
      <Activity className="size-3.5 text-primary" aria-hidden="true" />
      <span>{label}</span>
    </div>
  )
}
