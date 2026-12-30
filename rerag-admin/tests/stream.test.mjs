import test from 'node:test'
import assert from 'node:assert/strict'
import { readLive, summary } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'

const open = ['open', { id: 'id' }]
const publish = ['stage', { stage: 'publish' }]
const delta = ['delta', { text: '依据🌊[1]' }]
const final = [
  'final',
  { answer: { outcome: 'ANSWER_READY', answer: delta[1].text, citations: [{}] }, stats: {} },
]
function frames(...events) {
  const s = events
    .map(
      ([kind, data], i) =>
        'id: ' + (i + 1) + '\nevent: ' + kind + '\ndata: ' + JSON.stringify(data) + '\n\n',
    )
    .join('')
  const body = new ReadableStream({
    start(controller) {
      for (const byte of new TextEncoder().encode(s)) controller.enqueue(Uint8Array.of(byte))
      controller.close()
    },
  })
  return new Response(body, { headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' } })
}

test('SSE 跨字节分片保留中文、补充字符以及引用顺序', async () => {
  const seen = []
  const r = await readLive(frames(open, ['ping', {}], publish, delta, final), (name) => seen.push(name))
  assert.equal(r.answer.answer, delta[1].text)
  assert.deepEqual(seen, ['open', 'ping', 'stage', 'delta'])
})

test('缺少放行阶段、截断、重复终帧、正文不一致均报错', async () => {
  for (const sequence of [
    [open, delta, final],
    [open, publish, delta],
    [open, publish, delta, final, final],
    [open, publish, ['delta', { text: 'other' }], final],
    [open, ['stage', { stage: 'missing' }]],
  ])
    await assert.rejects(
      readLive(frames(...sequence), () => {}),
      /不完整/,
    )
})

test('拒答无需正文，错误不显示上游内部文案', async () => {
  const refused = { answer: { outcome: 'REFUSED', answer: null, citations: [] }, stats: {} }
  assert.deepEqual(await readLive(frames(open, ['final', refused]), () => {}), refused)
  await assert.rejects(
    readLive(frames(open, ['fault', { status: 409, detail: 'secret' }]), () => {}),
    /编号/,
  )
  assert.match(summary({ mode: 'DEEP', thought: true, firstDeltaMs: 2010 }), /已思考.*2.01/)
})
