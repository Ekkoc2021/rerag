// Run only on node B with the 600 ms drill budget. No request can alter the limit.
import assert from 'node:assert/strict'
import { live } from './stream-client.mjs'
import { readLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'
let limited = false
for (let i = 0; i < 3; i++) {
  const events = []
  const response = await live(
    'MAX',
    { question: '按课程资料，对比混合检索与重排的作用。两者分别解决哪种检索问题？' },
    'learner',
    19091,
  )
  assert.equal(response.headers.get('x-rerag-node'), 'b')
  const { answer, stats } = await readLive(response, (name, data) => {
    if (name === 'stage') events.push(data.stage)
  })
  console.log(
    JSON.stringify({
      i,
      events,
      stats,
      citations: answer.citations.length,
      outcome: answer.outcome,
      reason: answer.refusalReason,
      degraded: answer.degraded,
    }),
  )
  if (stats.missingReceipt) assert.ok(stats.attempts.some((a) => !a.complete) || stats.fallback)
  if (stats.reduced || stats.fallback) limited = true
  if (answer.answer) {
    assert.ok(answer.citations.length)
    assert.ok(events.includes('verify') && events.indexOf('verify') < events.indexOf('publish'))
  } else assert.ok(!events.includes('publish'))
}
assert.ok(limited)
