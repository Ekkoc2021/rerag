// Exercise cancellation AFTER a real generation chunk. Do not retain the stream id or answer.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { readLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'
import { api, live } from './stream-client.mjs'

const room = await api('conversations', 'learner', { title: '阶段38 生成中停止' })
const { conversationId } = await room.json()
assert.ok(conversationId)
const response = await live('MAX', {
  conversationId,
  requestId: randomUUID(),
  question: '根据课程，对比混合检索和重排的作用，说明各自解决的检索问题和选型依据。',
})
assert.equal(response.status, 200)
let id, cancellation, at, stoppedAt
let pieces = 0
const events = []
await assert.rejects(
  readLive(response, (name, data) => {
    if (name === 'open') id = data.id
    if (name === 'delta') pieces++
    if (name !== 'stage') return
    events.push(data.stage)
    if (!cancellation && ['thinking', 'draft'].includes(data.stage)) {
      at = performance.now()
      stoppedAt = data.stage
      cancellation = api('answers/cancel', 'learner', { id })
    }
  }),
  /不完整|terminated/,
)
const status = (await cancellation)?.status
const elapsed = Math.round(performance.now() - at)
const closed = await api('answers/cancel', 'learner', { id })
const history = await api('conversations/' + conversationId + '/messages', 'learner')
const messages = (await history.json()).messages.length
console.log(JSON.stringify({ events, stoppedAt, status, elapsed, closed: closed.status, pieces, messages }))
assert.equal(status, 204)
assert.equal(closed.status, 404)
assert.equal(pieces, 0)
assert.equal(messages, 0)
