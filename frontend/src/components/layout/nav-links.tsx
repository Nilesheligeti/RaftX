'use client'

import Link from 'next/link'
import { usePathname } from 'next/navigation'
import { NAV_ITEMS } from '@/config/nav'
import { cn } from '@/lib/utils'

export function NavLinks({ onNavigate }: { onNavigate?: () => void }) {
  const pathname = usePathname()

  return (
    <nav aria-label="Main navigation" className="flex flex-col gap-0.5">
      {NAV_ITEMS.map((item) => {
        const active =
          item.href === '/' ? pathname === '/' : pathname.startsWith(item.href)
        const Icon = item.icon
        return (
          <Link
            key={item.href}
            href={item.href}
            onClick={onNavigate}
            aria-current={active ? 'page' : undefined}
            className={cn(
              'group relative flex items-center gap-3 rounded-lg px-3 py-2 text-sm transition-colors focus-visible:ring-2 focus-visible:ring-ring focus-visible:outline-none',
              active
                ? 'font-medium text-foreground'
                : 'text-muted-foreground hover:bg-sidebar-accent/70 hover:text-foreground',
            )}
          >
            {active && (
              <span
                aria-hidden="true"
                className="absolute inset-0 -z-10 rounded-lg border border-border bg-sidebar-accent"
              />
            )}
            <Icon
              className={cn(
                'size-4 shrink-0',
                active ? 'text-primary' : 'text-muted-foreground',
              )}
              aria-hidden="true"
            />
            <span className="min-w-0 flex-1 truncate">{item.label}</span>
          </Link>
        )
      })}
    </nav>
  )
}
