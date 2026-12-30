'use client'

import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { CONTROL_POLL_MS, CONTROL_URL } from '@/config/env'
import { fetchControlStatus, runControlAction } from '@/lib/api/control'
import { queryKeys } from '@/lib/query/query-keys'
import type {
  ControlActionResult,
  ControlActionRequest,
  ControlStatus,
} from '@/types/api'

export interface NodeControlState {
  configured: boolean
  controlUrl: string | null
  status: ControlStatus | null
  statusError: string | null
  isLoadingStatus: boolean
  isRefreshingStatus: boolean
  isActionPending: boolean
  pendingAction: ControlActionRequest | null
  refetchStatus: () => Promise<unknown>
  runAction: (request: ControlActionRequest) => Promise<ControlActionResult>
}

/**
 * Polls the gateway control plane on the visualization page. Lifecycle
 * actions are never retried because they are not idempotent. A successful
 * action immediately invalidates both control state and node status queries,
 * so node disconnection/reconnection shows up without waiting for the next
 * poll tick.
 */
export function useNodeControl(): NodeControlState {
  const queryClient = useQueryClient()

  const statusQuery = useQuery({
    queryKey: queryKeys.control.status,
    queryFn: () => {
      if (!CONTROL_URL) {
        throw new Error('Node control API is not configured for this build.')
      }
      return fetchControlStatus(CONTROL_URL)
    },
    enabled: CONTROL_URL !== null,
    refetchInterval: CONTROL_POLL_MS,
    retry: false,
    gcTime: 60_000,
  })

  const actionMutation = useMutation({
    mutationFn: (request: ControlActionRequest) => {
      if (!CONTROL_URL) {
        throw new Error('Node control API is not configured for this build.')
      }
      return runControlAction(CONTROL_URL, request)
    },
    retry: false,
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.control.status })
      void queryClient.invalidateQueries({ queryKey: queryKeys.status.all })
    },
  })

  const status = statusQuery.isError ? null : (statusQuery.data ?? null)
  const statusError = statusQuery.isError
    ? statusQuery.error instanceof Error
      ? statusQuery.error.message
      : 'Control API is unreachable.'
    : null

  return {
    configured: CONTROL_URL !== null,
    controlUrl: CONTROL_URL,
    status,
    statusError,
    isLoadingStatus: CONTROL_URL !== null && statusQuery.isPending,
    isRefreshingStatus: statusQuery.isFetching,
    isActionPending: actionMutation.isPending,
    pendingAction: actionMutation.isPending
      ? (actionMutation.variables ?? null)
      : null,
    refetchStatus: () => statusQuery.refetch(),
    runAction: (request) => actionMutation.mutateAsync(request),
  }
}

export function controlErrorMessage(error: unknown): string {
  if (error instanceof Error && error.message.trim().length > 0) {
    return error.message
  }
  return 'The lifecycle operation failed.'
}
