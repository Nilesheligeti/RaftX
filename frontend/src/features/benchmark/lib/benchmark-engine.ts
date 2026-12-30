import type { BenchmarkConfig } from './benchmark-config'
import { countWrites, validateBenchmarkConfig } from './benchmark-config'

export type BenchmarkMethod = 'GET' | 'PUT'

export type BenchmarkOutcome =
  | 'success'
  | 'http-error'
  | 'timeout'
  | 'network-error'

export interface BenchmarkSample {
  method: BenchmarkMethod
  /** Client-side duration until the response body was read or the request failed. */
  durationMs: number
  ok: boolean
  status: number | null
  outcome: BenchmarkOutcome
  /** Completion wall-clock timestamp in epoch milliseconds (used by charts). */
  timestampMs: number
  /** Server error message or transport failure description, when not successful. */
  error: string | null
}

export interface BenchmarkMetrics {
  /** Planned requests (config.totalRequests). */
  totalRequests: number
  /** Requests that got a definitive outcome: successful + failed. */
  completed: number
  /** Requests started, including those cancelled in flight. */
  attempted: number
  successful: number
  failed: number
  /** In-flight requests aborted because the user stopped the benchmark. */
  cancelled: number
  /** Planned requests that were never started (stop or duration limit). */
  unattempted: number
  timeoutCount: number
  /** Percent of completed requests that succeeded; null when none completed. */
  successRate: number | null
  /** Percent of completed requests that failed; null when none completed. */
  errorRate: number | null
  /** Latency stats over completed requests (successful + failed). */
  averageLatencyMs: number | null
  minLatencyMs: number | null
  maxLatencyMs: number | null
  p50: number | null
  p95: number | null
  p99: number | null
  /** Successful operations per second over the measured run window. */
  successfulThroughputPerSecond: number | null
  /** Completed operations per second over the measured run window. */
  completedThroughputPerSecond: number | null
  readAverageLatencyMs: number | null
  writeAverageLatencyMs: number | null
  readCount: number
  writeCount: number
}

export type BenchmarkRunStatus =
  | 'running'
  | 'completed'
  | 'cancelled'
  | 'duration-exceeded'

export interface BenchmarkResult {
  status: BenchmarkRunStatus
  config: BenchmarkConfig
  /** Node used for the latest request (or the initial target before any request). */
  targetBaseUrl: string | null
  /** Completed request samples (successful and failed; cancelled are counted separately). */
  samples: BenchmarkSample[]
  /** Wall-clock start of the measured benchmark (after key seeding). */
  startedAt: number
  endedAt: number
  metrics: BenchmarkMetrics
  /** Real PUT requests issued before measurement to seed keys for reads. */
  setupRequests: number
}

export interface RunBenchmarkOptions {
  signal?: AbortSignal
  /** All configured node base URLs, used to find the current leader after failures. */
  nodeBaseUrls?: string[]
  /** Per-request timeout in ms. */
  requestTimeoutMs?: number
  /** Called periodically while running and once with the final result. */
  onProgress?: (result: BenchmarkResult) => void
  progressIntervalMs?: number
}

const DEFAULT_REQUEST_TIMEOUT_MS = 10_000
const PROBE_TIMEOUT_MS = 2_000
const PROGRESS_INTERVAL_MS = 100
const SEED_RETRIES = 3
const SEED_RETRY_DELAY_MS = 200
const PROBE_COOLDOWN_MS = 250
const MAX_READ_KEY_POOL = 64

type RequestFailureKind = 'timeout' | 'cancelled' | 'network'

class RequestFailure extends Error {
  readonly kind: RequestFailureKind

  constructor(kind: RequestFailureKind, message: string) {
    super(message)
    this.name = 'RequestFailure'
    this.kind = kind
  }
}

interface HttpResponse {
  ok: boolean
  status: number
  text: string
}

function nowPerf(): number {
  return typeof performance !== 'undefined' ? performance.now() : Date.now()
}

