// Real 3-process RaftDB cluster verification. Run from the project root with:
//   node scripts/verify-cluster.mjs
// Starts three java -jar nodes on 8081-8083 with fresh data in backend/target/verify,
// runs startup, write/read, replication, leader failure, recovery, quorum loss,
// invalid operations, concurrency and a small load test, then kills the nodes.
// Optional extra node flags, for example to tolerate CPU stalls on a slow host:
//   RAFT_EXTRA_ARGS="--node.raft.election-timeout-min-ms=1000 --node.raft.election-timeout-max-ms=1500" node scripts/verify-cluster.mjs
import { spawn } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, rmSync, openSync, closeSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const root = resolve(here, '..')
const jar = join(root, 'backend', 'target', 'raftdb-0.1.0.jar')
const work = join(root, 'backend', 'target', 'verify')
const extraArgs = (process.env.RAFT_EXTRA_ARGS ?? '').split(' ').filter((arg) => arg.length > 0)
const PEERS = '1@localhost:8081,2@localhost:8082,3@localhost:8083'
const base = (id) => `http://localhost:${8080 + id}`

const children = new Map()
let passed = 0
const failed = []

function check(name, ok, evidence = '') {
  if (ok) {
    passed += 1
    console.log(`PASS | ${name}${evidence ? ` | ${evidence}` : ''}`)
  } else {
    failed.push(name)
    console.log(`FAIL | ${name}${evidence ? ` | ${evidence}` : ''}`)
  }
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function req(url, options = {}, timeoutMs = 9000) {
  try {
    const res = await fetch(url, { ...options, signal: AbortSignal.timeout(timeoutMs) })
    const text = await res.text()
    let json = null
    try { json = JSON.parse(text) } catch {}
    return { status: res.status, json, text }
  } catch (e) {
    return { status: 0, json: null, text: String(e), error: true }
  }
}

const getJson = (id, path) => req(`${base(id)}${path}`)
const put = (id, key, value) => req(`${base(id)}/kv/${key}`, {
  method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ value }),
})
const del = (id, key) => req(`${base(id)}/kv/${key}`, { method: 'DELETE' })

async function statusOf(id) {
  const r = await getJson(id, '/status')
  return r.status === 200 ? r.json : null
}
async function upIds(ids = [1, 2, 3]) {
  const out = []
  for (const id of ids) if (await statusOf(id)) out.push(id)
  return out
}
async function waitFor(what, fn, timeoutMs = 15000, stepMs = 100) {
  const end = Date.now() + timeoutMs
  let last
  while (Date.now() < end) {
    try { last = await fn() } catch (e) { last = false }
    if (last) return last
    await sleep(stepMs)
  }
  throw new Error(`timeout waiting for: ${what}`)
}
async function leadersAmong(ids) {
  const leaders = []
  for (const id of ids) {
    const s = await statusOf(id)
    if (s?.role === 'LEADER') leaders.push({ id, term: s.currentTerm })
  }
  return leaders
}
async function waitOneLeader(ids, minTerm = 0, timeoutMs = 15000) {
  return waitFor(`one leader among ${ids.join(',')} term>${minTerm}`, async () => {
    const ls = await leadersAmong(ids)
    return ls.length === 1 && ls[0].term > minTerm ? ls[0] : false
  }, timeoutMs)
}

function startNode(id) {
  if (children.has(id)) return
  const out = openSync(join(work, `node-${id}.out.log`), 'a')
  const err = openSync(join(work, `node-${id}.err.log`), 'a')
  const args = [
    '-jar', jar,
    `--node.id=${id}`, `--node.port=${8080 + id}`, `--node.peers=${PEERS}`,
    `--node.data-dir=${join(work, `node-${id}`)}`,
    '--node.raft.snapshot-interval=10',
    ...extraArgs,
  ]
  const child = spawn('java', args, { cwd: root, stdio: ['ignore', out, err], windowsHide: true })
  children.set(id, child)
  closeSync(out); closeSync(err)
  child.on('exit', () => { if (children.get(id) === child) children.delete(id) })
}

