// Replay historical labels through SSE. Course and meeting suites reuse ids, keep sources explicit.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { readLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'
import { live } from './stream-client.mjs'

function cases(path, ids) {
  const location = new URL('../../evaluation/' + path, import.meta.url)
  const rows = readFileSync(location, 'utf8').trim().split(/\r?\n/).map(JSON.parse)
  return ids.map((id) => {
    const matches = rows.filter((r) => r.id === id)
    assert.equal(matches.length, 1, path + ' / ' + id)
    return matches[0]
  })
}

const selected = [
  ...cases('lab/cases.jsonl', ['M01', 'M02', 'X04']),
  ...cases('lab/holdout-v2.jsonl', ['J12']),
  ...cases('meeting/suite.jsonl', ['C06', 'N02']),
]
for (const row of selected) {
  const actor = row.actor || (row.id === 'X04' ? 'supervisor' : 'learner')
  const response = await live(
    'FAST',
    {
      question: row.question,
      dimensions: row.dimensions || {},
      asOf: row.asOf || '2026-06-01T00:00:00Z',
    },
    actor,
  )
  assert.equal(response.status, 200)
  const events = []
  const { answer, stats } = await readLive(response, (name, data) => {
    if (name === 'stage') events.push(data.stage)
  })
  const missing = Object.entries(row.evidence || {})
    .filter(
      ([doc, span]) =>
        !answer.citations.some(
          (c) => c.chunkId.split(':')[0] === doc && c.documentVersion === 1 && c.text.includes(span),
        ),
    )
    .map(([doc]) => doc)
  const ok = row.refuse
    ? answer.outcome === 'REFUSED' &&
      answer.refusalReason === row.refuse &&
      !answer.answer &&
      !answer.citations.length
    : answer.outcome === 'ANSWER_READY' &&
      !missing.length &&
      (row.terms || []).every((t) => answer.answer.includes(t))
  console.log(
    JSON.stringify({
      id: row.id,
      refusal: row.refuse,
      reason: answer.refusalReason,
      ok,
      outcome: answer.outcome,
      degraded: answer.degraded,
      cached: answer.cached,
      missing,
      citations: answer.citations.length,
      events,
      stats,
    }),
  )
  if (!ok || answer.degraded) process.exitCode = 1
}
