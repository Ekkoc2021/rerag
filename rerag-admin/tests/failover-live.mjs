// Run on the stage-39 host via run-stream39.sh. Stops exactly ONE labelled pilot worker.
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { appendFileSync, writeFileSync } from 'node:fs'
import { createInterface } from 'node:readline'
import { setTimeout as sleep } from 'node:timers/promises'
import { api, live } from './stream-client.mjs'
import { readLive, recoverLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'

const [flag, output] = process.argv.slice(2)
assert.equal(flag, '--pilot-only')
assert.equal(process.env.RERAG_STREAM_PORT, '19089')
writeFileSync(output, '', { flag: 'wx' })
const t0 = performance.now()
const log = (step, row = {}) =>
  appendFileSync(output, JSON.stringify({ step, ms: Math.round(performance.now() - t0), ...row }) + '\n')
const ready = async () => {
  const response = await api('conversations', 'learner', { title: '阶段39 中断恢复演练' })
  assert.ok(response.ok)
  const { conversationId } = await response.json()
  assert.ok(conversationId)
  return {
    conversationId,
    requestId: randomUUID(),
    question: '按课程资料，对比混合检索与重排的作用。两者分别解决哪种检索问题？',
  }
}
async function probe(count) {
  const samples = await Promise.all(
    Array.from({ length: count }, async () => {
      const response = await live('FAST', { question: '按基础篇，HyDE 用什么内容做向量检索？' })
      const { answer } = await readLive(response, () => {})
      assert.ok(answer.outcome === 'ANSWER_READY' && answer.citations.length)
      return response.headers.get('x-rerag-node')
    }),
  )
  return samples
}
assert.equal(process.env.RERAG_STREAM_ON_HOST, '1')
const controller = spawn('bash', ['deploy/lab/fault39.sh', '--pilot-only'], {
  stdio: ['pipe', 'pipe', 'inherit'],
})
controller.stdin.on('error', () => {})
const pipe = createInterface({ input: controller.stdout })[Symbol.asyncIterator]()
const expect = async (value) => assert.equal((await pipe.next()).value, value)
let killed, trigger, source
try {
  await expect('READY')
  const body = await ready()
  const nodes = []
  const stages = []
  let rendered = ''
  const result = await recoverLive(
    body,
    AbortSignal.timeout(90000),
    async (event) => {
      const response = await live('MAX', body)
      source = response.headers.get('x-rerag-node')
      assert.match(source, /^[ab]$/)
      nodes.push(source)
      return readLive(response, event)
    },
    (name, data) => {
      if (name === 'delta') rendered += data.text
      if (name !== 'stage') return
      stages.push(data.stage)
      if (!killed && data.stage === 'generate') {
        killed = source
        trigger = performance.now()
        log('stop_requested', { killed })
        controller.stdin.write('STOP ' + killed + '\n')
      }
      if (data.stage === 'recovering') log('connection_lost', { published: rendered.length })
    },
  )
  assert.ok(killed)
  await expect('STOPPED')
  const survivor = killed === 'a' ? 'b' : 'a'
  log('resumed', {
    nodes,
    stages,
    recovered: result.stats.recovered,
    fromStopMs: Math.round(performance.now() - trigger),
    outcome: result.answer.outcome,
    citations: result.answer.citations.length,
    receiptMissing: result.stats.missingReceipt,
  })
  assert.deepEqual(nodes, [killed, survivor])
  assert.equal(result.stats.recovered, true)
  assert.equal(result.answer.outcome, 'ANSWER_READY')
  assert.equal(result.answer.answer, rendered)
  const replay = await readLive(await live('MAX', body), () => {})
  const history = await (await api('conversations/' + body.conversationId + '/messages', 'learner')).json()
  assert.equal(history.messages.length, 2)
  assert.ok(result.answer.messageId)
  assert.equal(result.answer.messageId, replay.answer.messageId)
  assert.equal(replay.stats.providerChunks, 0)
  log('deduplicated', { messages: history.messages.length, sameId: true, replayChunks: 0 })
  const single = await probe(8)
  log('single_node', { nodes: single })
  assert.ok(single.every((n) => n === survivor))
  controller.stdin.end('RESTORE\n')
  await expect('RESTORED')
  await sleep(2800)
  const pair = await probe(8)
  log('back_in_rotation', { nodes: pair })
  assert.deepEqual([...new Set(pair)].sort(), ['a', 'b'])
  console.log('Recovered one logical turn, survivor and returned node verified')
} finally {
  if (!controller.stdin.writableEnded) controller.stdin.end('RESTORE\n')
}
