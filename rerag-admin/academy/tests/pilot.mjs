// Explicit online test. Run after start.cmd. Archive numerical observations, never evidence or prompts.
import assert from 'node:assert/strict'
import { writeFileSync } from 'node:fs'
import { count, presets } from '../lab.ts'
const url = 'http://127.0.0.1:18180'
const headers = { Origin: url, 'Content-Type': 'application/json', 'X-Rerag-UI': 'course' }
const opts = { question: presets[0], topK: 5, constant: 60, vectors: true, rerank: true, expansion: 'NONE' }
const post = (body) =>
  fetch(url + '/api/v1/lab/study', {
    method: 'POST',
    headers,
    body: JSON.stringify({ ...opts, ...body }),
    signal: AbortSignal.timeout(160000),
  })
for (const invalid of [{ constant: 201 }, { topK: 0 }, { expansion: 'INVALID' }, { question: ' ' }]) {
  const bad = await post(invalid)
  assert.equal(bad.status, 400, 'invalid parameters ' + Object.keys(invalid))
}
for (const [trial, settings] of Object.entries({
  default: {},
  keywords: { vectors: false },
  bypass: { rerank: false },
  rewrite: { expansion: 'REWRITE' },
  cutoff: { topK: 1 },
  constant: { constant: 10 },
  refusal: { question: presets[3] },
  multi: { question: presets[1] },
})) {
  const start = new Date().toISOString()
  const res = await post(settings)
  if (!res.ok) {
    console.log(JSON.stringify({ trial, start, status: res.status }))
    process.exitCode = 1
    continue
  }
  const r = await res.json()
  if (process.env.RERAG_KEEP_LOCAL === 'yes')
    writeFileSync('.m2/reg41/' + trial + '.json', JSON.stringify(r))
  const { response, searches, stages } = r
  const record = {
    trial,
    start,
    status: res.status,
    id: response.traceId,
    ms: r.ms,
    options: r.options,
    stages,
    queries: searches.map((s) => ({
      n: s.rows.length,
      limit: s.limit,
      ms: s.ms,
      vector: s.vectorAvailable,
      rerank: s.rerankStatus,
      top: s.rows.slice(0, 3).map(({ id, lexical, bm25, dense, vectorScore, rrf, fused, ranked }) => ({
        id,
        lexical,
        bm25,
        dense,
        vectorScore,
        rrf,
        fused,
        ranked,
      })),
    })),
    eligible: r.eligible,
    verdicts: r.assessments.map((a) => a.verdict),
    decisions: r.decisions.map((d) => d.action),
    prompts: r.prompts.length,
    usage: count(r),
    verification: r.verification,
    outcome: response.outcome,
    reason: response.refusalReason,
    citations: response.citations.map((c) => c.chunkId + '@' + c.documentVersion),
  }
  console.log(JSON.stringify(record))
  assert.deepEqual(r.options, { ...opts, ...settings })
  assert.equal(response.cached, false)
  assert.equal(stages.at(-1).name, 'finalize')
  assert(!('answerDraft' in response))
  if (response.answer) {
    assert(record.prompts > 0 && record.citations.length > 0)
    assert(r.prompts.every((p) => p.includes(r.options.question)))
    assert(record.citations.every((c) => r.eligible.includes(c)))
  } else assert.equal(record.citations.length, 0)
  for (const s of searches) {
    if (settings.rerank === false) assert.equal(s.rerankStatus, 'SKIPPED')
    if (settings.vectors === false) assert.equal(s.vectorAvailable, false)
    assert(s.limit <= r.options.topK)
    for (const row of s.rows) {
      assert(!row.ranked || row.ranked <= s.limit)
      if (s.vectorAvailable)
        assert(
          Math.abs(
            row.rrf -
              [row.lexical, row.dense].reduce((v, n) => (n ? v + 1 / (n + r.options.constant) : v), 0),
          ) < 1e-10,
        )
    }
  }
}
