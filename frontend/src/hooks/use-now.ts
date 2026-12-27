'use client'

import { useCallback, useSyncExternalStore } from 'react'

/**
 * Ticking clock for heartbeat age. Returns null on the server and updates on
 * every interval tick on the client, so SSR output stays stable.
 */
export function useNow(intervalMs = 1000): number | null {
  const subscribe = useCallback(
    (onStoreChange: () => void) => {
      const timer = window.setInterval(onStoreChange, intervalMs)
      return () => window.clearInterval(timer)
    },
    [intervalMs],
  )

  const getSnapshot = useCallback(
    () => Math.floor(Date.now() / intervalMs) * intervalMs,
    [intervalMs],
  )

  const getServerSnapshot = useCallback(() => null, [])

  return useSyncExternalStore(subscribe, getSnapshot, getServerSnapshot)
}
