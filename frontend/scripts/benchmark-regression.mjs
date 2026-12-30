#!/usr/bin/env node
// Regression tests for the benchmark engine, configuration and metrics maths.
// No extra test framework is required: TypeScript sources are transpiled in
// memory with the already-installed typescript package and exercised against
// a local mock of the real RaftX KV/status HTTP contract.
//
// Run from frontend/: npm run test:benchmark

import assert from 'node:assert/strict'
import http from 'node:http'
import Module from 'node:module'
import { readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createRequire } from 'node:module'

const require = createRequire(import.meta.url)
const ts = require('typescript')
const scriptDir = dirname(fileURLToPath(import.meta.url))
const frontendRoot = resolve(scriptDir, '..')
const srcRoot = resolve(frontendRoot, 'src')
const moduleCache = new Map()

function loadTs(filePath) {
  const absolute = resolve(filePath)
  const cached = moduleCache.get(absolute)
  if (cached) {
    return cached.exports
  }
  const source = readFileSync(absolute, 'utf8')
  const { outputText } = ts.transpileModule(source, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2022,
      esModuleInterop: true,
    },
    fileName: absolute,
  })
  const loaded = new Module(absolute)
  loaded.filename = absolute
  loaded.paths = Module._nodeModulePaths(dirname(absolute))
  moduleCache.set(absolute, loaded)
  const originalRequire = loaded.require.bind(loaded)
  loaded.require = (id) => {
    if (id.startsWith('.')) {
      const target = resolve(dirname(absolute), id)
      const tsPath = target.endsWith('.ts') ? target : `${target}.ts`
      if (tsPath.startsWith(srcRoot)) {
        return loadTs(tsPath)
      }
    }
    return originalRequire(id)
  }
  loaded._compile(outputText, absolute)
  return loaded.exports
}

const configLib = loadTs(
  resolve(frontendRoot, 'src/features/benchmark/lib/benchmark-config.ts'),
)
const metricsLib = loadTs(
  resolve(frontendRoot, 'src/features/benchmark/lib/benchmark-metrics.ts'),
)
const engine = loadTs(
  resolve(frontendRoot, 'src/features/benchmark/lib/benchmark-engine.ts'),
)

const tests = []
function test(name, fn) {
  tests.push({ name, fn })
}

function config(overrides = {}) {
  return {
    ...configLib.DEFAULT_BENCHMARK_CONFIG,
    benchmarkDurationMs: 30_000,
    ...overrides,
  }
}

function sleep(ms) {
  return new Promise((resolvePromise) => setTimeout(resolvePromise, ms))
}

async function createMockNode(name) {
  const state = {
    name,
    role: 'LEADER',
    delayMs: 0,
    failStatus: null,
    kv: new Map(),
    requests: [],
    active: 0,
    maxActive: 0,
    onKv: null,
  }
  const server = http.createServer((req, res) => {
    const url = new URL(req.url ?? '/', 'http://127.0.0.1')
    if (req.method === 'GET' && url.pathname === '/status') {
      res.writeHead(200, { 'Content-Type': 'application/json' })
      res.end(JSON.stringify({ nodeId: name, role: state.role }))
      return
    }
    if (!url.pathname.startsWith('/kv/')) {
      res.writeHead(404, { 'Content-Type': 'application/json' })
      res.end(JSON.stringify({ error: 'not found' }))
      return
    }
    const key = decodeURIComponent(url.pathname.slice('/kv/'.length))
    let body = ''
    req.on('data', (chunk) => {
      body += chunk
    })
    req.on('end', () => {
      state.requests.push({
        method: req.method,
        key,
        url: req.url,
        body,
        at: Date.now(),
      })
      state.active += 1
      state.maxActive = Math.max(state.maxActive, state.active)
      let finished = false
      const finish = (status, payload) => {
        if (finished) {
          return
        }
        finished = true
        state.active -= 1
        try {
          res.writeHead(status, { 'Content-Type': 'application/json' })
          res.end(JSON.stringify(payload))
        } catch {
          // Client aborted the request (cancellation/timeout tests).
        }
      }
      const handle = () => {
        if (state.onKv) {
          const override = state.onKv({
            method: req.method,
            key,
            node: name,
            state,
          })
          if (override) {
            finish(override.status, override.body ?? {})
            return
          }
        }
        if (state.failStatus) {
          finish(state.failStatus, { error: `mock failure ${state.failStatus}` })
          return
        }
        if (req.method === 'PUT') {
          let value = null
          try {
            value = JSON.parse(body).value
          } catch {
            value = null
          }
          if (typeof value !== 'string') {
            finish(400, { error: 'PUT needs a JSON body with a value' })
            return
          }
          state.kv.set(key, value)
          finish(200, { index: state.kv.size, term: 1 })
          return
        }
        if (req.method === 'GET') {
          if (state.kv.has(key)) {
            finish(200, { key, value: state.kv.get(key) })
          } else {
            finish(404, { error: 'Key not found', key })
          }
          return
        }
        finish(405, { error: 'method not allowed' })
      }
      if (state.delayMs > 0) {
        setTimeout(handle, state.delayMs)
      } else {
        handle()
      }
    })
  })
  await new Promise((resolvePromise) => server.listen(0, '127.0.0.1', resolvePromise))
  const address = server.address()
  const baseUrl = `http://127.0.0.1:${address.port}`
  return {
    state,
    server,
    baseUrl,
    async close() {
      await new Promise((resolvePromise) => {
        server.close(() => resolvePromise())
        server.closeAllConnections?.()
      })
    },
  }
}