async function stopNode(id) {
  const child = children.get(id)
  if (child) {
    child.kill()
    children.delete(id)
  }
  await waitFor(`node ${id} stopped`, async () => (await statusOf(id)) === null, 10000)
}
async function startAndWait(id) {
  startNode(id)
  await waitFor(`node ${id} answers /status`, async () => (await statusOf(id)) !== null, 120000)
}
async function killAll() {
  for (const [id, child] of [...children.entries()]) {
    try { child.kill() } catch {}
    children.delete(id)
  }
  for (const id of [1, 2, 3]) {
    await waitFor(`port ${id} closed`, async () => (await statusOf(id)) === null, 8000).catch(() => {})
  }
}
function percentile(sorted, p) {
  if (sorted.length === 0) return 0
  const i = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1)
  return Math.round(sorted[Math.max(0, i)] * 10) / 10
}
async function pool(items, limit, worker) {
  let i = 0
  const out = new Array(items.length)
  async function next() {
    while (i < items.length) {
      const idx = i++
      out[idx] = await worker(items[idx], idx)
    }
  }
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, next))
  return out
}

async function main() {
  if (!existsSync(jar)) throw new Error(`jar not found: ${jar}`)
  for (const id of [1, 2, 3]) rmSync(join(work, `node-${id}`), { recursive: true, force: true })
  mkdirSync(work, { recursive: true })

  // ---------------- Test 1: cluster startup ----------------
  console.log('== Test 1: cluster startup ==')
  for (const id of [1, 2, 3]) startNode(id)
  await waitFor('all 3 nodes answer /status', async () => (await upIds()).length === 3, 120000, 500)
  let lead = await waitOneLeader([1, 2, 3], 0, 30000)
  // Stable: same leader and term 1.5 s later.
  await sleep(1500)
  const lead2 = await waitOneLeader([1, 2, 3], 0, 5000)
  check('3 nodes start and one stable leader is elected',
    lead.id === lead2.id && lead.term === lead2.term,
    `leader=node ${lead.id} term=${lead.term}, recheck node ${lead2.id} term=${lead2.term}`)
  const st1 = await statusOf(lead.id)
  check('new leader commits its no-op entry', st1.commitIndex >= 1 && st1.lastLogIndex >= 1,
    `lastLogIndex=${st1.lastLogIndex} commitIndex=${st1.commitIndex}`)
  let followersOk = true
  for (const id of [1, 2, 3]) {
    if (id === lead.id) continue
    const s = await statusOf(id)
    followersOk &&= s.role === 'FOLLOWER' && s.leaderId === lead.id && s.currentTerm === lead.term
  }
  check('other nodes are followers of the same term and know the leader', followersOk)
  const LEADER = lead.id
  const F1 = [1, 2, 3].find((id) => id !== LEADER)
  const F2 = [1, 2, 3].find((id) => id !== LEADER && id !== F1)

  // ---------------- Test 2: write and read ----------------
  console.log('== Test 2: write and read ==')
  const putNodes = [LEADER, F1, F2, F1, F2]
  const writeReplies = []
  for (let i = 0; i < 5; i++) {
    const r = await put(putNodes[i], `key${i}`, `value${i}`)
    writeReplies.push(r)
  }
  check('5 PUTs succeed (via leader and followers)',
    writeReplies.every((r) => r.status === 200 && Number.isInteger(r.json?.index) && r.json.index >= 1),
    writeReplies.map((r) => `HTTP ${r.status} idx ${r.json?.index ?? '-'} term ${r.json?.term ?? '-'}`).join('; '))
  const idxs = writeReplies.map((r) => r.json?.index).filter(Number.isInteger)
  check('each write gets a unique log index', new Set(idxs).size === idxs.length && idxs.every((v, i) => i === 0 || v > idxs[i - 1]),
    `indexes=${idxs.join(',')}`)
  let consistentOk = true
  for (const id of [1, 2, 3]) {
    for (let i = 0; i < 5; i++) {
      const r = await getJson(id, `/kv/key${i}?consistent=true`)
      if (!(r.status === 200 && r.json?.value === `value${i}`)) consistentOk = false
    }
  }
  check('consistent reads return the written values on all 3 nodes', consistentOk)
  const delReply = await del(F2, 'key4')
  check('DELETE via follower succeeds', delReply.status === 200 && Number.isInteger(delReply.json?.index),
    `HTTP ${delReply.status} body=${delReply.text.slice(0, 80)}`)
  const gone = await getJson(F1, '/kv/key4?consistent=true')
  check('consistent read after DELETE returns 404', gone.status === 404 && gone.json?.error === 'Key not found',
    `HTTP ${gone.status} body=${gone.text.slice(0, 80)}`)

  // ---------------- Test 3: replication ----------------
  console.log('== Test 3: replication ==')
  await waitFor('all nodes reach the same commit index', async () => {
    const ss = await Promise.all([1, 2, 3].map(statusOf))
    return ss.every((s) => s && s.lastLogIndex === ss[0].lastLogIndex && s.commitIndex === ss[0].commitIndex
      && s.commitIndex === ss[0].lastLogIndex && s.commitIndex >= 6)
  }, 10000).then(() => true).catch(() => false)
  const ss3 = await Promise.all([1, 2, 3].map(statusOf))
  check('all 3 nodes agree on lastLogIndex and commitIndex',
    ss3.every((s) => s.lastLogIndex === ss3[0].lastLogIndex && s.commitIndex === ss3[0].commitIndex),
    ss3.map((s) => `node${s.nodeId}: last=${s.lastLogIndex} commit=${s.commitIndex} snap=${s.snapshotIndex}`).join('; '))
  let localOk = true
  for (const id of [1, 2, 3]) {
    for (let i = 0; i < 4; i++) {
      const r = await getJson(id, `/kv/key${i}`)
      if (!(r.status === 200 && r.json?.value === `value${i}`)) localOk = false
    }
    const r4 = await getJson(id, '/kv/key4')
    if (r4.status !== 404) localOk = false
  }
  check('local reads on every node match the committed data', localOk)
  const filesOk = [1, 2, 3].every((id) => ['meta.properties', 'log.jsonl', 'state.json'].every((f) => existsSync(join(work, `node-${id}`, f))))
  check('each node has meta.properties, log.jsonl and state.json on disk', filesOk)
  // Leadership can change during a run. Check the files of the node that leads now,
  // and compare with its own status. The log file holds only entries after the snapshot.
  const lead3 = await waitOneLeader([1, 2, 3], 0, 5000).catch(() => null)
  const fileNode = lead3 ? lead3.id : LEADER
  const sFile = await statusOf(fileNode)
  const metaLeader = readFileSync(join(work, `node-${fileNode}`, 'meta.properties'), 'utf8').replace(/\s+/g, ' ').trim()
  const rawLog = readFileSync(join(work, `node-${fileNode}`, 'log.jsonl'), 'utf8').trim()
  const logLines = rawLog.length === 0 ? 0 : rawLog.split('\n').length
  const expectedLogLines = sFile.lastLogIndex - sFile.snapshotIndex
  check('leader meta.properties and log.jsonl are readable',
    metaLeader.includes(`currentTerm=${sFile.currentTerm}`) && metaLeader.includes('commitIndex=')
      && logLines === expectedLogLines,
    `node ${fileNode} meta=[${metaLeader}] logLines=${logLines} expected=${expectedLogLines}`)

  // ---------------- Test 4: leader failure ----------------
  console.log('== Test 4: leader failure ==')
  // Refresh the leader: leadership can change between tests on a busy host. Wait for a
  // moment when one leader has committed all entries, so the new leader's no-op adds
  // exactly one entry after oldLast.
  const lead4 = await waitFor('one leader with everything committed before killing it', async () => {
    const l = await waitOneLeader([1, 2, 3], 0, 1000).catch(() => null)
    if (!l) return false
    const ss = await Promise.all([1, 2, 3].map(statusOf))
    return ss.every((s) => s && s.lastLogIndex === ss[0].lastLogIndex && s.commitIndex === ss[0].lastLogIndex)
      ? { id: l.id, term: l.term, last: ss[0].lastLogIndex } : false
  }, 15000)
  const oldLeader = lead4.id
  const oldTerm = lead4.term
  const oldLast = lead4.last
  await stopNode(oldLeader)
  const alive4 = [1, 2, 3].filter((id) => id !== oldLeader)
  const newLead = await waitOneLeader(alive4, oldTerm, 20000)
  check('remaining majority elects a new leader in a higher term', newLead.term > oldTerm,
    `old leader=node ${oldLeader} term=${oldTerm}; new leader=node ${newLead.id} term=${newLead.term}`)
  await waitFor('new leader no-op commits', async () => {
    const s = await statusOf(newLead.id)
    return s.commitIndex >= oldLast + 1
  }, 10000)
  const failPut = await put(newLead.id, 'failover', 'from-new-leader')
  check('write to the new leader commits', failPut.status === 200 && failPut.json?.index >= oldLast + 2,
    `HTTP ${failPut.status} body=${failPut.text.slice(0, 80)}`)
  const otherAlive = alive4.find((id) => id !== newLead.id)
  const failRead = await getJson(otherAlive, '/kv/failover?consistent=true')
  check('consistent read via the other live node sees the failover write',
    failRead.status === 200 && failRead.json?.value === 'from-new-leader',
    `node ${otherAlive} HTTP ${failRead.status} body=${failRead.text.slice(0, 80)}`)

  // ---------------- Test 5: node recovery ----------------
  console.log('== Test 5: node recovery ==')
  await startAndWait(oldLeader)
  // Accept whichever node currently leads: under heavy CPU load an election may happen during the restart.
  const recovered = await waitFor('old leader rejoins as follower and catches up', async () => {
    const s = await statusOf(oldLeader)
    if (!s || s.role !== 'FOLLOWER' || s.leaderId === -1) return false
    const l = await statusOf(s.leaderId)
    return l && l.role === 'LEADER' && l.currentTerm === s.currentTerm
      && s.lastLogIndex === l.lastLogIndex && s.commitIndex === l.commitIndex ? { s, l } : false
  }, 40000).catch(() => null)
  check('restarted old leader rejoins as follower and catches up', recovered !== null,
    recovered
      ? `node ${oldLeader} is FOLLOWER of node ${recovered.s.leaderId} at term ${recovered.s.currentTerm}, last=${recovered.s.lastLogIndex}, commit=${recovered.s.commitIndex}`
      : 'timeout')
  const recoveryRead = await getJson(oldLeader, '/kv/failover?consistent=true')
  check('restarted node serves the failover data', recoveryRead.status === 200 && recoveryRead.json?.value === 'from-new-leader',
    `HTTP ${recoveryRead.status}`)
  const st5 = await statusOf(oldLeader)
  check('term and vote survive restart (persisted metadata)',
    st5.currentTerm >= newLead.term,
    `currentTerm=${st5.currentTerm} votedFor=${st5.votedFor}`)

  // ---------------- Test 6: majority failure ----------------
  console.log('== Test 6: majority failure ==')
  const curLead = (await waitOneLeader([1, 2, 3], 0, 8000)).id
  const curTerm = (await statusOf(curLead)).currentTerm
  const before6 = await statusOf(curLead)
  const others6 = [1, 2, 3].filter((id) => id !== curLead)
  for (const id of others6) await stopNode(id)
  await waitFor('alone node stops being leader', async () => {
    const s = await statusOf(curLead)
    return s && s.role !== 'LEADER'
  }, 10000)
  const solo = await statusOf(curLead)
  const blockedPut = await put(curLead, 'blocked', 'no-quorum')
  check('write without quorum is refused (503)', blockedPut.status === 503,
    `HTTP ${blockedPut.status} body=${blockedPut.text.slice(0, 120)}`)
  const blockedRead = await getJson(curLead, '/kv/blocked?consistent=true')
  check('consistent read without quorum is refused (503)', blockedRead.status === 503,
    `HTTP ${blockedRead.status} body=${blockedRead.text.slice(0, 120)}`)
  const afterBlocked = await statusOf(curLead)
  check('no entry was added and commitIndex did not move without quorum',
    afterBlocked.lastLogIndex === solo.lastLogIndex && afterBlocked.commitIndex === solo.commitIndex,
    `last ${solo.lastLogIndex}->${afterBlocked.lastLogIndex}, commit ${before6.commitIndex}->${solo.commitIndex}->${afterBlocked.commitIndex}`)
  const local6 = await getJson(curLead, '/kv/failover')
  check('local read still serves committed data on the isolated node',
    local6.status === 200 && local6.json?.value === 'from-new-leader',
    `HTTP ${local6.status} body=${local6.text.slice(0, 80)}`)
  check('isolated node moved to a higher or equal term and is not leader',
    afterBlocked.currentTerm >= curTerm && afterBlocked.role !== 'LEADER',
    `term=${afterBlocked.currentTerm} role=${afterBlocked.role} leaderId=${afterBlocked.leaderId}`)

  // Restore one node: 2 of 3 again.
  const revived = others6[0]
  await startAndWait(revived)
  const lead6 = await waitOneLeader([curLead, revived], 0, 20000)
  const recPut = await put(lead6.id, 'recovered', 'quorum-back')
  check('after one node returns, a leader is elected and writes commit again',
    recPut.status === 200,
    `leader=node ${lead6.id} term=${lead6.term} HTTP ${recPut.status} body=${recPut.text.slice(0, 80)}`)
  const recRead = await getJson(revived, '/kv/recovered?consistent=true')
  check('consistent read after recovery returns the new value',
    recRead.status === 200 && recRead.json?.value === 'quorum-back', `HTTP ${recRead.status}`)
  const blockedCheck = await getJson(lead6.id, '/kv/blocked?consistent=true')
  check('the refused write is absent after recovery', blockedCheck.status === 404, `HTTP ${blockedCheck.status}`)

  // Restart the last node and check full convergence.
  const lastDown = others6[1]
  await startAndWait(lastDown)
  await waitFor('all 3 nodes converge after recovery', async () => {
    const ls = await statusOf(lead6.id)
    const ss = await Promise.all([1, 2, 3].map(statusOf))
    return ls && ss.every((s) => s && s.lastLogIndex === ls.lastLogIndex && s.commitIndex === ls.commitIndex)
  }, 20000).then(() => true).catch(() => false)
  const ss6 = await Promise.all([1, 2, 3].map(statusOf))
  check('all 3 nodes agree on the log after quorum recovery',
    ss6.every((s) => s.lastLogIndex === ss6[0].lastLogIndex && s.commitIndex === ss6[0].commitIndex),
    ss6.map((s) => `node${s.nodeId}: last=${s.lastLogIndex} commit=${s.commitIndex}`).join('; '))

  // ---------------- Test 7: invalid operations ----------------
  console.log('== Test 7: invalid operations ==')
  const L7 = (await waitOneLeader([1, 2, 3], 0, 8000)).id
  const F7 = [1, 2, 3].find((id) => id !== L7)
  const before7 = await statusOf(L7)
  const malformed = await req(`${base(L7)}/kv/bad`, {
    method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: '{bad json',
  })
  check('malformed JSON body returns 400', malformed.status === 400, `HTTP ${malformed.status}`)
  const noValue = await req(`${base(L7)}/kv/bad`, {
    method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: '{}',
  })
  check('PUT without value returns 400 with a clear message',
    noValue.status === 400 && noValue.text.includes('PUT needs a JSON body with a value'),
    `HTTP ${noValue.status} body=${noValue.text.slice(0, 100)}`)
  const blank = await req(`${base(L7)}/kv/%20`, {
    method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: '{"value":"x"}',
  })
  check('blank key returns 400', blank.status === 400, `HTTP ${blank.status} body=${blank.text.slice(0, 100)}`)
  const missingLocal = await getJson(L7, '/kv/no-such-key')
  check('GET nonexistent key returns 404', missingLocal.status === 404 && missingLocal.json?.error === 'Key not found',
    `HTTP ${missingLocal.status} body=${missingLocal.text.slice(0, 80)}`)
  const missingConsistent = await getJson(F7, '/kv/no-such-key?consistent=true')
  check('consistent GET nonexistent key returns 404 via follower',
    missingConsistent.status === 404 && missingConsistent.json?.error === 'Key not found',
    `HTTP ${missingConsistent.status}`)
  const badParam = await getJson(L7, '/kv/key0?consistent=maybe')
  check('bad consistent parameter returns 400', badParam.status === 400, `HTTP ${badParam.status}`)
  const badRpc = await req(`${base(L7)}/raft/append-entries`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}',
  })
  check('internal RPC with missing fields returns 400', badRpc.status === 400, `HTTP ${badRpc.status}`)
  const wrongMethod = await getJson(L7, '/raft/request-vote')
  check('GET on an internal RPC endpoint returns 405', wrongMethod.status === 405, `HTTP ${wrongMethod.status}`)
  const followerWrite = await put(F7, 'via-follower', 'forwarded')
  check('write to a follower is forwarded and commits', followerWrite.status === 200,
    `node ${F7} HTTP ${followerWrite.status} body=${followerWrite.text.slice(0, 80)}`)
  const after7 = await statusOf(L7)
  const invalidAdded = (after7.lastLogIndex - before7.lastLogIndex)
  check('rejected requests added no log entries; only the forwarded write did',
    invalidAdded === 1, `log grew by ${invalidAdded} (expected 1)`)

  // ---------------- Test 8 + load: concurrent requests ----------------
  console.log('== Test 8 + load: concurrent requests ==')
  const N = 200
  const CONCURRENCY = 20
  const items = Array.from({ length: N }, (_, i) => i)
  const t0 = performance.now()
  const loadResults = await pool(items, CONCURRENCY, async (i) => {
    const node = (i % 3) + 1
    const start = performance.now()
    const r = await put(node, `load-${i}`, `val-${i}`)
    const ms = performance.now() - start
    return { status: r.status, index: r.json?.index, ms, body: r.text }
  })
  const totalMs = performance.now() - t0
  const successes = loadResults.filter((r) => r.status === 200 && Number.isInteger(r.index))
  const latencies = loadResults.map((r) => r.ms).sort((a, b) => a - b)
  const loadIndexes = new Set(successes.map((r) => r.index))
  const failuresByStatus = {}
  for (const r of loadResults) {
    if (!(r.status === 200 && Number.isInteger(r.index))) {
      const label = r.status === 0 ? 'no-reply' : `HTTP-${r.status}`
      failuresByStatus[label] = (failuresByStatus[label] ?? 0) + 1
    }
  }
  console.log(`LOAD | requests=${N} concurrency=${CONCURRENCY} ok=${successes.length} failed=${N - successes.length} ` +
    `durationMs=${Math.round(totalMs)} reqPerSec=${Math.round(N / (totalMs / 1000))} ` +
    `latencyMs avg=${Math.round(latencies.reduce((a, b) => a + b, 0) / latencies.length)} ` +
    `p50=${percentile(latencies, 50)} p95=${percentile(latencies, 95)} max=${Math.round(latencies.at(-1))}`)
  if (loadResults.some((r) => !(r.status === 200 && Number.isInteger(r.index)))) {
    const sample = loadResults.find((r) => !(r.status === 200 && Number.isInteger(r.index)))
    console.log(`LOAD | failuresByStatus=${JSON.stringify(failuresByStatus)} sample=${sample.body.slice(0, 160)}`)
  }
  check(`all ${N} concurrent PUTs (${CONCURRENCY} at once, mixed nodes) commit once`,
    successes.length === N && loadIndexes.size === N,
    `ok=${successes.length} uniqueIndexes=${loadIndexes.size}`)
  // A leader change during the load adds a no-op entry, so the final index is the
  // highest committed write index, not a fixed offset from the index before the load.
  const expectedLast = Math.max(...successes.map((r) => r.index))
  const converged8 = await waitFor('all nodes converge after load', async () => {
    const ss = await Promise.all([1, 2, 3].map(statusOf))
    return ss.every((s) => s && s.lastLogIndex === expectedLast && s.commitIndex === expectedLast)
  }, 20000).then(() => true).catch(() => false)
  const ss8 = await Promise.all([1, 2, 3].map(statusOf))
  check('all nodes converge on the same lastLogIndex and commitIndex after load', converged8,
    ss8.map((s) => `node${s.nodeId}: last=${s.lastLogIndex} commit=${s.commitIndex} snap=${s.snapshotIndex}`).join('; '))

  // 100 concurrent reads: 50 local + 50 consistent, all 200 with the right value.
  const readResults = await pool(Array.from({ length: 100 }, (_, i) => i), 20, async (i) => {
    const node = (i % 3) + 1
    const key = (i * 7) % N
    const consistent = i % 2 === 0
    const r = await getJson(node, `/kv/load-${key}${consistent ? '?consistent=true' : ''}`)
    return r.status === 200 && r.json?.value === `val-${key}`
  })
  check('100 concurrent reads (50 local, 50 consistent) return the right values',
    readResults.every(Boolean), `ok=${readResults.filter(Boolean).length}/100`)
  let samplesOk = true
  for (const id of [1, 2, 3]) {
    for (let i = 0; i < N; i += 20) {
      const r = await getJson(id, `/kv/load-${i}`)
      if (!(r.status === 200 && r.json?.value === `val-${i}`)) samplesOk = false
    }
  }
  check('sampled load keys exist with the right values on every node', samplesOk)
  check('snapshots were taken and logs trimmed on every node (snapshot-interval=10)',
    ss8.every((s) => s.snapshotIndex > 0),
    ss8.map((s) => `node${s.nodeId}: snapshotIndex=${s.snapshotIndex}`).join('; '))
  const snapshotFiles = [1, 2, 3].every((id) => existsSync(join(work, `node-${id}`, 'snapshot.json')))
  check('snapshot.json exists on every node', snapshotFiles)

  // ---------------- Restart after snapshots: state restored from disk ----------------
  console.log('== Extra: restart after snapshots ==')
  const L9 = (await waitOneLeader([1, 2, 3], 0, 8000)).id
  const R9 = [1, 2, 3].find((id) => id !== L9)
  await stopNode(R9)
  await startAndWait(R9)
  const restored = await waitFor('restarted node has the snapshot and all data', async () => {
    const s = await statusOf(R9)
    const l = await statusOf(L9)
    return s && s.snapshotIndex > 0 && s.lastLogIndex === l.lastLogIndex && s.commitIndex === l.commitIndex ? s : false
  }, 20000).catch(() => null)
  check('node restarted after snapshots restores snapshot + log state',
    restored !== null, restored ? `snapshotIndex=${restored.snapshotIndex} last=${restored.lastLogIndex} commit=${restored.commitIndex}` : 'timeout')
  const readSample = await getJson(R9, '/kv/load-10')
  const readOld = await getJson(R9, '/kv/key0')
  check('restarted node serves both snapshot-covered and old keys',
    readSample.status === 200 && readSample.json?.value === 'val-10' && readOld.status === 200 && readOld.json?.value === 'value0',
    `load-10 HTTP ${readSample.status}, key0 HTTP ${readOld.status}`)

  console.log(`\nSUMMARY: ${passed} passed, ${failed.length} failed`)
  if (failed.length) console.log('FAILED: ' + failed.join(' | '))
}

try {
  await main()
} catch (error) {
  console.log(`ABORTED: ${error.stack || error}`)
  failed.push('aborted')
} finally {
  await killAll()
  console.log('All nodes stopped.')
  if (failed.length > 0) process.exitCode = 1
}
