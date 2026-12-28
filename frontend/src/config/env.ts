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
