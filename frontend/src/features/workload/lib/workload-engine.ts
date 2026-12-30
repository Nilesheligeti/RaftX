import type { WorkloadConfig, WorkloadProfileId } from './workload-config'
import type {
  WorkloadProfileDefinition,
  WorkloadRequest,
  WorkloadSetupRequest,
} from './workload-profiles'

export interface WorkloadLogEntry {
  seq: number
  timestampMs: number
  clientId: number
  operation: string
  target: string
  ok: boolean
  status: number | null
  durationMs: number
  message: string
}

export interface ThroughputBucket {
  label: string
  value: number
}

export interface WorkloadProgress {
  completed: number
  total: number
  success: number
  failure: number
  elapsedMs: number
  throughputPerSecond: number
  buckets: ThroughputBucket[]
}

export interface WorkloadRunResult extends WorkloadProgress {
  profileId: WorkloadProfileId
  status: 'completed' | 'stopped'
  startedAt: number
  endedAt: number
}

/** Pause / resume / stop controller for one workload run. */
export class WorkloadControl {
  private paused = false
  private stopped = false
  private readonly waiters = new Set<() => void>()
  private readonly abortController = new AbortController()

  get signal(): AbortSignal {
    return this.abortController.signal
  }

  get isPaused(): boolean {
    return this.paused
  }

  get isStopped(): boolean {
    return this.stopped
  }

  pause(): void {
    if (!this.stopped) {
      this.paused = true
    }
  }

  resume(): void {
    this.paused = false
    for (const resolve of [...this.waiters]) {
      resolve()
    }
    this.waiters.clear()
  }

  stop(): void {
    this.stopped = true
    this.paused = false
    this.resume()
    this.abortController.abort()
  }

  async waitIfPaused(): Promise<void> {
    while (this.paused && !this.stopped) {
      await new Promise<void>((resolve) => {
        this.waiters.add(resolve)
      })
    }
  }
}

const REQUEST_TIMEOUT_MS = 15_000
const PROBE_TIMEOUT_MS = 2_000
const BUCKET_MS = 1_000

async function fetchWithTimeout(
  url: string,
  init: RequestInit,
  timeoutMs: number,
  outerSignal: AbortSignal,
): Promise<Response> {
  const controller = new AbortController()
  let timedOut = false
  const abortFromOuter = () => controller.abort()
  if (outerSignal.aborted) {
    controller.abort()
  } else {
    outerSignal.addEventListener('abort', abortFromOuter, { once: true })
  }
  const timer = setTimeout(() => {
    timedOut = true
    controller.abort()
  }, timeoutMs)
  try {
    return await fetch(url, { ...init, signal: controller.signal })
  } catch (error) {
    if (timedOut) {
      throw new Error('Request timed out')
    }
    throw error
  } finally {
    clearTimeout(timer)
    outerSignal.removeEventListener('abort', abortFromOuter)
  }
}

/**
 * Resolves the current leader by asking the configured nodes' real /status
 * endpoint. The cached choice is dropped when a request fails (for example
 * when the leader node is killed), so later operations move to the new leader.
 */
class NodeResolver {
  private cached: string | null = null
  private inflight: Promise<string | null> | null = null
  private readonly baseUrls: string[]

  constructor(baseUrls: string[]) {
    this.baseUrls = baseUrls
  }

  invalidate(): void {
    this.cached = null
  }

  async resolve(signal: AbortSignal): Promise<string | null> {
    if (this.cached) {
      return this.cached
    }
    if (this.inflight) {
      return this.inflight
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
      this.baseUrls.map(async (baseUrl) => {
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
          const status = (await response.json()) as { role?: string }
          return { baseUrl, role: status.role }
        } catch (error) {
          if (signal.aborted) {
            throw error
          }
          return null
        }
      }),
    )
    if (signal.aborted) {
      throw new DOMException('Aborted', 'AbortError')
    }
    const leader = results.find((item) => item?.role === 'LEADER')
    const reachable = results.find((item) => item !== null)
    const chosen = leader?.baseUrl ?? reachable?.baseUrl ?? null
    this.cached = chosen
    return chosen
  }
}

interface RequestResult {
  ok: boolean
  status: number
  message: string
}

async function sendRequest(
  resolver: NodeResolver,
  request: WorkloadRequest,
  signal: AbortSignal,
): Promise<RequestResult> {
  const baseUrl = await resolver.resolve(signal)
  if (!baseUrl) {
    throw new Error('No reachable node is available')
  }
  const headers: Record<string, string> = { Accept: 'application/json' }
  let body: string | undefined
  if (request.body !== undefined) {
    headers['Content-Type'] = 'application/json'
    body = JSON.stringify(request.body)
  }
  const response = await fetchWithTimeout(
    `${baseUrl}${request.path}`,
    { method: request.method, headers, body },
    REQUEST_TIMEOUT_MS,
    signal,
  )
  const text = await response.text()
  let data: unknown = null
  if (text.length > 0) {
    try {
      data = JSON.parse(text)
    } catch {
      data = null
    }
  }
  if (response.ok) {
    const record = data as { index?: unknown; term?: unknown } | null
    let message = 'OK'
    if (record && typeof record.index === 'number') {
      message =
        typeof record.term === 'number'
          ? `log index ${record.index} (term ${record.term})`
          : `log index ${record.index}`
    }
    return { ok: true, status: response.status, message }
  }
  const errorBody = data as { error?: unknown } | null
  const message =
    errorBody && typeof errorBody.error === 'string'
      ? errorBody.error
      : `HTTP ${response.status}`
  return { ok: false, status: response.status, message }
}

