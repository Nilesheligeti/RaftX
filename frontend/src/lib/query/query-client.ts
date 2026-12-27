import { QueryClient } from '@tanstack/react-query'

/**
 * Queries use retry: false so a down node is shown at once and recovers on
 * the next poll. Mutations never retry automatically: a retried write can
 * create a second log entry because the backend has no deduplication.
 */
export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        retry: false,
        staleTime: 0,
        refetchOnWindowFocus: false,
      },
      mutations: {
        retry: false,
      },
    },
  })
}
