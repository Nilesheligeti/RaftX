'use client'

import { useQueries } from '@tanstack/react-query'
import { NODE_CONFIGS, STATUS_POLL_MS } from '@/config/env'
import { useNow } from '@/hooks/use-now'
import { fetchNodeStatus } from '@/lib/api/nodes'
import { queryKeys } from '@/lib/query/query-keys'
import type { ClusterNode, ClusterView } from '@/types/cluster'
import { deriveCluster } from '../lib/derive'

export interface ClusterStatusResult {
  cluster: ClusterView
  isFetching: boolean
  /** Current time on the client, or null before mount (avoids hydration mismatch). */
  now: number | null
  refetch: () => Promise<unknown>
}

/**
 * One TanStack Query per configured node. Each node can fail without
 * affecting the others. Status reads are safe to poll every second.
 */
export function useClusterStatus(): ClusterStatusResult {
  const results = useQueries({
    queries: NODE_CONFIGS.map((node) => ({
      queryKey: queryKeys.status.node(node.id),
      queryFn: () => fetchNodeStatus(node.baseUrl),
      refetchInterval: STATUS_POLL_MS,
      retry: false,
      gcTime: 60_000,
    })),
  })

  const nodes: ClusterNode[] = NODE_CONFIGS.map((config, index) => {
    const query = results[index]
    return {
      ...config,
      // TanStack Query keeps the last data after a failed refetch. A failed
      // poll must clear the status so the node counts as unreachable.
      status: query?.isError ? null : (query?.data ?? null),
      error: query?.error instanceof Error ? query.error.message : null,
      isPending: query?.isPending ?? true,
      updatedAt: query?.dataUpdatedAt ?? 0,
    }
  })

  const now = useNow()

  return {
    cluster: deriveCluster(nodes),
    isFetching: results.some((query) => query.isFetching),
    now,
    refetch: () => Promise.all(results.map((query) => query.refetch())),
  }
}