function successSample(method, durationMs) {
  return {
    method,
    durationMs,
    ok: true,
    status: 200,
    outcome: 'success',
    timestampMs: 0,
    error: null,
  }
}

function failureSample(method, durationMs, outcome, status) {
  return {
    method,
    durationMs,
    ok: false,
    status,
    outcome,
    timestampMs: 0,
    error: 'failed',
  }
}

test('config validation, write count and defaults', () => {
  assert.equal(configLib.validateBenchmarkConfig(configLib.DEFAULT_BENCHMARK_CONFIG), null)
  assert.match(configLib.validateBenchmarkConfig(config({ totalRequests: 0 })), /Total requests/)
  assert.match(configLib.validateBenchmarkConfig(config({ totalRequests: 1.5 })), /Total requests/)
  assert.match(configLib.validateBenchmarkConfig(config({ concurrentClients: 33 })), /Concurrent clients/)
  assert.match(configLib.validateBenchmarkConfig(config({ readWriteRatio: 1.1 })), /Read\/write ratio/)
  assert.match(configLib.validateBenchmarkConfig(config({ benchmarkDurationMs: 499 })), /Benchmark duration/)
  assert.match(configLib.validateBenchmarkConfig(config({ keySize: 19 })), /Key size/)
  assert.match(configLib.validateBenchmarkConfig(config({ keySize: 201 })), /Key size/)
  assert.match(configLib.validateBenchmarkConfig(config({ valueSize: 8193 })), /Value size/)
  assert.equal(configLib.countWrites(config({ totalRequests: 20, readWriteRatio: 0 })), 0)
  assert.equal(configLib.countWrites(config({ totalRequests: 20, readWriteRatio: 1 })), 20)
  assert.equal(configLib.countWrites(config({ totalRequests: 100, readWriteRatio: 0.5 })), 50)
  assert.equal(configLib.countWrites(config({ totalRequests: 10, readWriteRatio: 0.01 })), 1)
})