async function fetchWithTimeout(
  url: string,
  init: RequestInit,
  timeoutMs: number,
  outerSignal: AbortSignal,
): Promise<HttpResponse> {
  if (outerSignal.aborted) {
    throw new RequestFailure('cancelled', 'Request was cancelled')
  }
  const controller = new AbortController()
  let timedOut = false
  const onOuterAbort = () => controller.abort()
  outerSignal.addEventListener('abort', onOuterAbort, { once: true })
  const timer = setTimeout(() => {
    timedOut = true
    controller.abort()
  }, timeoutMs)
  try {
    const response = await fetch(url, { ...init, signal: controller.signal })
    const text = await response.text()
    return { ok: response.ok, status: response.status, text }
  } catch (error) {
    if (outerSignal.aborted) {
      throw new RequestFailure('cancelled', 'Request was cancelled')
    }
    if (timedOut) {
      throw new RequestFailure('timeout', `No reply within ${timeoutMs} ms`)
    }
    throw new RequestFailure(
      'network',
      error instanceof Error && error.message.length > 0
        ? error.message
        : 'Node is unreachable',
    )
  } finally {
    clearTimeout(timer)
    outerSignal.removeEventListener('abort', onOuterAbort)
  }
}

function parseErrorMessage(text: string): string | null {
  if (text.length === 0) {
    return null
  }
  try {
    const parsed = JSON.parse(text) as { error?: unknown }
    if (typeof parsed.error === 'string' && parsed.error.length > 0) {
      return parsed.error
    }
  } catch {
    // Not JSON: fall back to the raw text below.
  }
  const trimmed = text.trim()
  return trimmed.length > 0 ? trimmed.slice(0, 240) : null
}

/**
 * Resolves the current leader through the real /status endpoint. The cached
 * leader is invalidated on transport failures and 5xx leader errors, so later
 * requests move to the newly elected leader without retrying in-flight writes.
 */
class LeaderResolver {
  private cached: string | null
  private inflight: Promise<string | null> | null = null
  private nextProbeAt = 0
  private readonly nodeBaseUrls: string[]

  constructor(nodeBaseUrls: string[], initialBaseUrl: string) {
    this.nodeBaseUrls = nodeBaseUrls.length > 0 ? nodeBaseUrls : [initialBaseUrl]
    this.cached = initialBaseUrl
  }

  get current(): string | null {
    return this.cached
  }

  invalidate(): void {
    this.cached = null
    this.inflight = null
    this.nextProbeAt = 0
  }

  async resolve(signal: AbortSignal): Promise<string | null> {
    if (signal.aborted) {
      throw new RequestFailure('cancelled', 'Request was cancelled')
    }
    if (this.cached) {
      return this.cached
    }
    if (this.inflight) {
      return this.inflight
    }
    if (Date.now() < this.nextProbeAt) {
      return null
    }
    const probe = this.discover(signal)
    this.inflight = probe
    try {
      return await probe
    } finally {
      if (this.inflight === probe) {
        this.inflight = null
      }
    }
  }

  private async discover(signal: AbortSignal): Promise<string | null> {
    const results = await Promise.all(
      this.nodeBaseUrls.map(async (baseUrl) => {
        try {
          const response = await fetchWithTimeout(
            `${baseUrl}/status`,
            { method: 'GET', headers: { Accept: 'application/json' } },
            PROBE_TIMEOUT_MS,
            signal,
          )
          if (!response.ok) {
            return null
          }
          const status = JSON.parse(response.text) as { role?: unknown }
          return {
            baseUrl,
            role: typeof status.role === 'string' ? status.role : null,
          }
        } catch (error) {
          if (
            signal.aborted ||
            (error instanceof RequestFailure && error.kind === 'cancelled')
          ) {
            throw error
          }
          return null
        }
      }),
    )
    if (signal.aborted) {
      throw new RequestFailure('cancelled', 'Request was cancelled')
    }
    const leader = results.find((item) => item?.role === 'LEADER')
    const reachable = results.find((item) => item !== null)
    const chosen = leader?.baseUrl ?? reachable?.baseUrl ?? null
    this.cached = chosen
    if (!chosen) {
      this.nextProbeAt = Date.now() + PROBE_COOLDOWN_MS
    }
    return chosen
  }
}

