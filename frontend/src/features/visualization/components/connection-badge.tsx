import { Loader2, Wifi, WifiOff } from 'lucide-react'
import { Badge } from '@/components/ui/badge'
import { cn } from '@/lib/utils'
import type { ConnectionState } from '../lib/build-graph'

const toneStyles: Record<ConnectionState, string> = {
  connected: 'border-success/25 bg-success/10 text-success',
  connecting: 'border-info/25 bg-info/10 text-info',
  disconnected: 'border-danger/25 bg-danger/[0.07] text-danger',
}

const labels: Record<ConnectionState, string> = {
  connected: 'Connected',
  connecting: 'Connecting',
  disconnected: 'Disconnected',
}

export function ConnectionBadge({
  state,
  className,
}: {
  state: ConnectionState
  className?: string
}) {
  return (
    <Badge
      variant="outline"
      className={cn(
        'shrink-0 gap-1 rounded-full px-2 py-0.5 font-mono text-[9px] font-semibold uppercase tracking-wider',
        toneStyles[state],
        className,
      )}
    >
      {state === 'connected' ? (
        <Wifi className="size-2.5" aria-hidden="true" />
      ) : state === 'connecting' ? (
        <Loader2 className="size-2.5 animate-spin" aria-hidden="true" />
      ) : (
        <WifiOff className="size-2.5" aria-hidden="true" />
      )}
      {labels[state]}
    </Badge>
  )
}
