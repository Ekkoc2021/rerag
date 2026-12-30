// Exclusive window only. The production supervisor, not this client, must perform promotion.
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { setTimeout as sleep } from 'node:timers/promises'
import { readLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'
import { api, live } from './stream-client.mjs'

assert.equal(process.env.RERAG_STREAM_ON_HOST, '1')
assert.equal(process.env.RERAG_STREAM_PORT, '19092')
assert.equal(process.argv[2], '--pilot-only')
const start = performance.now()
const elapsed = () => Math.round(performance.now() - start)
const log = (step, data) => console.log(JSON.stringify({ step, ms: elapsed(), ...data }))
const sudo = (...args) =>
  execFileSync('sudo', ['-n', ...args], {
    encoding: 'utf8',
    timeout: 15000,
    stdio: ['ignore', 'pipe', 'pipe'],
  }).trim()
const docker = (...args) => sudo('docker', ...args)
const inspect = (id, format) => docker('inspect', '-f', format, id)
const pair = () => sudo('bash', 'db.sh', 'status')
async function probe() {
  // Independent connections exercise both kernel listeners. No proxy-level POST replay.
  const result = await Promise.all(
    Array.from({ length: 20 }, async () => {
      const res = await fetch('http://127.0.0.1:18092/actuator/health', {
        headers: { Connection: 'close' },
        signal: AbortSignal.timeout(4500),
      })
      assert.equal(res.status, 200)
      await res.text()
      return res.headers.get('x-rerag-gateway')
    }),
  )
  return { a: result.filter((x) => x === 'a').length, b: result.filter((x) => x === 'b').length }
}
const room = await api('conversations', 'learner', { title: '阶段40 主备切换检查' })
const { conversationId } = await room.json()
assert.ok(conversationId)
const body = { conversationId, requestId: randomUUID(), question: '按基础篇，HyDE 用什么内容做向量检索？' }
async function answer(payload) {
  const response = await live('FAST', payload)
  assert.equal(response.status, 200)
  const { answer, stats } = await readLive(response, () => {})
  assert.equal(answer.outcome, 'ANSWER_READY')
  assert.ok(answer.citations.length > 0)
  return {
    id: answer.messageId,
    chunks: stats.providerChunks,
    gateway: response.headers.get('x-rerag-gateway'),
  }
}
const before = await answer(body)
assert.ok(before.id)
const initial = await probe()
assert.ok(initial.a && initial.b)
const edge = 'rerag40-edge-a'
const id = inspect(edge, '{{.Id}}')
for (const target of [id, 'rerag40-edge-b']) {
  assert.equal(inspect(target, '{{index .Config.Labels "rerag.stage"}} {{.State.Running}}'), 'ha40 true')
}
log('before', { initial, db: pair() })
try {
  docker('stop', '--signal', 'KILL', id)
  const survivor = await probe()
  const response = await answer({ question: body.question })
  log('edge_down', { survivor, gateway: response.gateway, chunks: response.chunks })
  assert.equal(survivor.b, 20)
  assert.equal(response.gateway, 'b')
} finally {
  docker('start', id)
}
await sleep(1200)
const restored = await probe()
log('edge_up', { restored })
assert.ok(restored.a && restored.b)
assert.equal(sudo('systemctl', 'is-active', 'rerag40-db.timer'), 'active')
const failedAt = elapsed()
log('db_down', { active: sudo('bash', 'db.sh', 'drill', '--pilot-only') })
const observations = []
let readable = false
while (elapsed() - failedAt < 90000) {
  try {
    const res = await api('conversations/' + conversationId + '/messages', 'learner')
    const data = res.ok ? await res.json() : null
    observations.push([elapsed() - failedAt, res.status, res.headers.get('retry-after')])
    if (data?.messages?.length === 2) {
      readable = true
      break
    }
  } catch {
    observations.push([elapsed() - failedAt, 'transport'])
  }
  await sleep(350)
}
log('read_recovered', { observations, readable })
assert.ok(readable)
const replay = await answer(body)
assert.equal(replay.id, before.id)
assert.equal(replay.chunks, 0)
const next = await answer({ ...body, requestId: randomUUID(), question: '按基础篇，HyDE 如何辅助召回？' })
const history = await (await api('conversations/' + conversationId + '/messages', 'learner')).json()
log('durable', {
  sameId: replay.id === before.id,
  replayChunks: replay.chunks,
  messages: history.messages.length,
  newAnswer: !!next.id,
  fromKill: elapsed() - failedAt,
})
assert.equal(history.messages.length, 4)
let status
for (let i = 0; i < 50; i++) {
  try {
    status = pair()
    break
  } catch {
    await sleep(1200)
  }
}
log('rebuilt', { status })
assert.match(status, /\|streaming\|sync\|/)