interface BenchmarkTask {
  method: BenchmarkMethod
  key: string
  body?: string
}

interface TaskPlan {
  total: number
  writeCount: number
  readCount: number
  readKeyPoolSize: number
  seedKeys: string[]
}

function createRunId(): string {
  const time = Date.now().toString(36).slice(-8).padStart(8, '0')
  const random = Math.random()
    .toString(36)
    .slice(2)
    .padEnd(4, '0')
    .slice(0, 4)
  return `${time}${random}`
}

function keyForSlot(runId: string, slot: number, keySize: number): string {
  const base = `bk_${runId}_${slot.toString(36)}`
  if (base.length > keySize) {
    throw new Error(
      `Key size ${keySize} is too small for isolated benchmark keys.`,
    )
  }
  return base.padEnd(keySize, 'x')
}

function ceilDiv(numerator: number, denominator: number): number {
  return Math.floor((numerator + denominator - 1) / denominator)
}

/**
 * Exact write count among indices [0, indexExclusive) via a Bresenham-style
 * distribution. Writes and reads are spread across the run instead of being
 * grouped into separate phases.
 */
function writesBefore(
  indexExclusive: number,
  total: number,
  writeCount: number,
): number {
  if (writeCount <= 0) {
    return 0
  }
  if (writeCount >= total) {
    return indexExclusive
  }
  return ceilDiv(indexExclusive * writeCount, total)
}

function createTaskPlan(
  config: BenchmarkConfig,
  runId: string,
): TaskPlan {
  const total = config.totalRequests
  const writeCount = countWrites(config)
  const readCount = total - writeCount
  const readKeyPoolSize =
    readCount > 0
      ? Math.min(
          writeCount > 0 ? writeCount : total,
          MAX_READ_KEY_POOL,
        )
      : 0
  const seedKeys: string[] = []
  for (let slot = 0; slot < readKeyPoolSize; slot++) {
    seedKeys.push(keyForSlot(runId, slot, config.keySize))
  }
  return { total, writeCount, readCount, readKeyPoolSize, seedKeys }
}

function buildTask(
  index: number,
  plan: TaskPlan,
  runId: string,
  config: BenchmarkConfig,
): BenchmarkTask {
  const writesThroughIndex = writesBefore(index + 1, plan.total, plan.writeCount)
  const writesBeforeIndex = writesBefore(index, plan.total, plan.writeCount)
  const isWrite = writesThroughIndex > writesBeforeIndex
  let slot = 0
  if (isWrite) {
    slot = writesThroughIndex - 1
  } else {
    // For a read at index i, writesThroughIndex equals writes among [0, i],
    // so i - writesThroughIndex is its zero-based read ordinal.
    const readOrdinal = index - writesThroughIndex
    slot = readOrdinal % plan.readKeyPoolSize
  }
  const key = keyForSlot(runId, slot, config.keySize)
  if (isWrite) {
    return {
      method: 'PUT',
      key,
      body: JSON.stringify({ value: 'x'.repeat(config.valueSize) }),
    }
  }
  return { method: 'GET', key }
}

function taskUrl(baseUrl: string, task: BenchmarkTask): string {
  const encoded = encodeURIComponent(task.key)
  if (task.method === 'GET') {
    return `${baseUrl}/kv/${encoded}?consistent=true`
  }
  return `${baseUrl}/kv/${encoded}`
}

function taskInit(task: BenchmarkTask): RequestInit {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (task.method === 'PUT') {
    headers['Content-Type'] = 'application/json'
  } else {
    headers['Cache-Control'] = 'no-cache'
  }
  return {
    method: task.method,
    headers,
    body: task.body,
    cache: 'no-store',
  }
}