export interface RunWorkloadOptions {
  control: WorkloadControl
  nodeBaseUrls: string[]
  onLog?: (entry: WorkloadLogEntry) => void
  onProgress?: (progress: WorkloadProgress) => void
}

async function runSetupStep(
  resolver: NodeResolver,
  step: WorkloadSetupRequest,
  signal: AbortSignal,
): Promise<void> {
  const result = await sendRequest(resolver, step.request, signal)
  if (!result.ok) {
    throw new Error(result.message)
  }
}

/**
 * Executes a workload profile against the real RaftX HTTP APIs.
 *
 * Every operation is a real HTTP request to a backend workload endpoint;
 * the backend proposes writes through Raft and performs linearizable reads.
 * Success and failure counters only change from real HTTP responses.
 */
export async function runWorkload(
  config: WorkloadConfig,
  profile: WorkloadProfileDefinition,
  options: RunWorkloadOptions,
): Promise<WorkloadRunResult> {
  const { control, nodeBaseUrls, onLog, onProgress } = options
  const startedAt = Date.now()
  const runId = `${startedAt.toString(36)}${Math.random().toString(36).slice(2, 6)}`
  const resolver = new NodeResolver(nodeBaseUrls)
  const setup = profile.createSetup(runId, config.concurrentClients)

  const bucketCounts: number[] = []
  let completed = 0
  let success = 0
  let failure = 0
  let seq = 0

  const buildBuckets = (elapsedMs: number): ThroughputBucket[] => {
    const length = Math.max(1, Math.ceil(elapsedMs / BUCKET_MS), bucketCounts.length)
    const buckets: ThroughputBucket[] = []
    for (let index = 0; index < length; index++) {
      buckets.push({ label: `${index}s`, value: bucketCounts[index] ?? 0 })
    }
    return buckets
  }

  const snapshotProgress = (endedAt: number): WorkloadProgress => {
    const elapsedMs = Math.max(0, endedAt - startedAt)
    const seconds = elapsedMs / 1000
    return {
      completed,
      total: config.operationCount,
      success,
      failure,
      elapsedMs,
      throughputPerSecond: seconds > 0 ? completed / seconds : 0,
      buckets: buildBuckets(elapsedMs),
    }
  }

  const finish = (status: 'completed' | 'stopped'): WorkloadRunResult => {
    const endedAt = Date.now()
    const progress = snapshotProgress(endedAt)
    onProgress?.(progress)
    return {
      ...progress,
      profileId: profile.id,
      status,
      startedAt,
      endedAt,
    }
  }

  onProgress?.(snapshotProgress(Date.now()))

  for (const step of setup.requests) {
    if (control.isStopped) {
      return finish('stopped')
    }
    try {
      await runSetupStep(resolver, step, control.signal)
    } catch (error) {
      if (control.isStopped) {
        return finish('stopped')
      }
      throw new Error(
        `Setup failed (${step.description}): ${
          error instanceof Error ? error.message : 'request failed'
        }`,
      )
    }
  }

  let nextIndex = 0

  const worker = async (clientId: number): Promise<void> => {
    let step = 0
    while (!control.isStopped) {
      await control.waitIfPaused()
      if (control.isStopped) {
        break
      }
      const opIndex = nextIndex
      nextIndex += 1
      if (opIndex >= config.operationCount) {
        break
      }
      const operation = profile.nextOperation({
        runId,
        shared: setup.shared,
        clientId,
        step,
        opIndex,
      })
      step += 1
      const perfStart = typeof performance !== 'undefined' ? performance.now() : Date.now()
      let ok = false
      let status: number | null = null
      let message = ''
      let aborted = false
      try {
        const result = await sendRequest(resolver, operation.request, control.signal)
        ok = result.ok
        status = result.status
        message = result.message
      } catch (error) {
        if (control.isStopped) {
          aborted = true
        } else {
          ok = false
          status = null
          message = error instanceof Error ? error.message : 'Request failed'
          resolver.invalidate()
        }
      }
      if (aborted) {
        break
      }
      const durationMs =
        (typeof performance !== 'undefined' ? performance.now() : Date.now()) - perfStart
      const timestampMs = Date.now()
      completed += 1
      if (ok) {
        success += 1
      } else {
        failure += 1
        if (status === null || status === 503) {
          resolver.invalidate()
        }
      }
      const bucketIndex = Math.max(
        0,
        Math.floor((timestampMs - startedAt) / BUCKET_MS),
      )
      bucketCounts[bucketIndex] = (bucketCounts[bucketIndex] ?? 0) + 1
      seq += 1
      onLog?.({
        seq,
        timestampMs,
        clientId,
        operation: operation.type,
        target: operation.target,
        ok,
        status,
        durationMs,
        message,
      })
    }
  }

  const progressTimer = setInterval(() => {
    onProgress?.(snapshotProgress(Date.now()))
  }, 100)

  try {
    const clients = Math.max(1, config.concurrentClients)
    await Promise.all(
      Array.from({ length: clients }, (_, index) => worker(index + 1)),
    )
  } finally {
    clearInterval(progressTimer)
  }

  const status =
    control.isStopped && completed < config.operationCount ? 'stopped' : 'completed'
  return finish(status)
}
