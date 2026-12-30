export interface BenchmarkConfig {
  /** Planned number of benchmark requests (reads + writes). */
  totalRequests: number
  /** Maximum number of requests in flight at the same time. */
  concurrentClients: number
  /** Fraction of requests that are writes (PUT), 0..1. 0 = read-only, 1 = write-only. */
  readWriteRatio: number
  /** Maximum time window in which new requests are started. */
  benchmarkDurationMs: number
  /** Exact length in characters of every generated benchmark key. */
  keySize: number
  /** Number of characters in each PUT value (and each seeded read value). */
  valueSize: number
}

export const MAX_TOTAL_REQUESTS = 100_000
export const MAX_CONCURRENT_CLIENTS = 32
export const MIN_BENCHMARK_DURATION_MS = 500
export const MAX_BENCHMARK_DURATION_MS = 600_000
/**
 * Keys are `bk_<12-char run id>_<base36 slot>` padded with `x` to keySize.
 * The longest generated base key under MAX_TOTAL_REQUESTS is 20 characters.
 */
export const MIN_KEY_SIZE = 20
export const MAX_KEY_SIZE = 200
export const MAX_VALUE_SIZE = 8192

export const DEFAULT_BENCHMARK_CONFIG: BenchmarkConfig = {
  totalRequests: 20,
  concurrentClients: 4,
  readWriteRatio: 0.5,
  benchmarkDurationMs: 5000,
  keySize: 32,
  valueSize: 128,
}

export type BenchmarkConfigError = string | null

export function validateBenchmarkConfig(
  config: BenchmarkConfig,
): BenchmarkConfigError {
  if (
    !Number.isInteger(config.totalRequests) ||
    config.totalRequests < 1 ||
    config.totalRequests > MAX_TOTAL_REQUESTS
  ) {
    return `Total requests must be an integer between 1 and ${MAX_TOTAL_REQUESTS}.`
  }
  if (
    !Number.isInteger(config.concurrentClients) ||
    config.concurrentClients < 1 ||
    config.concurrentClients > MAX_CONCURRENT_CLIENTS
  ) {
    return `Concurrent clients must be an integer between 1 and ${MAX_CONCURRENT_CLIENTS}.`
  }
  if (
    !Number.isFinite(config.readWriteRatio) ||
    config.readWriteRatio < 0 ||
    config.readWriteRatio > 1
  ) {
    return 'Read/write ratio must be between 0 and 1.'
  }
  if (
    !Number.isInteger(config.benchmarkDurationMs) ||
    config.benchmarkDurationMs < MIN_BENCHMARK_DURATION_MS ||
    config.benchmarkDurationMs > MAX_BENCHMARK_DURATION_MS
  ) {
    return `Benchmark duration must be an integer between ${MIN_BENCHMARK_DURATION_MS} and ${MAX_BENCHMARK_DURATION_MS} ms.`
  }
  if (
    !Number.isInteger(config.keySize) ||
    config.keySize < MIN_KEY_SIZE ||
    config.keySize > MAX_KEY_SIZE
  ) {
    return `Key size must be an integer between ${MIN_KEY_SIZE} and ${MAX_KEY_SIZE} characters.`
  }
  if (
    !Number.isInteger(config.valueSize) ||
    config.valueSize < 1 ||
    config.valueSize > MAX_VALUE_SIZE
  ) {
    return `Value size must be an integer between 1 and ${MAX_VALUE_SIZE} characters.`
  }
  return null
}

/**
 * Exact number of writes in a run. 0 means read-only and totalRequests means
 * write-only; any non-zero ratio below 1 produces at least one write.
 */
export function countWrites(config: BenchmarkConfig): number {
  const total = Math.max(0, Math.trunc(config.totalRequests))
  if (total === 0 || config.readWriteRatio <= 0) {
    return 0
  }
  if (config.readWriteRatio >= 1) {
    return total
  }
  return Math.min(total, Math.max(1, Math.round(total * config.readWriteRatio)))
}
