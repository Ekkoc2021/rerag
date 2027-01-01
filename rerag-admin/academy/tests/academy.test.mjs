import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, mkdtempSync, writeFileSync, cpSync, mkdirSync } from 'node:fs'
import { useProjectTemp } from './project-temp.mjs'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'
import { days, phases } from '../plan.ts'
import { assess, challenge } from '../quiz.ts'
import { count, changes } from '../lab.ts'
import { parse } from '../reader.ts'
import { library, diagrams } from '../../../scripts/academy/library.mjs'
import { exercise } from '../../../scripts/academy/worksheets.mjs'
import { states, findJava, root } from '../../../scripts/academy/runtime.mjs'
const scratch = useProjectTemp()
const l = library()
test('60 unique lessons, each linked to a case, theory, source, project and oral exam', () => {
  assert.equal(new Set(days.map((d) => d.title)).size, 60)
  assert.equal(new Set(days.map((d) => d.phase)).size, phases.length)
  for (const d of days) {
    for (const key of ['theory', 'source', 'story']) assert(l.books.some((b) => b.id === key + d[key]))
    assert(l.cases.some((c) => c.id === d.caseId))
    assert(l.questions.some((q) => q.id === d.question))
    assert(d.task.length >= 20 && d.check.length >= 12 && d.idea.length >= 24, d.title)
  }
  assert.equal(l.cases.length, 30)
  assert.equal(l.cases.filter((c) => c.rank).length, 10)
  assert(l.cases.every((c) => c.status === 200))
})
test('course diagrams and aligned source anchors point at non-empty lines', () => {
  const figures = diagrams()
  const anchors = l.books.flatMap((b) => b.anchors)
  assert.equal(l.books.filter(b => b.kind === 'source').flatMap(b => b.anchors).length, 86)
  const stack = l.books.filter(b => b.kind === 'stack')
  assert.equal(stack.length, 18)
  assert.equal(stack.flatMap(b => b.anchors).length, 60)
  assert.equal(l.exercises.filter(e => e.task).length,18)
  for (const b of stack) {
    assert(b.anchors.length >= 2, b.title)
    assert(b.body.includes('独立编码') && b.body.includes('追问'), b.title)
  }
  for (const a of anchors) {
    const line = readFileSync(join(root, a.file), 'utf8').replaceAll('\r', '').split('\n')[a.at - 1]
    assert(line?.trim(), a.label)
    assert.equal(a.lines[a.at - a.from], line)
  }
  for (const b of l.books.filter((b) => b.kind === 'theory')) {
    const diagrams = parse(b.body).filter((i) => i.diagram !== undefined)
    assert.equal(diagrams.length, 2)
    for (const d of diagrams)
      assert(figures.get('/learn/fig' + b.num + d.diagram + '.svg')?.endsWith('</svg>'))
  }
})
test('150 two-part questions and 30 transfer quizzes with actionable correction', () => {
  assert.equal(l.questions.length, 150)
  assert.equal(new Set(l.questions.map((q) => q.group)).size, 30)
  for (const q of l.questions) {
    assert(
      q.answer &&
        q.follow &&
        q.reference &&
        q.incident &&
        l.books.some((b) => b.id === 'source' + q.source),
    )
    const c = challenge(q.group, q.id)
    assert(c.choices.includes(c.correct) && c.reason && new Set(c.choices).size === 2)
  }
  assert.equal(assess([true, true, true], false), 1)
  assert.equal(assess([true, false, true], true), 2)
})
test('incomplete model receipts never masquerade as a complete total', () => {
  assert.deepEqual(
    count({
      usage: [
        { input: 8, output: null },
        { input: 3, output: 4 },
      ],
    }),
    { input: 11, output: 4, total: 15, missing: 1 },
  )
  assert.deepEqual(changes({ question: 'Q', vectors: true }, { question: 'Q', vectors: false }), [
    'vectors',
  ])
})
test('snapshot distinguishes missing, running and healthy states', () => {
  const snapshot = states('CHECK /rerag40-app-a running healthy\nCHECK /rerag40-edge-b running unknown')
  assert.equal(snapshot[0].state, '健康')
  assert.equal(snapshot[1].state, '待检查')
  assert.equal(snapshot.find((s) => s.name === '网关 B').state, '运行中')
})
test('every starter has a TODO and a runnable independent solution', () => {
  assert.throws(() => exercise('../README'))
  const java = findJava()
  assert(java, 'Set RERAG_JAVA_HOME to JDK 21')
  const folder = mkdtempSync(join(scratch, 'rerag-workbook-'))
  const paths = []
  for (const { id, starter, name, solution } of l.exercises) {
    assert(starter.includes('throw new UnsupportedOperationException("TODO'))
    assert(!solution.includes('UnsupportedOperationException'))
    const path = join(folder, name)
    writeFileSync(path, solution)
    paths.push(path)
    assert(solution.includes('PASS ' + id))
  }
  const javac = java.replace(/java(.exe)?$/, 'javac$1')
  const compile = spawnSync(javac, ['-encoding', 'UTF-8', ...paths], {
    cwd: folder,
    encoding: 'utf8',
    windowsHide: true,
  })
  assert.equal(compile.status, 0, compile.stderr)
  for (const { name, id } of l.exercises) {
    const r = spawnSync(java, ['-cp', folder, name.slice(0, -5)], { encoding: 'utf8', windowsHide: true })
    assert.equal(r.status, 0, r.stderr)
    assert.equal(r.stdout.trim(), 'PASS ' + id)
  }
})
test('redacted pilot data can independently reproduce RRF and citation subsets', () => {
  const report = readFileSync(join(root, 'evaluation/lab/reports/s41/trials.jsonl'), 'utf8')
  const trials = report
    .trim()
    .split('\n')
    .map((s) => JSON.parse(s))
  assert.equal(new Set(trials.map((t) => t.id)).size, 8)
  assert(trials.some((t) => t.verification === 'CHINESE_QUANTITY'))
  assert(trials.some((t) => t.reason === 'NO_EVIDENCE' && t.prompts === 0))
  for (const t of trials) {
    assert.equal(t.status, 200)
    assert(t.citations.every((c) => t.eligible.includes(c)))
    assert(t.stages.at(-1).atMs <= t.ms)
    for (const s of t.queries)
      for (const row of s.top) {
        if (!s.vector) {
          assert.equal(row.rrf, null)
          continue
        }
        const score = [row.dense, row.lexical].reduce(
          (sum, n) => (n ? sum + 1 / (n + t.options.constant) : sum),
          0,
        )
        assert(Math.abs(score - row.rrf) < 1e-10)
      }
  }
})

