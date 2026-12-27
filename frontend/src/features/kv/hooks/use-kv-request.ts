'use client'

import { useMutation, useQueryClient } from '@tanstack/react-query'
import { deleteKv, getKv, putKv, type KvMethod, type KvOutcome } from '@/lib/api/kv'
import { queryKeys } from '@/lib/query/query-keys'

export interface KvOperation {
  method: KvMethod
  baseUrl: string
  key: string
  value: string
  consistent: boolean
}

function runOperation(operation: KvOperation): Promise<KvOutcome> {
  switch (operation.method) {
    case 'GET':
      return getKv(operation.baseUrl, operation.key, operation.consistent)
    case 'PUT':
      return putKv(operation.baseUrl, operation.key, operation.value)
    case 'DELETE':
      return deleteKv(operation.baseUrl, operation.key)
  }
}

/**
 * One KV request at a time. Mutations never retry: the backend has no
 * write deduplication, so a retried write can add a second log entry.
 * A committed write or delete refreshes the status queries.
 */
export function useKvRequest() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: runOperation,
    retry: false,
    onSuccess: (outcome, operation) => {
      if (outcome.ok && (operation.method === 'PUT' || operation.method === 'DELETE')) {
        void queryClient.invalidateQueries({ queryKey: queryKeys.status.all })
      }
    },
  })
}
