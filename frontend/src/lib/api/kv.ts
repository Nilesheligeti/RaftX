import { KV_TIMEOUT_MS } from '@/config/env'
import { describeTransportError, kvClient } from './http'

export type KvMethod = 'GET' | 'PUT' | 'DELETE'

/**
 * Result of one KV HTTP request. A 4xx/5xx reply is a completed request
 * with ok=false; a timeout/network failure has status=null.
 */
export interface KvOutcome {
  ok: boolean
  status: number | null
  body: unknown
  text: string
  durationMs: number
  /** Transport failure kind, or null when the server answered. */
  transport: 'timeout' | 'network' | 'cancelled' | null
  /** Short message for transport failures, otherwise null. */
  message: string | null
}

export interface KvRequestOptions {
  /** GET only: add ?consistent=true for a linearizable ReadIndex read. */
  consistent?: boolean
}

function parseJsonText(text: string): unknown {
  if (text.length === 0) {
    return null
  }
  try {
    return JSON.parse(text) as unknown
  } catch {
    return text
  }
}

function elapsedSince(startMs: number): number {
  return Math.max(0, Math.round(performance.now() - startMs))
}

async function requestKv(
  baseUrl: string,
  method: KvMethod,
  key: string,
  options: KvRequestOptions & { value?: string } = {},
): Promise<KvOutcome> {
  const start = performance.now()
  const isWrite = method === 'PUT' || method === 'DELETE'
  try {
    const response = await kvClient.request<string>({
      baseURL: baseUrl,
      url: `/kv/${encodeURIComponent(key)}`,
      method,
      params:
        method === 'GET' && options.consistent === true
          ? { consistent: 'true' }
          : undefined,
      data: method === 'PUT' ? { value: options.value ?? '' } : undefined,
      headers: {
        ...(method === 'PUT' ? { 'Content-Type': 'application/json' } : {}),
        ...(!isWrite ? { 'Cache-Control': 'no-cache' } : {}),
      },
    })

    const text =
      typeof response.data === 'string'
        ? response.data
        : JSON.stringify(response.data ?? '')
    return {
      ok: response.status >= 200 && response.status < 300,
      status: response.status,
      body: parseJsonText(text),
      text,
      durationMs: elapsedSince(start),
      transport: null,
      message: null,
    }
  } catch (error) {
    const transport = describeTransportError(error, KV_TIMEOUT_MS)
    return {
      ok: false,
      status: null,
      body: null,
      text: transport.message,
      durationMs: elapsedSince(start),
      transport: transport.kind,
      message: transport.message,
    }
  }
}

/** GET /kv/{key}, local unless consistent=true. */
export function getKv(
  baseUrl: string,
  key: string,
  consistent = false,
): Promise<KvOutcome> {
  return requestKv(baseUrl, 'GET', key, { consistent })
}

/** PUT /kv/{key} with {"value": "..."}. Never retried automatically. */
export function putKv(
  baseUrl: string,
  key: string,
  value: string,
): Promise<KvOutcome> {
  return requestKv(baseUrl, 'PUT', key, { value })
}

/** DELETE /kv/{key}. Never retried automatically. */
export function deleteKv(baseUrl: string, key: string): Promise<KvOutcome> {
  return requestKv(baseUrl, 'DELETE', key)
}
