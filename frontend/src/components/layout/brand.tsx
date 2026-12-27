import { Layers } from 'lucide-react'

export function Brand({ compact = false }: { compact?: boolean }) {
  return (
    <div className="flex items-center gap-2.5">
      <span className="flex size-8 shrink-0 items-center justify-center rounded-lg border border-primary/25 bg-primary/10 text-primary">
        <Layers className="size-4" aria-hidden="true" />
      </span>
      <div className="leading-tight">
        <p className="text-sm font-semibold tracking-tight text-foreground">
          RaftX
          {!compact && (
            <span className="ml-2 rounded border border-border px-1.5 py-0.5 align-middle font-mono text-[10px] font-medium uppercase tracking-wider text-muted-foreground">
              Console
            </span>
          )}
        </p>
        {!compact && (
          <p className="mt-0.5 text-[11px] text-muted-foreground">
            RaftDB distributed KV
          </p>
        )}
      </div>
    </div>
  )
}
