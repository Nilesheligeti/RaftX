import { KV_TIMEOUT_MS } from '@/config/env'
import type { KvMethod, KvOutcome } from '@/lib/api/kv'
import {
  apiErrorSchema,
  kvValueResponseSchema,
  kvWriteResponseSchema,
} from '@/schemas/kv'

export type KvTone = 'success' | 'warning' | 'danger' | 'info'

export interface KvInterpretation {
  tone: KvTone
  title: string
  detail: string
  /** Leader reported by the backend, when a configured node can be tried. */
  suggestedLeaderId: number | null
  /** True when a write may still commit after a timeout or lost reply. */
  mayCommitLater: boolean
}

export interface KvRequestSummary {
  method: KvMethod
  key: string
  nodeId: number
  consistent: boolean
}

function isWrite(method: KvMethod): boolean {
  return method === 'PUT' || method === 'DELETE'
}

function errorBody(outcome: KvOutcome) {
  const parsed = apiErrorSchema.safeParse(outcome.body)
  return parsed.success ? parsed.data : {}
}

function leaderSuggestion(leaderId: number | undefined): number | null {
  return leaderId !== undefined && leaderId >= 1 ? leaderId : null
}

/** Turn one KV outcome into a truthful, short explanation for the UI. */
export function interpretOutcome(
  request: KvRequestSummary,
  outcome: KvOutcome,
): KvInterpretation {
  const { method, key, nodeId, consistent } = request
  const write = isWrite(method)
  const live = consistent ? 'consistent (linearizable) read' : 'local read'

  if (outcome.transport !== null) {
    if (outcome.transport === 'cancelled') {
      return {
        tone: 'info',
        title: 'Request was cancelled',
        detail: 'The request did not finish. No result is shown for it.',
        suggestedLeaderId: null,
        mayCommitLater: false,
      }
    }
    if (outcome.transport === 'timeout') {
      return write
        ? {
            tone: 'warning',
            title: `No reply within ${KV_TIMEOUT_MS} ms`,
            detail: `The browser stopped waiting for this ${method} request. The entry may still commit on the leader later. Check the key before you retry: a repeated ${method} can add a second log entry.`,
            suggestedLeaderId: null,
            mayCommitLater: true,
          }
        : {
            tone: 'warning',
            title: `No reply within ${KV_TIMEOUT_MS} ms`,
            detail:
              'The browser stopped waiting for this read and got no value. Reads are safe to try again.',
            suggestedLeaderId: null,
            mayCommitLater: false,
          }
    }
    return {
      tone: 'danger',
      title: 'Node is unreachable',
      detail: `The browser could not connect to Node ${nodeId}. Check that the process is running and that the address is correct. No value was returned.`,
      suggestedLeaderId: null,
      mayCommitLater: false,
    }
  }

  const status = outcome.status

  if (status === null) {
    return {
      tone: 'danger',
      title: 'Request failed',
      detail: outcome.message ?? 'The node returned no usable reply.',
      suggestedLeaderId: null,
      mayCommitLater: false,
    }
  }

  if (outcome.ok) {
    if (method === 'PUT') {
      const parsed = kvWriteResponseSchema.safeParse(outcome.body)
      if (!parsed.success) {
        return {
          tone: 'warning',
          title: 'Reply does not match the contract',
          detail:
            'The node replied HTTP 200, but the body is not a write reply with index and term. Check the key with a consistent read before you write again.',
          suggestedLeaderId: null,
          mayCommitLater: false,
        }
      }
      return {
        tone: 'success',
        title: `Saved "${key}"`,
        detail: `The leader committed the write at log index ${parsed.data.index} in term ${parsed.data.term}.`,
        suggestedLeaderId: null,
        mayCommitLater: false,
      }
    }
    if (method === 'DELETE') {
      const parsed = kvWriteResponseSchema.safeParse(outcome.body)
      if (!parsed.success) {
        return {
          tone: 'warning',
          title: 'Reply does not match the contract',
          detail:
            'The node replied HTTP 200, but the body is not a write reply with index and term. Check the key with a consistent read before you try again.',
          suggestedLeaderId: null,
          mayCommitLater: false,
        }
      }
      return {
        tone: 'success',
        title: `Delete committed for "${key}"`,
        detail: `The leader committed the delete at log index ${parsed.data.index} in term ${parsed.data.term}. Deleting a missing key also commits an entry.`,
        suggestedLeaderId: null,
        mayCommitLater: false,
      }
    }
    const parsed = kvValueResponseSchema.safeParse(outcome.body)
    if (!parsed.success) {
      return {
        tone: 'warning',
        title: 'Reply does not match the contract',
        detail:
          'The node replied HTTP 200, but the body is not a key-value reply. No value is shown.',
        suggestedLeaderId: null,
        mayCommitLater: false,
      }
    }
    return {
      tone: 'success',
      title: `Found "${parsed.data.key}"`,
      detail: `The value comes from a ${live} on Node ${nodeId}.`,
      suggestedLeaderId: null,
      mayCommitLater: false,
    }
  }

  const err = errorBody(outcome)

  if (status === 404) {
    return {
      tone: 'info',
      title: `Key "${key}" not found`,
      detail: consistent
        ? 'The key is absent at the confirmed read index. A consistent 404 is authoritative at that point.'
        : "The selected node's local state machine does not hold this key. It may not be copied to this follower yet, or the key may not exist. Try a consistent read.",
      suggestedLeaderId: null,
      mayCommitLater: false,
    }
  }

  if (status === 503) {
    const message = err.error ?? outcome.text ?? 'The node could not handle the request.'
    const leader = leaderSuggestion(err.leaderId)

    if (/write timed out/i.test(message)) {
      return {
        tone: 'warning',
        title: 'Write timed out before commit',
        detail: `The leader did not confirm the commit within its write timeout. The entry for "${key}" may still commit later, for example after a new leader is elected. Do not retry blindly: a repeated ${method} can create a second log entry.`,
        suggestedLeaderId: leader,
        mayCommitLater: true,
      }
    }
    if (/read timed out/i.test(message)) {
      return {
        tone: 'warning',
        title: 'Consistent read timed out',
        detail:
          'No majority confirmed leadership within the server read timeout. No value was returned. A read is safe to try again.',
        suggestedLeaderId: leader,
        mayCommitLater: false,
      }
    }
    if (/could not forward/i.test(message)) {
      return {
        tone: 'danger',
        title: 'Could not forward the request to the leader',
        detail:
          leader === null
            ? `Node ${nodeId} could not reach the leader. ${write ? 'The write was not accepted by a leader.' : 'No value was returned.'}`
            : `Node ${nodeId} could not reach leader Node ${leader}. ${write ? 'The write was not accepted by a leader.' : 'No value was returned.'} Try the same request on Node ${leader} directly.`,
        suggestedLeaderId: leader,
        mayCommitLater: false,
      }
    }
    if (/no leader is known/i.test(message)) {
      return {
        tone: 'warning',
        title: 'No leader is known yet',
        detail: `Node ${nodeId} is not the leader and does not know a leader. An election may be in progress. ${write ? 'The write was not accepted by a leader.' : 'No value was returned.'} Try again when a node reports LEADER.`,
        suggestedLeaderId: null,
        mayCommitLater: false,
      }
    }
    if (/not in node\.peers/i.test(message)) {
      return {
        tone: 'danger',
        title: 'Known leader is not a configured peer',
        detail: `${message}. The cluster configuration and the reported leader disagree.`,
        suggestedLeaderId: leader,
        mayCommitLater: false,
      }
    }
    if (/interrupted/i.test(message)) {
      return {
        tone: 'warning',
        title: 'Request was interrupted',
        detail: `${message}. The request did not complete.`,
        suggestedLeaderId: leader,
        mayCommitLater: false,
      }
    }
    return {
      tone: 'danger',
      title: 'Node could not handle the request (503)',
      detail: message,
      suggestedLeaderId: leader,
      mayCommitLater: false,
    }
  }

  if (status === 400) {
    return {
      tone: 'danger',
      title: 'Request rejected (400)',
      detail:
        err.error ??
        'The node rejected the request body or parameters. Check the key and the value.',
      suggestedLeaderId: null,
      mayCommitLater: false,
    }
  }

  if (status >= 500) {
    return {
      tone: 'danger',
      title: `Node error (HTTP ${status})`,
      detail: err.error ?? 'The node hit an unexpected error.',
      suggestedLeaderId: null,
      mayCommitLater: false,
    }
  }

  return {
    tone: 'danger',
    title: `Unexpected reply (HTTP ${status})`,
    detail: err.error ?? (outcome.text.length > 0 ? outcome.text : 'The node returned an unexpected status.'),
    suggestedLeaderId: null,
    mayCommitLater: false,
  }
}

/** Short text for the result body block. */
export function formatOutcomeBody(outcome: KvOutcome): string {
  if (outcome.status === null) {
    return outcome.message ?? 'No reply'
  }
  if (outcome.body === null) {
    return outcome.text.length > 0 ? outcome.text : '(empty body)'
  }
  if (typeof outcome.body === 'string') {
    return outcome.body
  }
  return JSON.stringify(outcome.body, null, 2)
}
