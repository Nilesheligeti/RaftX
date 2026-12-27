'use client'

import { useEffect } from 'react'
import Link from 'next/link'
import { AlertTriangle, ArrowLeft, RotateCcw } from 'lucide-react'
import { Button } from '@/components/ui/button'

export default function GlobalRouteError({
  error,
  reset,
}: {
  error: Error & { digest?: string }
  reset: () => void
}) {
  useEffect(() => {
    console.error(error)
  }, [error])

  return (
    <div className="mx-auto flex max-w-lg flex-col items-start gap-4 rounded-xl border border-border bg-card p-6 sm:p-8">
      <span className="flex size-10 items-center justify-center rounded-lg border border-danger/25 bg-danger/10 text-danger">
        <AlertTriangle className="size-5" aria-hidden="true" />
      </span>
      <div>
        <h1 className="text-lg font-semibold tracking-tight">
          Something went wrong
        </h1>
        <p className="mt-1 text-sm leading-relaxed text-muted-foreground">
          The console hit an unexpected error while rendering this page. Node
          data is shown only when the API responds correctly.
        </p>
        {error.message && (
          <p className="mt-3 rounded-lg border border-border bg-muted/40 px-3 py-2 font-mono text-xs text-muted-foreground">
            {error.message}
          </p>
        )}
      </div>
      <div className="flex flex-wrap gap-2">
        <Button type="button" onClick={reset}>
          <RotateCcw className="size-3.5" aria-hidden="true" />
          Try again
        </Button>
        <Button asChild variant="outline">
          <Link href="/">
            <ArrowLeft className="size-3.5" aria-hidden="true" />
            Cluster overview
          </Link>
        </Button>
      </div>
    </div>
  )
}
