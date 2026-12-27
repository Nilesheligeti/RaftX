'use client'

import { usePathname } from 'next/navigation'
import { useIsFetching, useQueryClient } from '@tanstack/react-query'
import { RefreshCw } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { PAGE_TITLES } from '@/config/nav'
import { queryKeys } from '@/lib/query/query-keys'
import { cn } from '@/lib/utils'
import { MobileNav } from './mobile-nav'
import { ThemeToggle } from '../theme-toggle'

export function Topbar() {
  const pathname = usePathname()
  const queryClient = useQueryClient()
  const fetchingCount = useIsFetching({ queryKey: queryKeys.status.all })
  const isFetching = fetchingCount > 0
  const title = PAGE_TITLES[pathname] ?? 'RaftX'

  const refresh = () => {
    void queryClient.invalidateQueries({ queryKey: queryKeys.status.all })
  }

  return (
    <header className="sticky top-0 z-20 flex h-14 items-center gap-3 border-b border-border bg-background/95 px-4 sm:px-6 lg:px-8">
      <MobileNav />

      <div className="flex min-w-0 items-center gap-2 text-sm">
        <span className="hidden text-muted-foreground sm:inline">RaftX</span>
        <span className="hidden text-muted-foreground/40 sm:inline">/</span>
        <span className="truncate font-medium text-foreground">{title}</span>
      </div>

      <div className="ml-auto flex items-center gap-1.5 sm:gap-2">
        <div
          className="hidden items-center gap-2 rounded-full border border-border bg-card px-2.5 py-1 text-[11px] text-muted-foreground sm:flex"
          aria-live="polite"
        >
          <span
            className={cn(
              'size-1.5 rounded-full',
              isFetching ? 'bg-primary' : 'bg-success',
            )}
            aria-hidden="true"
          />
          <span>{isFetching ? 'Refreshing' : 'Auto-refresh 1 s'}</span>
        </div>

        <Button
          type="button"
          variant="outline"
          size="sm"
          className="h-8 gap-1.5 px-2.5"
          onClick={refresh}
          disabled={isFetching}
          aria-label="Refresh node status"
        >
          <RefreshCw
            className={cn('size-3.5', isFetching && 'animate-spin')}
            aria-hidden="true"
          />
          <span className="hidden sm:inline">Refresh</span>
        </Button>

        <ThemeToggle />
      </div>
    </header>
  )
}
