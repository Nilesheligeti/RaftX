import { NODE_CONFIGS } from '@/config/env'
import { Brand } from './brand'
import { NavLinks } from './nav-links'

export function Sidebar() {
  return (
    <aside className="fixed inset-y-0 left-0 z-30 hidden w-[248px] flex-col border-r border-sidebar-border bg-sidebar lg:flex">
      <div className="flex h-14 items-center border-b border-sidebar-border px-4">
        <Brand />
      </div>

      <div className="flex min-h-0 flex-1 flex-col overflow-y-auto px-3 py-4">
        <p className="px-3 pb-2 text-[11px] font-medium uppercase tracking-[0.08em] text-muted-foreground/70">
          Workspace
        </p>
        <NavLinks />

        <div className="mt-auto space-y-3 pt-6">
          <div className="rounded-lg border border-sidebar-border bg-background/40 p-3">
            <p className="text-[11px] font-medium uppercase tracking-[0.08em] text-muted-foreground/70">
              Cluster
            </p>
            <div className="mt-2 flex items-center justify-between gap-2 text-xs">
              <span className="text-muted-foreground">Configured nodes</span>
              <span className="font-mono tabular-nums text-foreground">
                {NODE_CONFIGS.length}
              </span>
            </div>
            <div className="mt-1.5 flex items-center justify-between gap-2 text-xs">
              <span className="text-muted-foreground">API</span>
              <span className="font-mono text-foreground">REST · HTTP</span>
            </div>
          </div>
          <p className="px-1 pb-1 text-[11px] leading-relaxed text-muted-foreground/70">
            Live data from configured nodes. No sample data.
          </p>
        </div>
      </div>
    </aside>
  )
}
