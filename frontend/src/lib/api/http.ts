import axios from 'axios'
import { KV_TIMEOUT_MS, STATUS_TIMEOUT_MS } from '@/config/env'

export type NodeStatusErrorKind =
  | 'timeout'
  | 'network'
  | 'http'
  | 'cancelled'
  | 'invalid-response'

/** Error raised by the status service when one node cannot be read. */
export class NodeStatusError extends Error {
  readonly kind: NodeStatusErrorKind

  constructor(kind: NodeStatusErrorKind, message: string) {
    super(message)
    this.name = 'NodeStatusError'
    this.kind = kind
  }
}

/**
 * Status requests use a bounded timeout (2.5 s) so a dead node is shown
 * quickly without dropping slow public HTTPS replies. Non-2xx replies throw so
 * the service can map them to a clear error.
 */
export const statusClient = axios.create({
  timeout: STATUS_TIMEOUT_MS,
  headers: { Accept: 'application/json' },
})

/**
 * KV requests accept every HTTP status so 400/404/503 bodies can be shown
 * exactly as returned. Timeouts and network errors still throw.
 * The body is read as text so non-JSON error pages are not lost.
 */
export const kvClient = axios.create({
  timeout: KV_TIMEOUT_MS,
  validateStatus: () => true,
  responseType: 'text',
  headers: { Accept: 'application/json' },
})

export function isAbortOrTimeout(error: unknown): boolean {
  return axios.isAxiosError(error) && (error.code === 'ECONNABORTED' || error.code === 'ETIMEDOUT')
}

export function isCancelled(error: unknown): boolean {
  return axios.isAxiosError(error) && error.code === 'ERR_CANCELED'
}

/** Convert a transport error into a short, user-facing sentence. */
export function describeTransportError(
  error: unknown,
  timeoutMs: number,
): { kind: 'timeout' | 'network' | 'cancelled'; message: string } {
  if (isAbortOrTimeout(error)) {
    return {
      kind: 'timeout',
      message: `No reply within ${timeoutMs} ms`,
    }
  }
  if (isCancelled(error)) {
    return { kind: 'cancelled', message: 'Request was cancelled' }
  }
  return { kind: 'network', message: 'Node is unreachable' }
}
