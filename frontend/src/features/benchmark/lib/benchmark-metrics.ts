import type { TimelineEvent } from '@/features/visualization/hooks/use-consensus-events'

export interface EventDerivedMetrics {
  /** Leader send -> follower append delays in ms for matched log entries. */
  replicationDelays: number[]
  /** Duration of the most recent leader election, or null when unknown. */
  electionDurationMs: number | null
  /** Newest LEADER_ELECTED event, when present. */
  latestElection: {
    leaderId: number
    term: number
    timestampMs: number
  } | null
}

export interface EventMetricsWindow {
  startMs: number
  endMs: number
}

interface PendingSend {
  term: number
  leaderId: number
  peerId: number
  prevLogIndex: number
  entries: number
  lastEntryIndex: number
  timestampMs: number
  used: boolean
}

function detailNumber(
  details: TimelineEvent['details'],
  key: string,
): number | null {
  const value = details[key]
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}

/**
 * Derive replication and election durations from real event timestamps.
 *
 * Replication delay is only reported when a leader's APPEND_ENTRIES_SENT
 * event (non-heartbeat) can be paired with the follower's FOLLOWER_LOG_SYNCED
 * event for the same term, leader, peer, previous log index and entry count.
 * The follower timestamp must not precede the leader timestamp; negative
 * differences are discarded instead of clamped because they indicate
 * unusable clock timestamps. Client request latency is never used here.
 *
 * Election duration is measured from the nearest preceding election-phase
 * event in the same term to the newest LEADER_ELECTED event.
 */
export function deriveEventMetrics(
  events: TimelineEvent[],
  window?: EventMetricsWindow,
): EventDerivedMetrics {
  const ordered = [...events]
    .filter((event) => {
      if (!window) {
        return true
      }
      return (
        event.timestampMs >= window.startMs && event.timestampMs <= window.endMs
      )
    })
    .sort((a, b) => {
      if (a.timestampMs !== b.timestampMs) {
        return a.timestampMs - b.timestampMs
      }
      return a.nodeId - b.nodeId || a.seq - b.seq
    })

  const sends: PendingSend[] = []
  for (const event of ordered) {
    if (event.type !== 'APPEND_ENTRIES_SENT') {
      continue
    }
    if (event.details.heartbeat === true) {
      continue
    }
    const leaderId = detailNumber(event.details, 'leaderId') ?? event.nodeId
    const peerId = detailNumber(event.details, 'peerId')
    const prevLogIndex = detailNumber(event.details, 'prevLogIndex')
    const entries = detailNumber(event.details, 'entries')
    const lastEntryIndex = detailNumber(event.details, 'lastEntryIndex')
    if (
      peerId === null ||
      prevLogIndex === null ||
      entries === null ||
      entries <= 0 ||
      lastEntryIndex === null
    ) {
      continue
    }
    sends.push({
      term: event.term,
      leaderId,
      peerId,
      prevLogIndex,
      entries,
      lastEntryIndex,
      timestampMs: event.timestampMs,
      used: false,
    })
  }

  const replicationDelays: number[] = []
  for (const event of ordered) {
    if (event.type !== 'FOLLOWER_LOG_SYNCED') {
      continue
    }
    const appendedEntries = detailNumber(event.details, 'appendedEntries')
    if (appendedEntries !== null && appendedEntries <= 0) {
      continue
    }
    const leaderId = detailNumber(event.details, 'leaderId')
    const prevLogIndex = detailNumber(event.details, 'prevLogIndex')
    const entriesReceived = detailNumber(event.details, 'entriesReceived')
    const lastLogIndex = detailNumber(event.details, 'lastLogIndex')
    if (
      leaderId === null ||
      prevLogIndex === null ||
      entriesReceived === null ||
      entriesReceived <= 0 ||
      lastLogIndex === null
    ) {
      continue
    }
    let matched: PendingSend | null = null
    for (let index = sends.length - 1; index >= 0; index--) {
      const send = sends[index]
      if (!send || send.used) {
        continue
      }
      if (
        send.term !== event.term ||
        send.leaderId !== leaderId ||
        send.peerId !== event.nodeId ||
        send.prevLogIndex !== prevLogIndex ||
        send.entries !== entriesReceived ||
        send.lastEntryIndex > lastLogIndex
      ) {
        continue
      }
      if (send.timestampMs > event.timestampMs) {
        // The follower timestamp predates the send (clock skew or lost event):
        // do not fabricate a negative or clamped replication delay.
        continue
      }
      matched = send
      break
    }
    if (!matched) {
      continue
    }
    matched.used = true
    replicationDelays.push(event.timestampMs - matched.timestampMs)
  }

  let latestElection: EventDerivedMetrics['latestElection'] = null
  let electionDurationMs: number | null = null
  for (let index = ordered.length - 1; index >= 0; index--) {
    const elected = ordered[index]
    if (!elected || elected.type !== 'LEADER_ELECTED') {
      continue
    }
    latestElection = {
      leaderId: detailNumber(elected.details, 'leaderId') ?? elected.nodeId,
      term: elected.term,
      timestampMs: elected.timestampMs,
    }
    for (let previous = index - 1; previous >= 0; previous--) {
      const candidate = ordered[previous]
      if (!candidate || candidate.term !== elected.term) {
        continue
      }
      if (
        candidate.type === 'ELECTION_STARTED' ||
        candidate.type === 'ELECTION_TIMEOUT' ||
        candidate.type === 'ELECTION_FAILED' ||
        candidate.type === 'LEADER_ELECTED'
      ) {
        const duration = elected.timestampMs - candidate.timestampMs
        if (duration >= 0) {
          electionDurationMs = duration
        }
        break
      }
    }
    break
  }

  return {
    replicationDelays,
    electionDurationMs,
    latestElection,
  }
}
