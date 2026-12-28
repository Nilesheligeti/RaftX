import type { ReactNode } from 'react'
import { BackendBanner } from './backend-banner'
import { Sidebar } from './sidebar'
import { Topbar } from './topbar'

export function AppShell({ children }: { children: ReactNode }) {
  return (
    <div className="min-h-screen bg-background">
      <a
        href="#main-content"
        className="sr-only z-50 rounded-md bg-primary px-3 py-2 text-sm font-medium text-primary-foreground focus:not-sr-only focus:fixed focus:top-3 focus:left-3"
      >
        Skip to content
      </a>

      <Sidebar />

      <div className="flex min-h-screen flex-col lg:pl-[248px]">
        <Topbar />
        <main
          id="main-content"
          tabIndex={-1}
          className="mx-auto w-full max-w-[1440px] flex-1 px-4 py-6 focus:outline-none sm:px-6 lg:px-8 lg:py-8"
        >
          <BackendBanner />
          {children}
        </main>
        <footer className="mx-auto flex w-full max-w-[1440px] flex-wrap items-center justify-between gap-2 px-4 pb-5 text-[11px] text-muted-foreground/80 sm:px-6 lg:px-8">
          <span>
            RaftX Console · RaftDB engine · data shown only from live node
            replies
          </span>
          <span className="font-mono">REST API · public demo · rate-limited</span>
        </footer>
      </div>
    </div>
  )
}
