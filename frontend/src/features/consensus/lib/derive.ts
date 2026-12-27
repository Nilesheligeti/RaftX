import type { NodeStatus } from '@/types/api'

export interface IndexProgress {
  committed: number
  lastLog: number
  snapshot: number
  /** commitIndex as a percent of lastLogIndex, or null when the log is empty. */
  commitPercent: number | null
  /** snapshotIndex as a percent of commitIndex, or null when nothing is committed. */
  snapshotPercent: number | null
}

function clampPercent(value: number): number {
  return Math.max(0, Math.min(100, value))
}

/**
 * Index ratios for one node. These are index arithmetic only, not rates or
 * timings. They come straight from lastLogIndex, commitIndex and snapshotIndex.
 */
export function indexProgress(status: NodeStatus): IndexProgress {
  const { lastLogIndex: lastLog, commitIndex: committed, snapshotIndex: snapshot } =
    status
  return {
    committed,
    lastLog,
    snapshot,
    commitPercent: lastLog > 0 ? clampPercent((committed / lastLog) * 100) : null,
    snapshotPercent:
      committed > 0 ? clampPercent((snapshot / committed) * 100) : null,
  }
}
