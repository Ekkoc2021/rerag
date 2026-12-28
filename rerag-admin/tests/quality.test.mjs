import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  failureLabel,
  joint,
  gateReports,
  blockers,
  demoCases,
  jsonLines,
  parseCases,
  pct,
  resultRows,
  verdict,
  match,
} from '../src/quality.ts'

test('盲测题与开发集无重复编号或相同问句', () => {
  const read = (name) =>
    parseCases(readFileSync(new URL('../../evaluation/lab/' + name, import.meta.url), 'utf8'))
  const dev = read('cases.jsonl')
  const blind = read('holdout-v1.jsonl')
  assert.equal(blind.length, 24)
  assert.equal(blind.filter((r) => r.refuse).length, 5)
  for (const key of ['question', 'id']) {
    const normalize = (e) => e[key].normalize('NFKC').replace(/\s/g, '').toLowerCase()
    // X04/N07 intentionally ask the same question with different grants in the development set.
    const previous = new Set(dev.map(normalize))
    assert.equal(new Set(blind.map(normalize)).size, blind.length)
    assert.ok(blind.every((e) => !previous.has(normalize(e))))
  }
})
test('保留历史规则成绩，语义失败和缺失回执进入待复核', () => {
  const item = demoCases()[0]
  assert.ok(joint({ passed: true }))
  const wrong = { passed: true, judgment: { passed: false, correctness: 0 } }
  assert.equal(failureLabel(item, wrong), '语义未通过')
  assert.equal(
    failureLabel(item, { passed: true, judgment: { passed: false, correctness: null } }),
    '裁判不可用',
  )
  assert.equal(joint({ passed: false, judgment: { passed: true } }), false)
})

test('等价证据与文档绑定，不能用重复、未知或空白短句', () => {
  const row = demoCases()[0]
  const read = (equivalents) => parseCases(jsonLines([{ ...row, equivalents }]))
  const valid = { branch: ['另一条有效证据'] }
  assert.deepEqual(read(valid)[0].equivalents, valid)
  for (const invalid of [
    { unknown: ['另一条有效证据'] },
    { branch: ['30 GEL'] },
    { branch: [] },
    { branch: ['     '] },
  ])
    assert.throws(() => read(invalid))
})
test('历史开发题可导入，保留证据、时点与权限', () => {
  const original = readFileSync(new URL('../../evaluation/lab/cases.jsonl', import.meta.url), 'utf8')
  const items = parseCases(original)
  assert.equal(items.length, 60)
  assert.equal(items.filter((c) => c.refuse).length, 8)
  assert.deepEqual(parseCases(jsonLines(items)), items)
  assert.deepEqual(parseCases(JSON.stringify(demoCases())), demoCases())
})
test('导入时拒绝重复编号、空题和混合标签', () => {
  const item = demoCases()[0]
  for (const raw of [
    'oops',
    '[]',
    jsonLines([item, item]),
    jsonLines([{ ...item, refuse: 'NO_EVIDENCE' }]),
    jsonLines([{ id: 'X', question: 'hi' }]),
  ])
    assert.throws(() => parseCases(raw))
})
test('复核、自动失败与知识过期独立阻止发布', () => {
  const run = { status: 'COMPLETE', summary: { blockers: [] }, issues: 0, stale: false }
  assert.equal(verdict(run), '已通过')
  assert.equal(verdict({ ...run, stale: true }), '未通过')
  assert.equal(verdict({ ...run, issues: 2 }), '未通过')
  assert.equal(blockers({ ...run, issues: 1, summary: { blockers: ['退步'] } }).length, 2)
  assert.equal(pct(0, 0), '—')
})
test('区分核验失败、拒答与证据覆盖', () => {
  assert.equal(failureLabel({}, { reason: 'VERIFICATION_FAILED' }), '生成核验失败')
  assert.equal(failureLabel({ refuse: 'NO_EVIDENCE' }, {}), '拒答不符')
  assert.equal(failureLabel({}, { missing: ['x'] }), '引用未覆盖')
})
test('门禁同时匹配智能体、数据版本及对照', () => {
  const gate = { agent: 'qa', dataset: 'D', baseline: 'x@2' }
  const run = { candidate: 'qa@1', dataset: 'D', baseline: 'x@2' }
  assert.ok(match(gate, run))
  assert.deepEqual(
    [
      ...gateReports(
        [gate],
        [
          { ...run, id: 'cancelled' },
          { ...run, id: 'older' },
        ],
      ),
    ],
    ['cancelled'],
  )
  for (const diff of [{ candidate: 'qb@1' }, { dataset: 'D2' }, { baseline: null }])
    assert.ok(!match(gate, { ...run, ...diff }))
})
test('结果乱序时按题目和完整版本进行配对，未完成不计作退步', () => {
  const run = { candidate: 'v@2', baseline: 'v@1' }
  const report = {
    run,
    suite: { cases: demoCases() },
    results: [
      { example: 'B01', ref: 'v@1', passed: true },
      { example: 'B04', ref: 'v@1', passed: true },
      { example: 'B01', ref: 'v@2', passed: false, missing: ['price'] },
    ],
    reviews: [
      { example: 'B01', version: 2 },
      { example: 'B01', version: 1 },
    ],
  }
  const rows = resultRows(report)
  assert.equal(rows[0].delta, '退步')
  assert.equal(rows[0].review.version, 2)
  assert.equal(rows[1].delta, '')
})