function failureSample(
  method: BenchmarkMethod,
  outcome: BenchmarkOutcome,
  startedPerf: number,
  status: number | null,
  error: string | null,
): BenchmarkSample {
  return {
    method,
    durationMs: Math.max(0, nowPerf() - startedPerf),
    ok: false,
    status,
    outcome,
    timestampMs: Date.now(),
    error,
  }
}

async function executeTask(
  task: BenchmarkTask,
  resolver: LeaderResolver,
  signal: AbortSignal,
  timeoutMs: number,
): Promise<BenchmarkSample | null> {
  const startedPerf = nowPerf()
  try {
    const baseUrl = await resolver.resolve(signal)
    if (!baseUrl) {
      return failureSample(
        task.method,
        'network-error',
        startedPerf,
        null,
        'No reachable node is available',
      )
    }
    const response = await fetchWithTimeout(
      taskUrl(baseUrl, task),
      taskInit(task),
      timeoutMs,
      signal,
    )
    const durationMs = Math.max(0, nowPerf() - startedPerf)
    if (response.ok) {
      return {
        method: task.method,
        durationMs,
        ok: true,
        status: response.status,
        outcome: 'success',
        timestampMs: Date.now(),
        error: null,
      }
    }
    if (
      response.status === 502 ||
      response.status === 503 ||
      response.status === 504
    ) {
      resolver.invalidate()
    }
    return {
      method: task.method,
      durationMs,
      ok: false,
      status: response.status,
      outcome: 'http-error',
      timestampMs: Date.now(),
      error: parseErrorMessage(response.text) ?? `HTTP ${response.status}`,
    }
  } catch (error) {
    if (error instanceof RequestFailure && error.kind === 'cancelled') {
      return null
    }
    if (error instanceof RequestFailure && error.kind === 'timeout') {
      resolver.invalidate()
      return failureSample(task.method, 'timeout', startedPerf, null, error.message)
    }
    resolver.invalidate()
    return failureSample(
      task.method,
      'network-error',
      startedPerf,
      null,
      error instanceof Error && error.message.length > 0
        ? error.message
        : 'Request failed',
    )
  }
}

function abortableDelay(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise<void>((resolve, reject) => {
    if (signal.aborted) {
      reject(new RequestFailure('cancelled', 'Request was cancelled'))
      return
    }
    function onAbort() {
      clearTimeout(timer)
      reject(new RequestFailure('cancelled', 'Request was cancelled'))
    }
    const timer = setTimeout(() => {
      signal.removeEventListener('abort', onAbort)
      resolve()
    }, ms)
    signal.addEventListener('abort', onAbort, { once: true })
  })
}

async function seedKey(
  key: string,
  value: string,
  resolver: LeaderResolver,
  signal: AbortSignal,
  timeoutMs: number,
): Promise<void> {
  let lastError = 'seed request failed'
  for (let attempt = 0; attempt < SEED_RETRIES; attempt++) {
    if (signal.aborted) {
      throw new RequestFailure('cancelled', 'Request was cancelled')
    }
    try {
      const baseUrl = await resolver.resolve(signal)
      if (!baseUrl) {
        lastError = 'No reachable node is available'
        resolver.invalidate()
      } else {
        const response = await fetchWithTimeout(
          `${baseUrl}/kv/${encodeURIComponent(key)}`,
          {
            method: 'PUT',
            headers: {
              Accept: 'application/json',
              'Content-Type': 'application/json',
            },
            body: JSON.stringify({ value }),
            cache: 'no-store',
          },
          timeoutMs,
          signal,
        )
        if (response.ok) {
          return
        }
        lastError = parseErrorMessage(response.text) ?? `HTTP ${response.status}`
        if (response.status >= 500) {
          resolver.invalidate()
        }
      }
    } catch (error) {
      if (error instanceof RequestFailure && error.kind === 'cancelled') {
        throw error
      }
      lastError =
        error instanceof Error && error.message.length > 0
          ? error.message
          : 'seed request failed'
      resolver.invalidate()
    }
    if (attempt < SEED_RETRIES - 1) {
      await abortableDelay(SEED_RETRY_DELAY_MS, signal)
    }
  }
  throw new Error(
    `Could not seed benchmark keys through the leader: ${lastError}`,
  )
}

