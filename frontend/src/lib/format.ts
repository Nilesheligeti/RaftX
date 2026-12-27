import type { NodeStatus } from '@/types/api'

/** Short text for an age in milliseconds, for example "120 ms ago" or "1.4 s ago". */
export function formatAge(ageMs: number): string {
  const safe = Math.max(0, Math.round(ageMs))
  if (safe < 1000) {
    return `${safe} ms ago`
  }
  if (safe < 60_000) {
    return `${(safe / 1000).toFixed(1)} s ago`
  }
  const minutes = Math.floor(safe / 60_000)
  const seconds = Math.floor((safe % 60_000) / 1000)
  return `${minutes} min ${seconds} s ago`
}

/** Short text for an uptime in milliseconds. */
export function formatUptime(ms: number): string {
  const totalSeconds = Math.floor(Math.max(0, ms) / 1000)
  if (totalSeconds < 60) {
    return `${totalSeconds} s`
  }
  const minutes = Math.floor(totalSeconds / 60)
  if (minutes < 60) {
    return `${minutes} min ${totalSeconds % 60} s`
  }
  const hours = Math.floor(minutes / 60)
  if (hours < 24) {
    return `${hours} h ${minutes % 60} min`
  }
  const days = Math.floor(hours / 24)
  return `${days} d ${hours % 24} h`
}

/** Local clock time, for example "19:04:12". */
export function formatClock(timestampMs: number): string {
  return new Date(timestampMs).toLocaleTimeString([], {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  })
}

/** "Node 2", or "None" for the backend sentinel -1. */
export function nodeLabel(id: number): string {
  return id === -1 ? 'None' : `Node ${id}`
}

export function formatCount(value: number): string {
  return value.toLocaleString('en-US')
}

export type HeartbeatLevel = 'fresh' | 'stale' | 'lost' | 'never'

export interface HeartbeatView {
  level: HeartbeatLevel
  label: string
}

/**
 * Heartbeat freshness from the reported lastHeartbeatTime.
 * This assumes the browser clock and node clock are close (local setup).
 */
export function heartbeatView(
  status: NodeStatus,
  now: number | null,
): HeartbeatView {
  if (status.lastHeartbeatTime <= 0) {
    return { level: 'never', label: 'No heartbeat yet' }
  }
  if (now === null) {
    return { level: 'fresh', label: 'Last heartbeat: —' }
  }
  const age = Math.max(0, now - status.lastHeartbeatTime)
  const level: HeartbeatLevel = age < 1000 ? 'fresh' : age < 3000 ? 'stale' : 'lost'
  return { level, label: `Last heartbeat ${formatAge(age)}` }
}

/** True when all reachable nodes answer with the same term. */
export function termsAgree(statuses: NodeStatus[]): boolean {
  if (statuses.length === 0) {
    return true
  }
  const first = statuses[0]?.currentTerm
  return statuses.every((status) => status.currentTerm === first)
}
