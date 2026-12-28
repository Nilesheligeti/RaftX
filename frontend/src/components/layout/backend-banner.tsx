'use client'

import { CloudOff, Loader2, RefreshCw, ServerOff } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { NODE_CONFIGS } from '@/config/env'
import { useClusterStatus } from '@/features/cluster/hooks/use-cluster-status'

/**
 * Global connection notice. It only uses the real status polling results:
 * - no production node URLs configured: show a configuration error;
 * - all configured nodes failed and no node has answered: explain that a free
 *   backend may be waking up and offer an immediate retry.
 */
export function BackendBanner() {
  const { cluster, isFetching, refetch } = useClusterStatus()

  if (NODE_CONFIGS.length === 0) {
    return (
      <div
        role="alert"
        className="mb-6 flex items-start gap-3 rounded-xl border border-danger/25 bg-danger/[0.06] px-4 py-3 text-danger"
      >
        <ServerOff className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
        <div className="min-w-0">
          <p className="text-[13px] font-medium">Backend not configured</p>
          <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
            This production build has no backend node URLs. Set{' '}
            <code className="font-mono text-foreground/80">
              NEXT_PUBLIC_NODE_URLS
            </code>{' '}
            before building the frontend, then redeploy. See DEPLOYMENT.md for the
            three node URLs.
          </p>
        </div>
      </div>
    )
  }

  const allPending = cluster.nodes.every((node) => node.isPending)
  if (allPending || cluster.reachableCount > 0) {
    return null
  }

  return (
    <div
      role="status"
      aria-live="polite"
      className="mb-6 flex flex-wrap items-start justify-between gap-3 rounded-xl border border-warning/25 bg-warning/[0.06] px-4 py-3"
    >
      <div className="flex min-w-0 items-start gap-3">
        <CloudOff
          className="mt-0.5 size-4 shrink-0 text-warning"
          aria-hidden="true"
        />
        <div className="min-w-0">
          <p className="text-[13px] font-medium text-foreground">
            Backend is starting or unreachable
          </p>
          <p className="mt-0.5 text-xs leading-relaxed text-muted-foreground">
            Free hosting can put the backend to sleep. Waking it usually takes
            30–60 seconds, and this console keeps retrying every second. If it
            does not return, check that the backend service is running and that
            the node URLs are correct.
          </p>
        </div>
      </div>
      <Button
        type="button"
        variant="outline"
        size="sm"
        className="shrink-0 gap-1.5"
        onClick={() => void refetch()}
        disabled={isFetching}
      >
        {isFetching ? (
          <Loader2 className="size-3.5 animate-spin" aria-hidden="true" />
        ) : (
          <RefreshCw className="size-3.5" aria-hidden="true" />
        )}
        Retry now
      </Button>
    </div>
  )
}
