// Only loopback pilot endpoints are accepted. Test identities arrive on stdin.
import { live } from './stream-client.mjs'
import { readLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'
import { setTimeout as sleep } from 'node:timers/promises'
import { appendFileSync, writeFileSync } from 'node:fs'

const [profile, file, duration = '20'] = process.argv.slice(2)
const minutes = Number(duration)
const prompts = [
  '按基础篇，HyDE 用什么内容做向量检索？',
  '按课程资料，对比混合检索与重排的作用。两者分别解决哪种检索问题？',
  '整体设计中，长短查询的稀疏与稠密权重怎么调整？',
]
if (
  !['burst', 'soak', 'max'].includes(profile) ||
  !Number.isInteger(minutes) ||
  minutes < 1 ||
  minutes > 120
)
  throw Error('Expected burst, max or soak FILE [1..120 minutes]')
writeFileSync(file, '', { flag: 'wx' })
const start = performance.now()
const elapsed = () => Math.round(performance.now() - start)
const log = (item) => appendFileSync(file, JSON.stringify(item) + '\n')
log({ type: 'start', profile, utc: new Date().toISOString(), minutes: profile === 'soak' ? minutes : 0 })
const warm = '2026-06-01T02:03:00Z'
let started = 0,
  active = 0,
  peak = 0
async function run(batch, lane, kind, i = 0, mode = 'FAST') {
  const row = {
    type: 'request',
    n: ++started,
    batch,
    lane,
    kind,
    i,
    mode,
    start: elapsed(),
    stages: [],
    pieces: 0,
    pings: 0,
  }
  active++
  peak = Math.max(peak, active)
  let last = row.start
  try {
    const body = { question: prompts[i], dimensions: {}, ...(kind === 'warm' ? { asOf: warm } : {}) }
    const response = await live(mode, body)
    row.status = response.status
    row.node = response.headers.get('x-rerag-node')
    row.gateway = response.headers.get('x-rerag-gateway')
    if (!response.ok) {
      row.retry = response.headers.get('retry-after')
      await response.body?.cancel()
      return
    }
    const result = await readLive(response, (name, data) => {
      const t = elapsed()
      row.first ??= t - row.start
      row.maxGap = Math.max(row.maxGap || 0, t - last)
      last = t
      if (name === 'ping') row.pings++
      if (name === 'stage') row.stages.push(data.stage)
      if (name === 'delta') {
        row.delta ??= t - row.start
        row.pieces++
      }
    })
    const { answer: a, stats: s } = result
    const checks = [/假设|假想|虚拟|生成.*回答/, /重排|排序|重排序|rerank/i, /权重|稀疏|稠密/]
    Object.assign(row, {
      cached: a.cached,
      degraded: a.degraded,
      outcome: a.outcome,
      reason: a.refusalReason,
      citations: a.citations.length,
      ok:
        a.outcome === 'ANSWER_READY' &&
        a.citations.length > 0 &&
        row.pieces > 0 &&
        s.mode === mode &&
        checks[i].test(a.answer),
      stats: s,
    })
  } catch (e) {
    row.error = ['AbortError', 'TimeoutError', 'SyntaxError'].includes(e.name)
      ? e.name
      : 'transport_or_protocol'
  } finally {
    active--
    row.ms = elapsed() - row.start
    log(row)
  }
}
async function wave(batch, width, fresh) {
  const tasks = Array.from({ length: width }, (_, k) => run(batch, k, k < fresh ? 'fresh' : 'warm'))
  await Promise.all(tasks)
}
if (profile === 'burst') {
  await run(-1, 0, 'warm')
  for (const [batch, width] of [12, 24, 32].entries()) {
    await wave(batch, width, Math.min(width, 16))
    await sleep(1200)
  }
} else if (profile === 'max') {
  for (let i = 0; i < 6; i++) await run(i, 0, 'fresh', 1, 'MAX')
} else {
  await run(-1, 0, 'warm')
  const t0 = elapsed(),
    tasks = []
  for (let b = 0; b < minutes * 4; b++) {
    const due = t0 + b * 15000
    await sleep(Math.max(0, due - elapsed()))
    if (elapsed() - due > 1000 || active > 20) {
      log({ type: 'missed', batch: b, late: elapsed() - due, active })
      continue
    }
    const more = b % 12 === 0 ? 'MAX' : b % 4 === 0 ? 'DEEP' : 'FAST'
    tasks.push(wave(b, 11, 1), run(b, 11, 'fresh', more === 'FAST' ? 0 : 1, more))
  }
  await sleep(Math.max(0, t0 + minutes * 60000 - elapsed()))
  await Promise.all(tasks)
}
log({ type: 'end', requests: started, peak, elapsed: elapsed(), utc: new Date().toISOString() })
console.log(profile, 'requests', started, 'peak offered', peak, 'elapsed', elapsed())