test('percentile and metrics maths with accounting', () => {
  assert.equal(engine.percentileNearestRank([], 50), null)
  assert.equal(engine.percentileNearestRank([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 50), 5)
  assert.equal(engine.percentileNearestRank([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 95), 10)
  assert.equal(engine.percentileNearestRank([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 99), 10)
  assert.equal(engine.percentileNearestRank([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 0), 1)

  const samples = []
  for (let index = 0; index < 10; index++) {
    const method = index % 2 === 0 ? 'GET' : 'PUT'
    const durationMs = (index + 1) * 10
    if (index === 8) {
      samples.push(failureSample(method, durationMs, 'timeout', null))
    } else if (index === 9) {
      samples.push(failureSample(method, durationMs, 'http-error', 503))
    } else {
      samples.push(successSample(method, durationMs))
    }
  }
  const metrics = engine.computeBenchmarkMetrics(samples, 13, 1, 1000, 3000)
  assert.equal(metrics.totalRequests, 13)
  assert.equal(metrics.completed, 10)
  assert.equal(metrics.attempted, 11)
  assert.equal(metrics.successful, 8)
  assert.equal(metrics.failed, 2)
  assert.equal(metrics.cancelled, 1)
  assert.equal(metrics.unattempted, 2)
  assert.equal(metrics.timeoutCount, 1)
  assert.equal(metrics.successRate, 80)
  assert.equal(metrics.errorRate, 20)
  assert.equal(metrics.averageLatencyMs, 55)
  assert.equal(metrics.minLatencyMs, 10)
  assert.equal(metrics.maxLatencyMs, 100)
  assert.equal(metrics.p50, 50)
  assert.equal(metrics.p95, 100)
  assert.equal(metrics.p99, 100)
  assert.equal(metrics.successfulThroughputPerSecond, 4)
  assert.equal(metrics.completedThroughputPerSecond, 5)
  assert.equal(metrics.readCount, 5)
  assert.equal(metrics.writeCount, 5)
  assert.equal(metrics.readAverageLatencyMs, 50)
  assert.equal(metrics.writeAverageLatencyMs, 60)
  assert.equal(
    metrics.successful + metrics.failed + metrics.cancelled + metrics.unattempted,
    metrics.totalRequests,
  )

  const empty = engine.computeBenchmarkMetrics([], 5, 0, 100, 200)
  assert.equal(empty.completed, 0)
  assert.equal(empty.unattempted, 5)
  assert.equal(empty.successRate, null)
  assert.equal(empty.errorRate, null)
  assert.equal(empty.averageLatencyMs, null)
  assert.equal(empty.minLatencyMs, null)
  assert.equal(empty.maxLatencyMs, null)
  assert.equal(empty.p50, null)
  assert.equal(empty.p95, null)
  assert.equal(empty.p99, null)
  assert.equal(empty.successfulThroughputPerSecond, null)
})

test('write-only workload: real PUTs, key/value sizes, concurrency bounded', async () => {
  const node = await createMockNode('write-only')
  node.state.delayMs = 10
  try {
    const progress = []
    const result = await engine.runBenchmark(
      config({
        totalRequests: 20,
        concurrentClients: 4,
        readWriteRatio: 1,
        keySize: 40,
        valueSize: 10,
      }),
      node.baseUrl,
      { onProgress: (snapshot) => progress.push(snapshot) },
    )
    assert.equal(result.status, 'completed')
    assert.equal(result.setupRequests, 0)
    assert.equal(result.metrics.totalRequests, 20)
    assert.equal(result.metrics.completed, 20)
    assert.equal(result.metrics.successful, 20)
    assert.equal(result.metrics.failed, 0)
    assert.equal(result.metrics.cancelled, 0)
    assert.equal(result.metrics.unattempted, 0)
    assert.equal(result.metrics.writeCount, 20)
    assert.equal(result.metrics.readCount, 0)
    assert.ok(result.samples.every((sample) => sample.method === 'PUT' && sample.ok))
    assert.equal(node.state.requests.length, 20)
    const keys = node.state.requests.map((request) => request.key)
    assert.equal(new Set(keys).size, 20)
    assert.ok(keys.every((key) => key.length === 40 && key.startsWith('bk_')))
    assert.ok(
      node.state.requests.every(
        (request) => JSON.parse(request.body).value.length === 10,
      ),
    )
    assert.ok(node.state.maxActive > 1 && node.state.maxActive <= 4)
    assert.ok(progress.some((item) => item.status === 'running'))
    assert.equal(progress[progress.length - 1].status, 'completed')
    assert.equal(progress[progress.length - 1].metrics.completed, 20)
  } finally {
    await node.close()
  }
})

test('read-only workload: seeds keys, then only GET ?consistent=true', async () => {
  const node = await createMockNode('read-only')
  node.state.delayMs = 1
  try {
    const result = await engine.runBenchmark(
      config({
        totalRequests: 20,
        concurrentClients: 3,
        readWriteRatio: 0,
        keySize: 32,
        valueSize: 24,
      }),
      node.baseUrl,
    )
    assert.equal(result.status, 'completed')
    assert.equal(result.setupRequests, 20)
    assert.equal(result.metrics.readCount, 20)
    assert.equal(result.metrics.writeCount, 0)
    assert.equal(result.metrics.successful, 20)
    assert.equal(result.metrics.failed, 0)
    assert.ok(result.samples.every((sample) => sample.method === 'GET' && sample.ok))
    const puts = node.state.requests.filter((request) => request.method === 'PUT')
    const gets = node.state.requests.filter((request) => request.method === 'GET')
    assert.equal(puts.length, 20)
    assert.equal(gets.length, 20)
    assert.ok(
      gets.every(
        (request) =>
          request.url.includes('consistent=true') &&
          node.state.kv.has(request.key),
      ),
    )
    const seededKeys = new Set(puts.map((request) => request.key))
    assert.ok(gets.every((request) => seededKeys.has(request.key)))
    assert.ok(
      [...seededKeys].every((key) => key.length === 32 && key.startsWith('bk_')),
    )
    assert.ok(
      puts.every((request) => JSON.parse(request.body).value.length === 24),
    )
  } finally {
    await node.close()
  }
})

test('mixed workload: exact read/write split and key seeding', async () => {
  const node = await createMockNode('mixed')
  node.state.delayMs = 1
  try {
    const progress = []
    const result = await engine.runBenchmark(
      config({
        totalRequests: 100,
        concurrentClients: 8,
        readWriteRatio: 0.5,
        keySize: 36,
        valueSize: 16,
      }),
      node.baseUrl,
      {
        onProgress: (snapshot) => progress.push(snapshot),
        progressIntervalMs: 5,
      },
    )
    assert.equal(result.status, 'completed')
    assert.equal(result.setupRequests, 50)
    assert.equal(result.metrics.totalRequests, 100)
    assert.equal(result.metrics.completed, 100)
    assert.equal(result.metrics.successful, 100)
    assert.equal(result.metrics.failed, 0)
    assert.equal(result.metrics.readCount, 50)
    assert.equal(result.metrics.writeCount, 50)
    const puts = node.state.requests.filter((request) => request.method === 'PUT')
    const gets = node.state.requests.filter((request) => request.method === 'GET')
    assert.equal(puts.length, 100)
    assert.equal(gets.length, 50)
    assert.ok(result.samples.every((sample) => sample.ok))
    assert.ok(
      result.samples.every((sample) => sample.durationMs >= 0),
    )
    assert.ok(progress.some((item) => item.status === 'running'))
    assert.ok(progress.length >= 2)
    assert.equal(progress[progress.length - 1].metrics.completed, 100)
  } finally {
    await node.close()
  }
})

test('1000-request workload completes with exact accounting and live updates', async () => {
  const node = await createMockNode('1000')
  node.state.delayMs = 1
  try {
    const progress = []
    const result = await engine.runBenchmark(
      config({
        totalRequests: 1000,
        concurrentClients: 16,
        readWriteRatio: 0.5,
        keySize: 32,
        valueSize: 32,
        benchmarkDurationMs: 60_000,
      }),
      node.baseUrl,
      {
        onProgress: (snapshot) => progress.push(snapshot),
        progressIntervalMs: 10,
      },
    )
    assert.equal(result.status, 'completed')
    assert.equal(result.metrics.totalRequests, 1000)
    assert.equal(result.metrics.completed, 1000)
    assert.equal(result.metrics.successful, 1000)
    assert.equal(result.metrics.failed, 0)
    assert.equal(result.metrics.readCount, 500)
    assert.equal(result.metrics.writeCount, 500)
    assert.equal(result.setupRequests, 64)
    assert.equal(
      result.metrics.successful + result.metrics.failed + result.metrics.cancelled + result.metrics.unattempted,
      1000,
    )
    assert.ok(
      result.samples.every(
        (sample) =>
          sample.durationMs >= 0 && sample.timestampMs >= result.startedAt,
      ),
    )
    assert.ok(
      progress.some(
        (item) =>
          item.status === 'running' &&
          item.metrics.completed > 0 &&
          item.metrics.completed < 1000,
      ),
    )
  } finally {
    await node.close()
  }
})

test('request timeout is enforced and counted', async () => {
  const node = await createMockNode('timeout')
  node.state.delayMs = 250
  try {
    const result = await engine.runBenchmark(
      config({
        totalRequests: 4,
        concurrentClients: 2,
        readWriteRatio: 1,
        benchmarkDurationMs: 10_000,
      }),
      node.baseUrl,
      { requestTimeoutMs: 70 },
    )
    assert.equal(result.status, 'completed')
    assert.equal(result.metrics.completed, 4)
    assert.equal(result.metrics.successful, 0)
    assert.equal(result.metrics.failed, 4)
    assert.equal(result.metrics.timeoutCount, 4)
    assert.equal(result.metrics.successRate, 0)
    assert.equal(result.metrics.errorRate, 100)
    assert.ok(
      result.samples.every(
        (sample) =>
          sample.outcome === 'timeout' &&
          sample.status === null &&
          sample.durationMs >= 60,
      ),
    )
  } finally {
    await node.close()
  }
})

test('backend HTTP errors are recorded as failures with status', async () => {
  const node = await createMockNode('backend-error')
  node.state.failStatus = 503
  try {
    const result = await engine.runBenchmark(
      config({
        totalRequests: 5,
        concurrentClients: 1,
        readWriteRatio: 1,
      }),
      node.baseUrl,
    )
    assert.equal(result.status, 'completed')
    assert.equal(result.metrics.completed, 5)
    assert.equal(result.metrics.successful, 0)
    assert.equal(result.metrics.failed, 5)
    assert.equal(result.metrics.timeoutCount, 0)
    assert.equal(result.metrics.errorRate, 100)
    assert.ok(
      result.samples.every(
        (sample) =>
          sample.outcome === 'http-error' &&
          sample.status === 503 &&
          sample.error === 'mock failure 503',
      ),
    )
  } finally {
    await node.close()
  }
})

test('failed key seeding rejects with a clear error', async () => {
  const node = await createMockNode('seed-failure')
  node.state.failStatus = 503
  try {
    await assert.rejects(
      engine.runBenchmark(
        config({
          totalRequests: 10,
          concurrentClients: 2,
          readWriteRatio: 0,
        }),
        node.baseUrl,
      ),
      /Could not seed benchmark keys through the leader/,
    )
    assert.equal(node.state.requests.length, 3)
  } finally {
    await node.close()
  }
})

test('stop cancels in-flight requests, accounts leftovers, and allows a rerun', async () => {
  const node = await createMockNode('cancel')
  node.state.delayMs = 150
  const controller = new AbortController()
  try {
    const result = await engine.runBenchmark(
      config({
        totalRequests: 20,
        concurrentClients: 2,
        readWriteRatio: 1,
      }),
      node.baseUrl,
      {
        signal: controller.signal,
        progressIntervalMs: 20,
        onProgress: (snapshot) => {
          if (
            snapshot.status === 'running' &&
            snapshot.metrics.completed >= 2 &&
            !controller.signal.aborted
          ) {
            controller.abort()
          }
        },
      },
    )
    assert.equal(result.status, 'cancelled')
    assert.ok(result.metrics.completed >= 2)
    assert.ok(result.metrics.cancelled >= 1)
    assert.ok(result.metrics.unattempted >= 1)
    assert.equal(
      result.metrics.successful +
        result.metrics.failed +
        result.metrics.cancelled +
        result.metrics.unattempted,
      20,
    )
    assert.equal(
      result.metrics.attempted,
      result.metrics.completed + result.metrics.cancelled,
    )
    assert.equal(result.metrics.unattempted, 20 - result.metrics.attempted)

    node.state.delayMs = 1
    const rerun = await engine.runBenchmark(
      config({ totalRequests: 4, concurrentClients: 2, readWriteRatio: 1 }),
      node.baseUrl,
    )
    assert.equal(rerun.status, 'completed')
    assert.equal(rerun.metrics.successful, 4)
  } finally {
    await node.close()
  }
})

test('duration limit stops dispatching new requests and reports unattempted', async () => {
  const node = await createMockNode('duration')
  node.state.delayMs = 40
  try {
    const result = await engine.runBenchmark(
      config({
        totalRequests: 100,
        concurrentClients: 1,
        readWriteRatio: 1,
        benchmarkDurationMs: 500,
      }),
      node.baseUrl,
    )
    assert.equal(result.status, 'duration-exceeded')
    assert.ok(result.metrics.completed >= 1)
    assert.ok(result.metrics.completed < 100)
    assert.equal(result.metrics.cancelled, 0)
    assert.equal(result.metrics.unattempted, 100 - result.metrics.completed)
    assert.equal(
      result.metrics.successful +
        result.metrics.failed +
        result.metrics.cancelled +
        result.metrics.unattempted,
      100,
    )
    assert.ok(result.endedAt - result.startedAt >= 500)
  } finally {
    await node.close()
  }
})

test('leader failure invalidates cache, failed write is not retried, new leader recovers', async () => {
  const leaderA = await createMockNode('A')
  const leaderB = await createMockNode('B')
  leaderA.state.role = 'LEADER'
  leaderB.state.role = 'FOLLOWER'
  let successesOnA = 0
  leaderA.state.onKv = () => {
    if (successesOnA >= 5) {
      leaderA.state.role = 'FOLLOWER'
      leaderB.state.role = 'LEADER'
      return { status: 503, body: { error: 'not the leader' } }
    }
    successesOnA += 1
    return null
  }
  try {
    const result = await engine.runBenchmark(
      config({
        totalRequests: 20,
        concurrentClients: 1,
        readWriteRatio: 1,
        keySize: 32,
      }),
      leaderA.baseUrl,
      { nodeBaseUrls: [leaderA.baseUrl, leaderB.baseUrl] },
    )
    assert.equal(result.status, 'completed')
    assert.equal(result.metrics.completed, 20)
    assert.equal(result.metrics.successful, 19)
    assert.equal(result.metrics.failed, 1)
    assert.equal(leaderA.state.requests.length, 6)
    assert.equal(leaderB.state.requests.length, 14)
    assert.equal(leaderB.state.kv.size, 14)
    assert.equal(result.samples.filter((sample) => sample.ok).length, 19)
    assert.equal(result.targetBaseUrl, leaderB.baseUrl)
  } finally {
    await leaderA.close()
    await leaderB.close()
  }
})

test('replication delay uses matched leader-send/follower-sync events only', () => {
  const event = (overrides) => ({
    seq: 1,
    timestampMs: 0,
    nodeId: 1,
    type: 'LEADER_ELECTED',
    term: 1,
    details: {},
    bootId: 'b',
    key: 'k',
    ...overrides,
  })
  const events = [
    event({
      seq: 1,
      nodeId: 1,
      type: 'APPEND_ENTRIES_SENT',
      term: 3,
      timestampMs: 1000,
      details: {
        leaderId: 1,
        peerId: 2,
        heartbeat: false,
        entries: 2,
        prevLogIndex: 5,
        lastEntryIndex: 7,
      },
    }),
    event({
      seq: 2,
      nodeId: 1,
      type: 'APPEND_ENTRIES_SENT',
      term: 3,
      timestampMs: 1001,
      details: {
        leaderId: 1,
        peerId: 3,
        heartbeat: true,
        entries: 0,
        prevLogIndex: 7,
      },
    }),
    event({
      seq: 1,
      nodeId: 2,
      type: 'FOLLOWER_LOG_SYNCED',
      term: 3,
      timestampMs: 1040,
      details: {
        leaderId: 1,
        appendedEntries: 2,
        entriesReceived: 2,
        prevLogIndex: 5,
        lastLogIndex: 7,
      },
    }),
    event({
      seq: 2,
      nodeId: 3,
      type: 'FOLLOWER_LOG_SYNCED',
      term: 3,
      timestampMs: 1035,
      details: {
        leaderId: 1,
        appendedEntries: 1,
        entriesReceived: 1,
        prevLogIndex: 5,
        lastLogIndex: 6,
      },
    }),
    event({
      seq: 3,
      nodeId: 2,
      type: 'FOLLOWER_LOG_SYNCED',
      term: 3,
      timestampMs: 990,
      details: {
        leaderId: 1,
        appendedEntries: 2,
        entriesReceived: 2,
        prevLogIndex: 5,
        lastLogIndex: 7,
      },
    }),
    event({
      seq: 1,
      nodeId: 2,
      type: 'ELECTION_STARTED',
      term: 4,
      timestampMs: 5000,
    }),
    event({
      seq: 2,
      nodeId: 1,
      type: 'LEADER_ELECTED',
      term: 4,
      timestampMs: 5120,
      details: { leaderId: 1 },
    }),
  ]
  const metrics = metricsLib.deriveEventMetrics(events)
  assert.deepEqual(metrics.replicationDelays, [40])
  assert.equal(metrics.electionDurationMs, 120)
  assert.deepEqual(metrics.latestElection, {
    leaderId: 1,
    term: 4,
    timestampMs: 5120,
  })
  const outsideWindow = metricsLib.deriveEventMetrics(events, {
    startMs: 2000,
    endMs: 6000,
  })
  assert.deepEqual(outsideWindow.replicationDelays, [])
  assert.equal(outsideWindow.electionDurationMs, 120)
})

async function main() {
  let passed = 0
  const failures = []
  for (const { name, fn } of tests) {
    try {
      await fn()
      passed += 1
      console.log(`ok   ${name}`)
    } catch (error) {
      failures.push({ name, error })
      console.error(`FAIL ${name}`)
      console.error(error instanceof Error ? error.stack : String(error))
    }
  }
  console.log(`\n${passed} passed, ${failures.length} failed`)
  await sleep(10)
  if (failures.length > 0) {
    process.exitCode = 1
  }
}

await main()
