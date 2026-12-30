// Run against the loopback pilot only. Read test identities from stdin and emit no response text.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { readLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'

import { api, live } from './stream-client.mjs'

const modes = ['FAST', 'DEEP', 'MAX']
const prompts = [
  '按基础篇，HyDE 用什么内容做向量检索？',
  '按课程资料，对比混合检索与重排的作用。两者分别解决哪种检索问题？',
  '整体设计中，长短查询的稀疏与稠密权重怎么调整？',
]
const records = []
function log(item) {
  records.push(item)
  console.log(JSON.stringify(item))
}
for (const [i, question] of prompts.entries()) {
  for (const mode of modes) {
    const events = []
    const begin = performance.now()
    let first,
      firstDelta,
      pieces = 0
    const r = await live(mode, { question, dimensions: {} })
    assert.equal(r.status, 200)
    const { answer, stats } = await readLive(r, (name, data) => {
      first ??= Math.round(performance.now() - begin)
      if (name === 'stage') events.push(data.stage)
      if (name === 'delta') {
        pieces++
        firstDelta ??= Math.round(performance.now() - begin)
      }
      assert.ok(!Object.hasOwn(data, 'reasoning_content'))
    })
    log({
      case: 'mode',
      i,
      mode,
      first,
      firstDelta,
      pieces,
      events,
      stats,
      outcome: answer.outcome,
      reason: answer.refusalReason,
      cached: answer.cached,
      degraded: answer.degraded,
      citations: answer.citations.length,
    })
    assert.equal(stats.mode, mode)
    if (answer.answer) {
      assert.ok(pieces > 0)
      assert.ok(events.includes('publish'))
      if (events.includes('generate')) {
        assert.ok(events.includes('verify') && events.indexOf('publish') > events.indexOf('verify'))
      }
    } else assert.equal(pieces, 0)
  }
}
const refusal = await live('DEEP', { question: '园区停车场春节期间自助洗车的专属折扣码是什么？' })
let deltas = 0
const denied = await readLive(refusal, (name) => {
  if (name === 'delta') deltas++
})
log({ case: 'refusal', outcome: denied.answer.outcome, reason: denied.answer.refusalReason, deltas })
assert.equal(deltas, 0)
assert.equal(denied.answer.answer, null)
const room = await api('conversations', 'learner', { title: '阶段38 流式一致性测试' })
const { conversationId } = await room.json()
assert.ok(conversationId)
const turn = { conversationId, question: prompts[0], requestId: randomUUID() }
const a = await readLive(await live('FAST', turn), () => {})
const b = await readLive(await live('FAST', turn), () => {})
assert.equal(a.answer.messageId, b.answer.messageId)
assert.equal(b.stats.providerChunks, 0)
await assert.rejects(
  readLive(await live('DEEP', turn), () => {}),
  /编号/,
)
const stop = await live('DEEP', { ...turn, requestId: randomUUID(), question: prompts[1] })
let cancellation
await assert.rejects(
  readLive(stop, (name, data) => {
    if (name === 'open')
      cancellation = (async () => {
        const forbidden = await api('answers/cancel', 'curator', { id: data.id })
        assert.equal(forbidden.status, 404)
        const res = await api('answers/cancel', 'learner', { id: data.id })
        assert.equal(res.status, 204)
        return [forbidden.status, res.status]
      })()
  }),
  /不完整|terminated/,
)
const cancellationStatus = await cancellation
const messages = await (await api('conversations/' + conversationId + '/messages', 'learner')).json()
assert.equal(messages.messages.length, 2)
assert.deepEqual(cancellationStatus, [404, 204])
const wrongMode = await live('UNKNOWN', { question: prompts[0] })
assert.equal(wrongMode.status, 400)
const metrics = await api('answers/metrics', 'curator')
assert.equal(metrics.status, 200)
const forbiddenMetrics = await api('answers/metrics', 'learner')
assert.equal(forbiddenMetrics.status, 403)
log({
  case: 'contracts',
  replay: true,
  modeConflict: true,
  cancellationStatus,
  committedMessages: messages.messages.length,
  invalidMode: wrongMode.status,
  metrics: metrics.status,
  deniedMetrics: forbiddenMetrics.status,
})
assert.ok(records.some((r) => r.stats?.thought && !r.stats.fallback && r.stats.reasoningTokens > 0))
assert.ok(records.some((r) => r.mode === 'FAST' && r.stats.providerChunks > 1 && !r.stats.thought))
