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
 * Falls back to the default local cluster when the value is empty or invalid.
 */
export function parseNodeUrls(raw: string | undefined): NodeConfig[] {
  const candidates = (raw ?? '')
    .split(',')
    .map(normalizeBaseUrl)
    .filter((value): value is string => value !== null)

  const urls = candidates.length > 0 ? candidates : [...DEFAULT_NODE_URLS]
  if (raw && raw.trim().length > 0 && candidates.length === 0) {
    console.warn(
      'NEXT_PUBLIC_NODE_URLS has no valid http(s) URL. Using the default local nodes.',
    )
  }
  return urls.map((baseUrl, index) => ({ id: index + 1, baseUrl }))
}

// Direct property access is required so Next.js can inline the value at build time.
export const NODE_CONFIGS: NodeConfig[] = parseNodeUrls(
  process.env.NEXT_PUBLIC_NODE_URLS,
)

export const STATUS_POLL_MS = 1000
export const STATUS_TIMEOUT_MS = 900
export const KV_TIMEOUT_MS = 8000
