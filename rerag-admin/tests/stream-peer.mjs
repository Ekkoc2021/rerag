// Non-destructive peer checks for the two labelled applications (loopback tunnels only).
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { api, live } from './stream-client.mjs'
import { readLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'

const a = 19090,
  b = 19091
const question = '按基础篇，HyDE 用什么内容做向量检索？'
const room = await api('conversations', 'learner', { title: '阶段39 跨节点一致性' }, {}, a)
const { conversationId } = await room.json()
assert.ok(conversationId)
const body = { conversationId, requestId: randomUUID(), question }
const first = await live('FAST', body, 'learner', a)
assert.equal(first.headers.get('x-rerag-node'), 'a')
async function read(response) {
  assert.equal(response.status, 200)
  return readLive(response, () => {})
}
const [owner, peer] = await Promise.all([read(first), live('FAST', body, 'learner', b).then(read)])
assert.ok(owner.answer.messageId)
assert.equal(owner.answer.messageId, peer.answer.messageId)
assert.ok(owner.stats.providerChunks > 0 && peer.stats.providerChunks === 0)
await assert.rejects(read(await live('MAX', body, 'learner', b)), /编号/)
console.log(
  JSON.stringify({
    step: 'duplicate',
    sameMessage: true,
    ownerChunks: owner.stats.providerChunks,
    peerChunks: peer.stats.providerChunks,
    changedModeConflict: true,
  }),
)

const pending = await live(
  'MAX',
  {
    ...body,
    requestId: randomUUID(),
    question: '按课程资料，对比混合检索与重排的作用。两者分别解决哪种检索问题？',
  },
  'learner',
  b,
)
assert.equal(pending.headers.get('x-rerag-node'), 'b')
let id,
  cancelling,
  at,
  pieces = 0
await assert.rejects(
  readLive(pending, (name, data) => {
    if (name === 'open') id = data.id
    if (name === 'delta') pieces++
    if (name === 'stage' && data.stage === 'generate' && !cancelling) {
      at = performance.now()
      cancelling = Promise.all(
        ['curator', 'learner'].map((actor) => api('answers/cancel', actor, { id }, {}, a)),
      )
    }
  }),
  /不完整|terminated/,
)
assert.ok(cancelling)
const statuses = (await cancelling).map((response) => response.status)
const latency = Math.round(performance.now() - at)
const history = await (
  await api('conversations/' + conversationId + '/messages', 'learner', undefined, {}, a)
).json()
console.log(
  JSON.stringify({
    step: 'cancel_from_a',
    owner: 'b',
    statuses,
    latency,
    pieces,
    messages: history.messages.length,
  }),
)
assert.deepEqual(statuses, [404, 204])
assert.equal(history.messages.length, 2)
assert.equal(pieces, 0)
const metrics = await api('answers/receipts', 'curator', undefined, {}, a)
const denied = await api('answers/receipts', 'learner', undefined, {}, b)
assert.equal(metrics.status, 200)
assert.equal(denied.status, 403)
const rows = await metrics.json()
assert.deepEqual([...new Set(rows.map((r) => r.node))].sort(), ['a', 'b'])
assert.ok(
  rows.every(
    (r) =>
      Number(r.complete) + Number(r.missing) + Number(r.orphan) + Number(r.pending) === Number(r.attempts),
  ),
)
console.log(JSON.stringify({ step: 'ledger', curator: metrics.status, learner: denied.status, rows }))
