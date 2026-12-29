import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { canRelease, evidencePool } from '../src/feedback.ts'

const read = (file) =>
  readFileSync(new URL('../../evaluation/feedback37/' + file, import.meta.url), 'utf8').trim()
const json = (file) => JSON.parse(read(file + '.json'))
const rows = (file) =>
  read(file + '.jsonl')
    .split(/\r?\n/)
    .map((s) => JSON.parse(s))
const { run, results } = json('paired')

test('同一片段按版本区分，优先使用后台可校验的最新补查摘录', () => {
  const hit = { chunk: 'guide:a', version: 1, text: '现场' }
  const other = { ...hit, version: 2 }
  const extra = { ...hit, text: '补查' }
  assert.deepEqual(
    evidencePool({ replay: { searches: [{ hits: [hit, other] }], citations: [hit] }, supplement: [extra] }),
    [extra, other],
  )
  assert.deepEqual(evidencePool({ replay: null, supplement: [] }), [])
})
test('过期、人工异议、性能门禁、服务降级与回退均禁止灰度', () => {
  assert.equal(canRelease(run), true)
  for (const patch of [{ stale: true }, { issues: 1 }, { status: 'CANCELLED' }, { summary: null }])
    assert.equal(canRelease({ ...run, ...patch }), false)
  for (const patch of [
    { regressions: ['x'] },
    { blockers: ['P95'] },
    { candidate: { degraded: 1 } },
    { baseline: null },
  ])
    assert.equal(canRelease({ ...run, summary: { ...run.summary, ...patch } }), false)
})
test('逐题复算真实双版本结果、分位数与增益清单', () => {
  const cases = json('cases'),
    questions = rows('regression')
  assert.deepEqual(
    cases.map((c) => c.example),
    questions.map((e) => e.id),
  )
  assert.equal(results.length, questions.length * 2)
  for (const side of ['baseline', 'candidate']) {
    const r = results.filter((t) => t.ref === run[side])
    const m = run.summary[side]
    assert.deepEqual(new Set(r.map((t) => t.example)), new Set(questions.map((e) => e.id)))
    assert.equal(m.passed, r.filter((t) => t.passed).length)
    assert.equal(m.covered, r.filter((t) => !t.missing.length).length)
    const times = r.map((t) => t.ms).sort((a, b) => a - b)
    for (const p of [50, 95]) assert.equal(m['p' + p], times[Math.ceil((times.length * p) / 100) - 1])
    assert.equal(
      m.tokens,
      r.flatMap((t) => Object.values(t.usage)).reduce((s, u) => s + u.input + u.output, 0),
    )
  }
  const gained = questions.filter((q) => {
    const passed = (side) => results.find((t) => t.example === q.id && t.ref === run[side]).passed
    return passed('candidate') && !passed('baseline')
  })
  assert.deepEqual(
    run.summary.gains,
    gained.map((e) => e.id),
  )
  assert.deepEqual(
    json('rollout').map((r) => r.agent),
    [run.candidate, run.baseline, run.candidate, run.baseline],
  )
})
test('训练文件逐条核对来源，拒绝混入未审核的答案和伪造负例', () => {
  const labels = new Map(rows('regression').map((item) => [item.question, item]))
  assert.equal(labels.size, 8)
  assert.equal(rows('sft').length, 8)
  for (const {
    messages: [u, a],
  } of rows('sft'))
    assert.equal(a.content, labels.get(u.content).answer)
  assert.equal(rows('dpo').length, 2)
  for (const { prompt, chosen, rejected } of rows('dpo')) {
    assert.equal(chosen, labels.get(prompt).answer)
    const original = json('cases').find((c) => c.question === prompt)
    assert.equal(original.testVote.positive, false)
    assert.equal(rejected, original.answer)
    assert.notEqual(chosen, rejected)
  }
  const pairs = []
  for (const { query, pos, neg } of rows('embedding')) {
    assert.ok(pos.length && neg.length)
    assert.ok(pos.every((t) => !neg.includes(t)))
    assert.ok(Object.values(labels.get(query).evidence).every((e) => pos.some((t) => t.includes(e))))
    for (const passage of pos) pairs.push({ query, passage, label: 1 })
    for (const passage of neg) pairs.push({ query, passage, label: 0 })
  }
  assert.equal(pairs.length, 10)
  assert.deepEqual(rows('reranker'), pairs)
})
