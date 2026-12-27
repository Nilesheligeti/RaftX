#!/usr/bin/env node
// API smoke test for a running RaftDB cluster.
// It checks only the endpoints the RaftX console calls: GET /status and
// GET/PUT/DELETE /kv/{key}. It uses Node's built-in fetch, so it needs no
// extra packages. Run with the cluster up: npm run test:smoke
//
// Node URLs come from NEXT_PUBLIC_NODE_URLS, or default to the local cluster.

const DEFAULT_URLS = [
  'http://localhost:8081',
  'http://localhost:8082',
  'http://localhost:8083',
]

const baseUrls = (process.env.NEXT_PUBLIC_NODE_URLS ?? DEFAULT_URLS.join(','))
  .split(',')
  .map((value) => value.trim().replace(/\/$/, ''))
  .filter((value) => value.length > 0)

const REQUEST_TIMEOUT_MS = 8000
const POLL_TIMEOUT_MS = 6000
const POLL_INTERVAL_MS = 150

let passed = 0
const failures = []

function check(name, condition, detail = '') {
  if (condition) {
    passed += 1
    console.log(`ok   ${name}`)
  } else {
    failures.push(name)
    console.log(`FAIL ${name}${detail ? ` — ${detail}` : ''}`)
  }
}

async function request(url, options = {}) {
  const response = await fetch(url, {
    ...options,
    signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
  })
  const text = await response.text()
  let json = null
  try {
    json = JSON.parse(text)
  } catch {
    // Non-JSON replies are kept as text for the failure message.
  }
  return { status: response.status, json, text }
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

// Runs action() until it returns { ok: true } or the timeout ends.
// A thrown error counts as a failed attempt, so a node mid-restart or an
// election in progress does not crash the test.
async function pollUntil(action, timeoutMs = POLL_TIMEOUT_MS) {
  const deadline = Date.now() + timeoutMs
  let last = { ok: false }
  while (Date.now() < deadline) {
    try {
      last = await action()
    } catch (error) {
      last = { ok: false, error }
    }
    if (last.ok) {
      return last
    }
    await sleep(POLL_INTERVAL_MS)
  }
  return last
}

function isValidStatus(body) {
  return (
    body !== null &&
    Number.isInteger(body.nodeId) &&
    ['FOLLOWER', 'CANDIDATE', 'LEADER'].includes(body.role) &&
    Number.isInteger(body.currentTerm) &&
    Number.isInteger(body.leaderId) &&
    Number.isInteger(body.lastLogIndex) &&
    Number.isInteger(body.commitIndex) &&
    Number.isInteger(body.snapshotIndex) &&
    Array.isArray(body.peers)
  )
}

function isValueReply(reply, key, value) {
  return (
    reply.status === 200 && reply.json?.key === key && reply.json?.value === value
  )
}

function isWriteReply(reply) {
  return (
    reply.status === 200 &&
    Number.isInteger(reply.json?.index) &&
    reply.json.index >= 1 &&
    Number.isInteger(reply.json?.term)
  )
}

async function readStatus(baseUrl) {
  try {
    const reply = await request(`${baseUrl}/status`)
    const valid = reply.status === 200 && isValidStatus(reply.json)
    return {
      baseUrl,
      status: valid ? reply.json : null,
      detail: valid ? '' : `HTTP ${reply.status} ${reply.text.slice(0, 120)}`,
    }
  } catch (error) {
    return { baseUrl, status: null, detail: String(error) }
  }
}

async function main() {
  console.log(`Nodes: ${baseUrls.join(', ')}`)

  const initial = await Promise.all(baseUrls.map(readStatus))
  for (const node of initial) {
    check(
      `GET /status on ${node.baseUrl}`,
      node.status !== null,
      node.detail,
    )
  }

  // Poll fresh status replies: the cluster may still be electing a leader.
  const election = await pollUntil(async () => {
    const nodes = await Promise.all(baseUrls.map(readStatus))
    const leaders = nodes.filter((node) => node.status?.role === 'LEADER')
    return { ok: leaders.length === 1, nodes, leaders }
  })
  check(
    'Exactly one reachable node reports LEADER',
    election.ok,
    election.leaders?.length
      ? `${election.leaders.length} leaders: ${election.leaders.map((node) => node.status.nodeId).join(', ')}`
      : 'No leader yet. Start the 3-node cluster first: bash scripts/start-cluster.sh',
  )
  if (!election.ok) {
    console.log(`\n${passed} passed, ${failures.length} failed`)
    process.exitCode = 1
    return
  }

  const nodes = election.nodes
  const leader = election.leaders[0]
  const follower = nodes.find(
    (node) => node.status !== null && node.status.role !== 'LEADER',
  )
  const writeNode = follower ?? leader
  const readNode = nodes.find((node) => node.baseUrl !== writeNode.baseUrl) ?? leader
  const writeNodeId = writeNode.status.nodeId
  const readNodeId = readNode.status.nodeId

  const key = `smoke-${Date.now()}`
  const value = 'smoke-value'

  const put = await request(`${writeNode.baseUrl}/kv/${key}`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ value }),
  })
  check(
    `PUT /kv/${key} via Node ${writeNodeId}${writeNode === follower && follower.status.role === 'FOLLOWER' ? ' (follower forwards)' : ''}`,
    isWriteReply(put),
    `HTTP ${put.status} ${put.text.slice(0, 120)}`,
  )

  // The PUT reply means committed on the leader. Other nodes can apply the
  // entry a little later, so reads are polled instead of checked once.
  const consistent = await pollUntil(async () => {
    const reply = await request(
      `${readNode.baseUrl}/kv/${key}?consistent=true`,
    )
    return { ok: isValueReply(reply, key, value), reply }
  })
  check(
    `GET /kv/${key}?consistent=true via Node ${readNodeId}`,
    consistent.ok,
    `HTTP ${consistent.reply?.status} ${consistent.reply?.text.slice(0, 120) ?? consistent.error}`,
  )

  const local = await pollUntil(async () => {
    const replies = await Promise.all(
      nodes.map(async (node) => ({
        node,
        reply: await request(`${node.baseUrl}/kv/${key}`),
      })),
    )
    return {
      ok: replies.every(({ reply }) => isValueReply(reply, key, value)),
      replies,
    }
  })
  check(
    'Local GET on every node returns the committed value',
    local.ok,
    local.replies
      ?.map(({ node, reply }) => `Node ${node.status?.nodeId ?? node.baseUrl}: HTTP ${reply.status}`)
      .join(', '),
  )

  const badPut = await request(`${leader.baseUrl}/kv/${key}`, { method: 'PUT' })
  check(
    'PUT without a JSON body returns 400',
    badPut.status === 400,
    `HTTP ${badPut.status} ${badPut.text.slice(0, 120)}`,
  )

  const deleted = await request(`${writeNode.baseUrl}/kv/${key}`, {
    method: 'DELETE',
  })
  check(
    `DELETE /kv/${key} via Node ${writeNodeId}`,
    isWriteReply(deleted),
    `HTTP ${deleted.status} ${deleted.text.slice(0, 120)}`,
  )

  const gone = await pollUntil(async () => {
    const reply = await request(`${leader.baseUrl}/kv/${key}?consistent=true`)
    return {
      ok:
        reply.status === 404 &&
        reply.json?.error === 'Key not found' &&
        reply.json?.key === key,
      reply,
    }
  })
  check(
    `GET /kv/${key}?consistent=true returns 404 after delete`,
    gone.ok,
    `HTTP ${gone.reply?.status} ${gone.reply?.text.slice(0, 120) ?? gone.error}`,
  )

  console.log(`\n${passed} passed, ${failures.length} failed`)
  if (failures.length > 0) {
    process.exitCode = 1
  }
}

main().catch((error) => {
  console.error('Smoke test crashed:', error)
  process.exitCode = 1
})