test('personal practice fails on TODO, keeps existing work and invalidates stale PASS', () => {
  const folder = mkdtempSync(join(scratch, 'rerag-exercise-'))
  const cli = join(folder, 'scripts/academy/practice.mjs')
  cpSync(join(root, 'scripts/academy'), join(folder, 'scripts/academy'), { recursive: true })
  mkdirSync(join(folder, 'docs/backend28'), { recursive: true })
  cpSync(join(root, 'docs/backend28/OperatorLab.java'), join(folder, 'docs/backend28/OperatorLab.java'))
  const run = (action) =>
    spawnSync(process.execPath, [cli, action, '07'], { encoding: 'utf8', cwd: folder, windowsHide: true })
  assert.equal(run('init').status, 0)
  assert.notEqual(run('test').status, 0)
  const file = join(folder, '.m2/academy/Practice07.java')
  const { solution } = exercise('07')
  writeFileSync(file, solution)
  assert.notEqual(run('init').status, 0)
  assert.equal(readFileSync(file, 'utf8'), solution)
  assert.equal(run('test').status, 0)
  const state = () =>
    spawnSync(
      process.execPath,
      [
        '--input-type=module',
        '-e',
        "import {statuses} from './scripts/academy/worksheets.mjs';console.log(statuses()['07'])",
      ],
      { encoding: 'utf8', cwd: folder, windowsHide: true },
    ).stdout.trim()
  assert.equal(state(), '已通过')
  writeFileSync(file, solution + '\n')
  assert.equal(state(), '待验证')
})
test('the route covers all numbered story lessons including new releases', () => {
  const ids = new Set(days.flatMap((d) => [d.story, ...d.further]))
  assert.deepEqual(
    [...ids].sort(),
    l.books
      .filter((b) => b.kind === 'story')
      .map((b) => b.num)
      .sort(),
  )
})
import { design, requirements } from '../design.ts'
test('all 48 decision combinations stop on missing permission, source or conflict', () => {
  for (const { kind } of requirements)
    for (let mask = 0; mask < 16; mask++) {
      const [allowed, ready, conflict, generated] = [1, 2, 4, 8].map((x) => !!(mask & x))
      const stages = design(kind, allowed, ready, conflict, generated)
      assert.equal(stages.at(-1).name === '交付', allowed && ready && !conflict)
      if (!allowed) assert.equal(stages.length, 1)
      assert.equal(
        stages.some((s) => s.name === '生成说明'),
        allowed && ready && !conflict && generated && kind !== 'order',
      )
    }
})
import { exactSet, assess as circuitScore, readEvents } from '../circuit.ts'
test('circuit diagnosis distinguishes fact, document version, correct refusal and broken stream', () => {
  assert.equal(exactSet([1, 0], [0, 1]), true)
  assert.equal(exactSet([0], [0, 1]), false)
  const a = {
    outcome: 'ANSWER_READY',
    answer: '三十分钟[1]',
    citations: [{ chunkId: 'x:33', documentVersion: 1, text: '三十分钟' }],
  }
  const s =
    'event: delta\ndata: ' +
    JSON.stringify({ text: a.answer }) +
    '\n\nevent: final\ndata: ' +
    JSON.stringify({ answer: a }) +
    '\n\n'
  assert.equal(circuitScore(readEvents(s), 'x', ['三十分钟']), true)
  assert.throws(() => readEvents(s.replace('delta', 'status')))
  assert.throws(() => readEvents(''))
  a.citations[0].documentVersion = 2
  assert.equal(circuitScore(a, 'x', ['三十分钟']), false)
  assert.equal(circuitScore(a, 'x', []), false)
  assert.equal(
    circuitScore({ outcome: 'REFUSED', refusalReason: 'NO_EVIDENCE', citations: [] }, 'x', []),
    true,
  )
})
test('the guided walk resolves ten distinct real statements', () => {
  assert.equal(new Set(l.walk.map((x) => x.file + ':' + x.at)).size, 10)
  for (const p of l.walk) assert.ok(p.lines[p.at - p.from].trim() && p.ask && p.note)
})
import { decide } from '../policy.ts'
test('all 2048 workshop combinations require every distinct authorized relation', () => {
  for (let q = 0; q < 32; q++)
    for (let c = 0; c < 64; c++) {
      const selected = (bits, n) => Array.from({ length: n }, (_, i) => i).filter((i) => bits & (1 << i))
      const needed = selected(q, 5)
      const ok =
        q !== 0 && needed.every((i) => [!!(c & 1) !== !!(c & 32), !!(c & 16), false, !!(c & 8), false][i])
      assert.equal(decide(needed, selected(c, 6)).pass, ok)
    }
})
import { drills } from '../incident.ts'
import { quotaError, recoverLive } from '../../../rerag-app/rerag-boot/src/main/resources/static/live.js'
test('each incident has two receipts with the same id and a verifiable first check', () => {
  const report = JSON.parse(readFileSync(join(root, 'rerag-admin/academy/incidents.json'), 'utf8'))
  for (const task of drills) {
    const rows = report.cards[task.id]
    assert.ok(task.options[task.right])
    assert.equal(rows.length, 2)
    assert.ok(rows.every((r) => r.id === task.id && r.trace))
    assert.notEqual(rows[0].trace, rows[1].trace)
  }
})
test('the stream does not replay a quota denial or silently wait', async () => {
  assert.equal(quotaError('0').retrySeconds, 1)
  assert.equal(quotaError('NaN').retrySeconds, 2)
  let calls = 0
  await assert.rejects(
    () =>
      recoverLive(
        { conversationId: 'one', requestId: 'one' },
        null,
        async () => {
          calls++
          throw quotaError('17')
        },
        () => {},
      ),
    /17 秒/,
  )
  assert.equal(calls, 1)
})
import { bank, defenses, draw, timeLeft } from '../defense.ts'
test('blind exam samples without replacement, preserves answer keys, stops at deadline', () => {
  const pool = [...bank(l.questions), ...defenses]
  const copy = draw(pool, 200, () => 0.25)
  assert.equal(new Set(copy.map((q) => q.id)).size, 156)
  assert.equal(draw(defenses, 1).length, 1)
  for (const r of copy) {
    assert.ok(r.follow && r.answer && r.reference && r.exam.reason)
    assert.equal(r.exam.choices.filter((v) => v === r.exam.correct).length, 1)
  }
  assert.equal(timeLeft(3000, 1999), 2)
  assert.equal(timeLeft(3000, 2000), 1)
  assert.equal(timeLeft(3000, 3010), 0)
})
import { flow } from '../flow.ts'
test('each of the seven workshop diagrams is traversable and has a terminal', () => {
  for (let i = 54; i <= 60; i++) {
    const book = l.books.find((b) => b.id === 'story' + i)
    const diagram = parse(book.body).find((b) => b.diagram === 0)
    const graph = flow(diagram.value)
    assert.ok(graph, book.id)
    const reached = new Set([graph.start])
    for (const id of reached) for (const edge of graph.edges.get(id) || []) reached.add(edge.to)
    assert.equal(reached.size, graph.nodes.size)
    assert.ok(reached.size > graph.edges.size)
  }
})
