import { formatCount } from '@/lib/format'
import type { RaftEvent, RaftEventDetails, RaftEventType } from '@/types/api'

export type EventCategory =
  | 'lifecycle'
  | 'election'
  | 'vote'
  | 'replication'
  | 'commit'

export type EventTone =
  | 'neutral'
  | 'info'
  | 'success'
  | 'warning'
  | 'danger'

export interface EventPresentation {
  category: EventCategory
  tone: EventTone
  title: string
  detail: string
}

const CATEGORY_BY_TYPE: Record<RaftEventType, EventCategory> = {
  NODE_STARTED: 'lifecycle',
  ELECTION_TIMEOUT: 'election',
  ELECTION_STARTED: 'election',
  VOTE_REQUEST_SENT: 'vote',
  VOTE_REQUEST_RESPONSE: 'vote',
  VOTE_COUNT_UPDATED: 'vote',
  ELECTION_FAILED: 'election',
  LEADER_ELECTED: 'election',
  LEADER_STEPPED_DOWN: 'election',
  APPEND_ENTRIES_SENT: 'replication',
  APPEND_ENTRIES_RECEIVED: 'replication',
  APPEND_ENTRIES_RESPONSE: 'replication',
  LOG_REPLICATION_PROGRESS: 'replication',
  FOLLOWER_LOG_SYNCED: 'replication',
  COMMIT_INDEX_ADVANCED: 'commit',
  SNAPSHOT_SENT: 'replication',
  SNAPSHOT_INSTALLED: 'replication',
}

export function eventCategory(type: RaftEventType): EventCategory {
  return CATEGORY_BY_TYPE[type]
}

function num(details: RaftEventDetails, key: string): number | null {
  const value = details[key]
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}

function text(details: RaftEventDetails, key: string): string | null {
  const value = details[key]
  return typeof value === 'string' ? value : null
}

function flag(details: RaftEventDetails, key: string): boolean {
  return details[key] === true
}

function count(value: number | null): string {
  return value === null ? '?' : formatCount(value)
}

function entriesLabel(eventCount: number | null): string {
  const value = eventCount ?? 0
  return `${count(value)} ${value === 1 ? 'entry' : 'entries'}`
}

function versionLabel(current: number | null, next: number | null): string {
  return `${count(current)} -> ${count(next)}`
}

/**
 * Turn one real event into timeline text. Every number and name in the text
 * comes from the event's own fields; nothing is derived beyond wording.
 */