/** Nearest-rank percentile over an ascending list; null when empty. */
export function percentileNearestRank(
  sortedValues: readonly number[],
  percentile: number,
): number | null {
  if (sortedValues.length === 0) {
    return null
  }
  const clamped = Math.min(100, Math.max(0, percentile))
  const rank = Math.ceil((clamped / 100) * sortedValues.length)
  const index = Math.min(
    sortedValues.length - 1,
    Math.max(0, rank - 1),
  )
  return sortedValues[index] ?? null
}

function average(values: readonly number[]): number | null {
  if (values.length === 0) {
    return null
  }
  let sum = 0
  for (const value of values) {
    sum += value
  }
  return sum / values.length
}

/**
 * Computes metrics from completed samples plus explicit accounting of
 * cancelled/unattempted requests. Percentiles use the nearest-rank method.
 */
export function computeBenchmarkMetrics(
  samples: readonly BenchmarkSample[],
  plannedRequests: number,
  cancelled: number,
  startedAt: number,
  endedAt: number,
): BenchmarkMetrics {
  const completed = samples.length
  const successful = samples.reduce(
    (count, sample) => count + (sample.ok ? 1 : 0),
    0,
  )
  const failed = completed - successful
  const timeoutCount = samples.reduce(
    (count, sample) => count + (sample.outcome === 'timeout' ? 1 : 0),
    0,
  )
  const normalizedCancelled = Math.max(0, cancelled)
  const attempted = completed + normalizedCancelled
  const unattempted = Math.max(0, plannedRequests - attempted)
  const latencies = samples
    .map((sample) => sample.durationMs)
    .filter((value) => Number.isFinite(value) && value >= 0)
    .sort((a, b) => a - b)
  const readLatencies = samples
    .filter((sample) => sample.method === 'GET')
    .map((sample) => sample.durationMs)
  const writeLatencies = samples
    .filter((sample) => sample.method === 'PUT')
    .map((sample) => sample.durationMs)
  const elapsedSeconds = Math.max(0, endedAt - startedAt) / 1000
  const hasCompleted = completed > 0 && elapsedSeconds > 0
  return {
    totalRequests: plannedRequests,
    completed,
    attempted,
    successful,
    failed,
    cancelled: normalizedCancelled,
    unattempted,
    timeoutCount,
    successRate: completed === 0 ? null : (successful / completed) * 100,
    errorRate: completed === 0 ? null : (failed / completed) * 100,
    averageLatencyMs: average(latencies),
    minLatencyMs: latencies.length === 0 ? null : (latencies[0] ?? null),
    maxLatencyMs:
      latencies.length === 0 ? null : (latencies[latencies.length - 1] ?? null),
    p50: percentileNearestRank(latencies, 50),
    p95: percentileNearestRank(latencies, 95),
    p99: percentileNearestRank(latencies, 99),
    successfulThroughputPerSecond: hasCompleted
      ? successful / elapsedSeconds
      : null,
    completedThroughputPerSecond: hasCompleted
      ? completed / elapsedSeconds
      : null,
    readAverageLatencyMs: average(readLatencies),
    writeAverageLatencyMs: average(writeLatencies),
    readCount: readLatencies.length,
    writeCount: writeLatencies.length,
  }
}

