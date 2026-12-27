import Link from 'next/link'
import { ArrowLeft, SearchX } from 'lucide-react'
import { Button } from '@/components/ui/button'

export default function NotFound() {
  return (
    <div className="mx-auto flex max-w-lg flex-col items-start gap-4 rounded-xl border border-border bg-card p-6 sm:p-8">
      <span className="flex size-10 items-center justify-center rounded-lg border border-border bg-muted/40 text-muted-foreground">
        <SearchX className="size-5" aria-hidden="true" />
      </span>
      <div>
        <p className="font-mono text-[11px] uppercase tracking-[0.1em] text-muted-foreground">
          HTTP 404
        </p>
        <h1 className="mt-1 text-lg font-semibold tracking-tight">
          Page not found
        </h1>
        <p className="mt-1 text-sm leading-relaxed text-muted-foreground">
          This route is not part of the console. Only pages backed by real
          backend operations are available.
        </p>
      </div>
      <Button asChild variant="outline">
        <Link href="/">
          <ArrowLeft className="size-3.5" aria-hidden="true" />
          Back to cluster overview
        </Link>
      </Button>
    </div>
  )
}