export function presentEvent(event: RaftEvent): EventPresentation {
  const { details: d, nodeId, term } = event
  const category = eventCategory(event.type)

  switch (event.type) {
    case 'NODE_STARTED':
      return {
        category,
        tone: 'info',
        title: 'Node started',
        detail: `Started as ${text(d, 'role') ?? 'follower'} at term ${count(term)} · log end ${count(num(d, 'lastLogIndex'))} · commit ${count(num(d, 'commitIndex'))} · snapshot ${count(num(d, 'snapshotIndex'))}.`,
      }

    case 'ELECTION_TIMEOUT': {
      const previousRole = text(d, 'previousRole')
      const previousLeaderId = num(d, 'previousLeaderId')
      const votes = num(d, 'votes')
      const quorum = num(d, 'quorum')
      if (previousRole === 'CANDIDATE') {
        return {
          category,
          tone: 'warning',
          title: 'Election timeout',
          detail: `Node ${nodeId} timed out in term ${count(term)} with ${count(votes)}/${count(quorum)} votes; no majority was reached.`,
        }
      }
      return {
        category,
        tone: 'warning',
        title: 'Election timeout',
        detail:
          previousLeaderId !== null && previousLeaderId > 0
            ? `No heartbeat from leader Node ${count(previousLeaderId)} in term ${count(term)}; Node ${nodeId}'s election timer expired.`
            : `Node ${nodeId}'s election timer expired in term ${count(term)} with no known leader.`,
      }
    }

    case 'ELECTION_STARTED':
      return {
        category,
        tone: 'warning',
        title: 'Election started',
        detail: `Node ${count(num(d, 'candidateId'))} became CANDIDATE for term ${count(term)} · quorum ${count(num(d, 'quorum'))} · candidate log end ${count(num(d, 'lastLogIndex'))} (term ${count(num(d, 'lastLogTerm'))}).`,
      }

    case 'VOTE_REQUEST_SENT':
      return {
        category,
        tone: 'info',
        title: 'RequestVote sent',
        detail: `Node ${nodeId} -> Node ${count(num(d, 'peerId'))} for term ${count(term)} · candidate log end ${count(num(d, 'lastLogIndex'))}, last log term ${count(num(d, 'lastLogTerm'))}.`,
      }

    case 'VOTE_REQUEST_RESPONSE': {
      const outcome = text(d, 'outcome')
      const peerId = count(num(d, 'peerId'))
      const responseTerm = num(d, 'responseTerm')
      const termSuffix =
        responseTerm !== null && responseTerm !== term
          ? ` (reply term ${count(responseTerm)})`
          : ''
      if (outcome === 'GRANTED') {
        return {
          category,
          tone: 'success',
          title: 'Vote granted',
          detail: `Node ${peerId} granted its vote to Node ${nodeId} for term ${count(term)}${termSuffix}.`,
        }
      }
      if (outcome === 'REJECTED') {
        return {
          category,
          tone: 'warning',
          title: 'Vote rejected',
          detail: `Node ${peerId} did not grant its vote to Node ${nodeId} for term ${count(term)}${termSuffix}.`,
        }
      }
      if (outcome === 'NO_REPLY') {
        return {
          category,
          tone: 'danger',
          title: 'No vote reply',
          detail: `Node ${peerId} did not answer Node ${nodeId}'s RequestVote for term ${count(term)}.`,
        }
      }
      return {
        category,
        tone: 'neutral',
        title: 'RequestVote reply',
        detail: `Node ${peerId} replied to Node ${nodeId} for term ${count(term)} (${outcome ?? 'unknown outcome'}).`,
      }
    }

    case 'VOTE_COUNT_UPDATED': {
      const candidateId = num(d, 'candidateId')
      const voterId = num(d, 'voterId')
      const votes = num(d, 'votes')
      const quorum = num(d, 'quorum')
      const ownVote = candidateId !== null && voterId === candidateId
      return {
        category,
        tone:
          votes !== null && quorum !== null && votes >= quorum
            ? 'success'
            : 'info',
        title: 'Candidate vote count',
        detail: ownVote
          ? `Node ${count(candidateId)} counted its own vote: ${count(votes)}/${count(quorum)} for term ${count(term)}.`
          : `Node ${count(candidateId)} now has ${count(votes)}/${count(quorum)} votes for term ${count(term)} after Node ${count(voterId)} voted.`,
      }
    }

    case 'ELECTION_FAILED': {
      const reason = text(d, 'reason')
      const votes = num(d, 'votes')
      const quorum = num(d, 'quorum')
      const newTerm = num(d, 'newTerm')
      const peerId = num(d, 'peerId')
      if (reason === 'higher_term') {
        return {
          category,
          tone: 'danger',
          title: 'Election failed',
          detail: `Node ${nodeId} abandoned term ${count(term)} with ${count(votes)}/${count(quorum)} votes after Node ${count(peerId)} reported a higher term${newTerm === null ? '' : ` ${count(newTerm)}`}.`,
        }
      }
      if (reason === 'leader_contact') {
        return {
          category,
          tone: 'danger',
          title: 'Election failed',
          detail: `Node ${nodeId} abandoned term ${count(term)} with ${count(votes)}/${count(quorum)} votes after leader Node ${count(peerId)} established term ${count(newTerm ?? term)}.`,
        }
      }
      if (reason === 'election_timeout') {
        return {
          category,
          tone: 'warning',
          title: 'Election failed',
          detail: `Node ${nodeId} did not reach ${count(quorum)} votes in term ${count(term)} (${count(votes)}/${count(quorum)}); its election timer expired.`,
        }
      }
      return {
        category,
        tone: 'warning',
        title: 'Election failed',
        detail: `Node ${nodeId} ended term ${count(term)} with ${count(votes)}/${count(quorum)} votes (${reason ?? 'unknown reason'}).`,
      }
    }

    case 'LEADER_ELECTED':
      return {
        category,
        tone: 'success',
        title: 'Leader elected',
        detail: `Node ${count(num(d, 'leaderId'))} won term ${count(term)} with ${count(num(d, 'votes'))}/${count(num(d, 'quorum'))} votes · added no-op entry at index ${count(num(d, 'noopIndex'))}.`,
      }

    case 'LEADER_STEPPED_DOWN': {
      const reason = text(d, 'reason')
      const leaderId = count(num(d, 'leaderId'))
      const previousTerm = num(d, 'previousTerm')
      const newTerm = num(d, 'newTerm')
      const peerId = num(d, 'peerId')
      if (reason === 'check_quorum') {
        return {
          category,
          tone: 'danger',
          title: 'Leader lost quorum',
          detail: `Node ${leaderId} stepped down from leader in term ${count(previousTerm)} after losing majority contact.`,
        }
      }
      if (reason === 'higher_term') {
        return {
          category,
          tone: 'danger',
          title: 'Leader stepped down',
          detail: `Node ${leaderId} stepped down after Node ${count(peerId)} reported higher term ${count(newTerm)} (was term ${count(previousTerm)}).`,
        }
      }
      if (reason === 'leader_contact') {
        return {
          category,
          tone: 'danger',
          title: 'Leader stepped down',
          detail: `Node ${leaderId} stepped down in term ${count(newTerm)} after contact from leader Node ${count(peerId)}.`,
        }
      }
      return {
        category,
        tone: 'danger',
        title: 'Leader stepped down',
        detail: `Node ${leaderId} stepped down from term ${count(previousTerm)} to term ${count(newTerm)} (${reason ?? 'unknown reason'}).`,
      }
    }

    case 'APPEND_ENTRIES_SENT': {
      const heartbeat = flag(d, 'heartbeat')
      const peerId = count(num(d, 'peerId'))
      const leaderCommit = count(num(d, 'leaderCommit'))
      if (heartbeat) {
        return {
          category,
          tone: 'info',
          title: 'AppendEntries heartbeat sent',
          detail: `Leader Node ${nodeId} -> Node ${peerId} · term ${count(term)} · heartbeat (prev index ${count(num(d, 'prevLogIndex'))}, term ${count(num(d, 'prevLogTerm'))}) · leader commit ${leaderCommit}.`,
        }
      }
      return {
        category,
        tone: 'info',
        title: 'AppendEntries sent',
        detail: `Leader Node ${nodeId} -> Node ${peerId} · term ${count(term)} · entries ${count(num(d, 'firstEntryIndex'))}-${count(num(d, 'lastEntryIndex'))} (${entriesLabel(num(d, 'entries'))}) · prev index ${count(num(d, 'prevLogIndex'))}, term ${count(num(d, 'prevLogTerm'))} · leader commit ${leaderCommit}.`,
      }
    }

    case 'APPEND_ENTRIES_RECEIVED': {
      const leaderId = count(num(d, 'leaderId'))
      const heartbeat = flag(d, 'heartbeat')
      const entries = entriesLabel(num(d, 'entries'))
      const appended = num(d, 'appendedEntries')
      const success = flag(d, 'success')
      if (success) {
        return {
          category,
          tone: heartbeat ? 'info' : 'success',
          title: heartbeat
            ? 'AppendEntries heartbeat received'
            : 'AppendEntries received',
          detail: `Node ${nodeId} <- leader Node ${leaderId} · term ${count(term)} · ${heartbeat ? 'heartbeat' : entries}${appended !== null && appended > 0 ? ` · appended ${count(appended)}` : ''} · log end ${count(num(d, 'lastLogIndex'))} · commit ${count(num(d, 'commitIndex'))}.`,
        }
      }
      const outcome = text(d, 'outcome')
      if (outcome === 'stale_term') {
        return {
          category,
          tone: 'warning',
          title: 'AppendEntries rejected',
          detail: `Node ${nodeId} rejected leader Node ${leaderId}: request term ${count(num(d, 'requestTerm'))} is below current term ${count(term)}.`,
        }
      }
      if (outcome === 'log_mismatch') {
        return {
          category,
          tone: 'warning',
          title: 'AppendEntries rejected',
          detail: `Node ${nodeId} rejected leader Node ${leaderId} in term ${count(term)}: log mismatch at prev index ${count(num(d, 'prevLogIndex'))} (term ${count(num(d, 'prevLogTerm'))}) · conflict hint ${count(num(d, 'conflictIndex'))}.`,
        }
      }
      return {
        category,
        tone: 'danger',
        title: 'AppendEntries rejected',
        detail: `Node ${nodeId} rejected leader Node ${leaderId} in term ${count(term)} (${outcome ?? 'unknown reason'}) · conflict hint ${count(num(d, 'conflictIndex'))}.`,
      }
    }

    case 'APPEND_ENTRIES_RESPONSE': {
      const outcome = text(d, 'outcome')
      const peerId = count(num(d, 'peerId'))
      const heartbeat = flag(d, 'heartbeat')
      const entries = entriesLabel(num(d, 'entries'))
      const recovered = flag(d, 'recovered')
      if (outcome === 'NO_REPLY') {
        return {
          category,
          tone: 'danger',
          title: 'No AppendEntries reply',
          detail: `Node ${peerId} did not answer leader Node ${nodeId} in term ${count(term)} (${heartbeat ? 'heartbeat' : entries}).`,
        }
      }
      if (outcome === 'ACCEPTED') {
        return {
          category,
          tone: 'success',
          title: 'AppendEntries accepted',
          detail: `Node ${peerId} accepted ${heartbeat ? 'heartbeat' : entries} from leader Node ${nodeId} in term ${count(term)} · match index ${count(num(d, 'matchIndex'))}${recovered ? ' · contact recovered' : ''}.`,
        }
      }
      if (outcome === 'REJECTED') {
        return {
          category,
          tone: 'warning',
          title: 'AppendEntries rejected',
          detail: `Node ${peerId} rejected leader Node ${nodeId} in term ${count(term)} · conflict hint ${count(num(d, 'conflictIndex'))} · next index ${versionLabel(num(d, 'previousNextIndex'), num(d, 'nextIndex'))}.`,
        }
      }
      if (outcome === 'HIGHER_TERM') {
        return {
          category,
          tone: 'danger',
          title: 'Higher term in AppendEntries reply',
          detail: `Node ${peerId} replied with term ${count(num(d, 'responseTerm'))} to leader Node ${nodeId} (request term ${count(term)}); the leader steps down.`,
        }
      }
      return {
        category,
        tone: 'neutral',
        title: 'Stale AppendEntries reply',
        detail: `Node ${peerId} replied with term ${count(num(d, 'responseTerm'))}; request term ${count(term)} is no longer current.`,
      }
    }

    case 'LOG_REPLICATION_PROGRESS': {
      const viaSnapshot = flag(d, 'viaSnapshot')
      return {
        category,
        tone: 'success',
        title: viaSnapshot
          ? 'Replication progress via snapshot'
          : 'Replication progress',
        detail: `Leader Node ${nodeId} · Node ${count(num(d, 'peerId'))} match index ${versionLabel(num(d, 'previousMatchIndex'), num(d, 'matchIndex'))} · lag ${count(num(d, 'lag'))} behind log end ${count(num(d, 'lastLogIndex'))} · term ${count(term)}.`,
      }
    }

    case 'FOLLOWER_LOG_SYNCED':
      return {
        category,
        tone: 'success',
        title: 'Follower log synced',
        detail: `Node ${nodeId} appended ${count(num(d, 'appendedEntries'))} of ${count(num(d, 'entriesReceived'))} entries from leader Node ${count(num(d, 'leaderId'))} in term ${count(term)} · log end ${count(num(d, 'lastLogIndex'))}.`,
      }

    case 'COMMIT_INDEX_ADVANCED': {
      const viaSnapshot = flag(d, 'viaSnapshot')
      const applied = num(d, 'appliedEntries')
      return {
        category,
        tone: 'success',
        title: 'Commit index advanced',
        detail: `Node ${nodeId} (${text(d, 'role') ?? 'unknown role'}) commit index ${versionLabel(num(d, 'previousCommitIndex'), num(d, 'commitIndex'))} in term ${count(term)}${viaSnapshot ? ' via snapshot' : applied !== null ? ` · ${count(applied)} applied` : ''}.`,
      }
    }

    case 'SNAPSHOT_SENT':
      return {
        category,
        tone: 'info',
        title: 'Snapshot sent',
        detail: `Leader Node ${nodeId} -> Node ${count(num(d, 'peerId'))} · snapshot index ${count(num(d, 'snapshotIndex'))} (term ${count(num(d, 'snapshotTerm'))}) · leader term ${count(term)}.`,
      }

    case 'SNAPSHOT_INSTALLED':
      return {
        category,
        tone: 'success',
        title: 'Snapshot installed',
        detail: `Node ${nodeId} installed snapshot index ${count(num(d, 'snapshotIndex'))} (term ${count(num(d, 'snapshotTerm'))}) from leader Node ${count(num(d, 'leaderId'))} · log end ${count(num(d, 'lastLogIndex'))} · commit ${count(num(d, 'commitIndex'))}.`,
      }

    default:
      return {
        category,
        tone: 'neutral',
        title: event.type,
        detail: `Term ${count(term)}.`,
      }
  }
}
