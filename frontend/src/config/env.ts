import type { NodeConfig } from '@/types/api'

export const DEFAULT_NODE_URLS = [
  'http://localhost:8081',
  'http://localhost:8082',
  'http://localhost:8083',
] as const

function normalizeBaseUrl(raw: string): string | null {
  const trimmed = raw.trim()
  if (trimmed.length === 0) {
    return null
  }
  try {
    const url = new URL(trimmed)
    if (url.protocol !== 'http:' && url.protocol !== 'https:') {
      return null
    }
    return url.toString().replace(/\/$/, '')
  } catch {
    return null
  }
}

/**
 * Parse the comma-separated NEXT_PUBLIC_NODE_URLS value.
 * Local development falls back to the default local cluster when the value is
 * empty or invalid. Production builds return no nodes instead of silently
 * pointing browsers at the visitor's own localhost.
 */
export function parseNodeUrls(
  raw: string | undefined,
  allowLocalFallback = true,
): NodeConfig[] {
  const candidates = (raw ?? '')
    .split(',')
    .map(normalizeBaseUrl)
    .filter((value): value is string => value !== null)

  const urls = candidates.length > 0
    ? candidates
    : allowLocalFallback
      ? [...DEFAULT_NODE_URLS]
      : []

  if (raw && raw.trim().length > 0 && candidates.length === 0) {
    console.warn(
      'NEXT_PUBLIC_NODE_URLS has no valid http(s) URL.' +
        (allowLocalFallback ? ' Using the default local nodes.' : ''),
    )
  }

  return urls.map((baseUrl, index) => ({ id: index + 1, baseUrl }))
}

// Direct property access is required so Next.js can inline the value at build time.
export const NODE_CONFIGS: NodeConfig[] = parseNodeUrls(
  process.env.NEXT_PUBLIC_NODE_URLS,
  process.env.NODE_ENV !== 'production',
)

export const STATUS_POLL_MS = 1000
// Long enough for a remote HTTPS node behind a proxy; dead nodes still show a
// clear error while polling continues every second.
export const STATUS_TIMEOUT_MS = 2500
export const KV_TIMEOUT_MS = 8000
export const CONTROL_POLL_MS = 2000
export const CONTROL_STATUS_TIMEOUT_MS = 3000
// A restart can stop a process gracefully and wait up to 60 s for startup on
// free-tier CPUs, plus proxy overhead. Leave generous room above the gateway's
// RAFTX_NODE_START_TIMEOUT_MS.
export const CONTROL_ACTION_TIMEOUT_MS = 75_000

function gatewayOriginFromNodeUrls(nodeUrls: NodeConfig[]): string | null {
  for (const node of nodeUrls) {
    try {
      const url = new URL(node.baseUrl)
      // Deployed nodes use https://<gateway>/nodes/1, /nodes/2, /nodes/3.
      if (/^\/nodes\/[1-3]\/?$/.test(url.pathname)) {
        return url.origin
      }
    } catch {
      // Ignore malformed entries; NODE_CONFIGS already filters valid URLs.
    }
  }
  return null
}

/**
 * Base URL of the gateway control plane. In a gateway deployment the control
 * API lives at the same origin as /nodes/{id}; local development talks to the
 * supervised gateway on port 10000 unless NEXT_PUBLIC_CONTROL_URL overrides it.
 */
export function parseControlUrl(
  raw: string | undefined,
  nodeUrls: NodeConfig[],
  allowLocalFallback = true,
): string | null {
  const trimmed = (raw ?? '').trim()
  if (trimmed.length > 0) {
    const normalized = normalizeBaseUrl(trimmed)
    if (normalized) {
      return normalized
    }
    console.warn('NEXT_PUBLIC_CONTROL_URL is not a valid http(s) URL.')
  }
  const derived = gatewayOriginFromNodeUrls(nodeUrls)
  if (derived) {
    return derived
  }
  return allowLocalFallback ? 'http://localhost:10000' : null
}

export const CONTROL_URL = parseControlUrl(
  process.env.NEXT_PUBLIC_CONTROL_URL,
  NODE_CONFIGS,
  process.env.NODE_ENV !== 'production',
)