export async function runBenchmark(
  config: BenchmarkConfig,
  baseUrl: string,
  options: RunBenchmarkOptions = {},
): Promise<BenchmarkResult> {
  const configProblem = validateBenchmarkConfig(config)
  if (configProblem !== null) {
    throw new Error(configProblem)
  }
  if (!baseUrl) {
    throw new Error('No reachable node is available to benchmark.')
  }
  const requestTimeoutMs =
    options.requestTimeoutMs !== undefined &&
    Number.isFinite(options.requestTimeoutMs) &&
    options.requestTimeoutMs > 0
      ? options.requestTimeoutMs
      : DEFAULT_REQUEST_TIMEOUT_MS
  const signal = options.signal ?? new AbortController().signal
  const runId = createRunId()
  const snapshotConfig: BenchmarkConfig = { ...config }
  const plan = createTaskPlan(config, runId)
  const nodeBaseUrls =
    options.nodeBaseUrls && options.nodeBaseUrls.length > 0
      ? [...options.nodeBaseUrls]
      : [baseUrl]
  const resolver = new LeaderResolver(nodeBaseUrls, baseUrl)
  const samples: BenchmarkSample[] = []
  let cancelled = 0
  let startedAt = Date.now()

  const snapshot = (
    status: BenchmarkRunStatus,
    endedAt: number,
    setupRequests: number,
  ): BenchmarkResult => ({
    status,
    config: snapshotConfig,
    targetBaseUrl: resolver.current ?? baseUrl,
    samples: samples.slice(),
    startedAt,
    endedAt,
    metrics: computeBenchmarkMetrics(
      samples,
      plan.total,
      cancelled,
      startedAt,
      endedAt,
    ),
    setupRequests,
  })

  if (signal.aborted) {
    startedAt = Date.now()
    return snapshot('cancelled', startedAt, 0)
  }

  // Seed keys for reads before the measured window. Seeding uses real PUTs
  // through the same leader-resolution and consensus path, never direct state.
  for (const key of plan.seedKeys) {
    try {
      await seedKey(
        key,
        'x'.repeat(config.valueSize),
        resolver,
        signal,
        requestTimeoutMs,
      )
    } catch (error) {
      if (error instanceof RequestFailure && error.kind === 'cancelled') {
        startedAt = Date.now()
        const result = snapshot('cancelled', startedAt, 0)
        options.onProgress?.(result)
        return result
      }
      throw error
    }
  }

  startedAt = Date.now()
  const deadline = startedAt + config.benchmarkDurationMs
  let nextIndex = 0

  const emitProgress = (force = false) => {
    if (!options.onProgress) {
      return
    }
    if (!force && signal.aborted) {
      return
    }
    options.onProgress(
      snapshot('running', Date.now(), plan.seedKeys.length),
    )
  }
  emitProgress(true)

  const intervalMs =
    options.progressIntervalMs && options.progressIntervalMs > 0
      ? options.progressIntervalMs
      : PROGRESS_INTERVAL_MS
  const progressTimer = options.onProgress
    ? setInterval(() => emitProgress(), intervalMs)
    : null

  const worker = async (): Promise<void> => {
    while (true) {
      if (signal.aborted || Date.now() >= deadline || nextIndex >= plan.total) {
        return
      }
      const index = nextIndex
      nextIndex += 1
      const task = buildTask(index, plan, runId, config)
      const sample = await executeTask(task, resolver, signal, requestTimeoutMs)
      if (sample === null) {
        cancelled += 1
        if (signal.aborted) {
          return
        }
      } else {
        samples.push(sample)
      }
    }
  }

  try {
    const workerCount = Math.max(
      1,
      Math.min(config.concurrentClients, plan.total),
    )
    await Promise.all(
      Array.from({ length: workerCount }, () => worker()),
    )
  } finally {
    if (progressTimer !== null) {
      clearInterval(progressTimer)
    }
  }

  const unattempted = Math.max(0, plan.total - samples.length - cancelled)
  const status: BenchmarkRunStatus =
    signal.aborted && (cancelled > 0 || unattempted > 0)
      ? 'cancelled'
      : unattempted > 0
        ? 'duration-exceeded'
        : 'completed'
  const finalResult = snapshot(status, Date.now(), plan.seedKeys.length)
  options.onProgress?.(finalResult)
  return finalResult
}
