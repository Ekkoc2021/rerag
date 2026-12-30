import test from 'node:test'
import assert from 'node:assert/strict'
import {
  readLive,
  recoverLive,
  summary,
} from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'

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

const request = { conversationId: 'room-1', requestId: 'id-1' }

test('流在可信正文前中断，带原编号只恢复一次', async () => {
  let calls = 0
  const stages = []
  const result = await recoverLive(
    request,
    new AbortController().signal,
    (event) => readLive(++calls === 1 ? frames(open) : frames(open, publish, delta, final), event),
    (name, data) => {
      if (name === 'stage') stages.push(data.stage)
    },
  )
  assert.deepEqual(stages, ['recovering', 'publish'])
  assert.equal(result.stats.recovered, true)
  assert.equal(calls, 2)
  let failedAttempts = 0
  await assert.rejects(
    recoverLive(
      request,
      undefined,
      async () => {
        failedAttempts++
        throw Object.assign(Error('bad gateway'), { status: 502 })
      },
      () => {},
    ),
  )
  assert.equal(failedAttempts, 2)
})

test('已显示正文、非幂等、已停止及业务错误不会触发自动重放', async () => {
  for (const [body, aborted, response] of [
    [request, false, frames(open, publish, delta)],
    [{}, false, frames(open)],
    [request, true, frames(open)],
    [request, false, frames(open, ['fault', { status: 503 }])],
    [request, false, frames(open, delta)],
  ]) {
    const ctrl = new AbortController()
    if (aborted) ctrl.abort()
    let attempts = 0
    await assert.rejects(
      recoverLive(
        body,
        ctrl.signal,
        (event) => {
          attempts++
          return readLive(response, event)
        },
        () => {},
      ),
    )
    assert.equal(attempts, 1)
  }
})

test('恢复等待期间停止不会再发一次请求', async () => {
  const ctrl = new AbortController()
  let calls = 0
  await assert.rejects(
    recoverLive(
      request,
      ctrl.signal,
      (event) => {
        calls++
        return readLive(frames(open), event)
      },
      (name) => {
        if (name === 'stage') ctrl.abort()
      },
    ),
    { name: 'AbortError' },
  )
  assert.equal(calls, 1)
})

test('复核细节仅细化已有阶段，不能绕过正式的发布事件', async () => {
  const seen = []
  await readLive(
    frames(open, ['stage', { stage: 'reflect', detail: 'audit' }], publish, delta, final),
    (event, data) => {
      if (event === 'stage') seen.push(data.stage)
    },
  )
  assert.deepEqual(seen, ['audit', 'publish'])
  await assert.rejects(
    readLive(frames(open, ['stage', { stage: 'reflect', detail: 'publish' }], delta, final), () => {}),
  )
})
