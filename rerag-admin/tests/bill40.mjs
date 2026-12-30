// Pilot only. Never fetch a credential or return raw provider identifiers to the workstation.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { api } from './stream-client.mjs'

assert.equal(process.env.RERAG_STREAM_ON_HOST, '1')
assert.equal(process.env.RERAG_STREAM_PORT, '19092')
const path = 'answers/reconciliation'
const log = (row) => console.log(JSON.stringify(row))
async function summary(step) {
  const res = await api(path, 'curator')
  assert.equal(res.status, 200)
  const { internal, checks, totals } = await res.json()
  const states = Object.fromEntries(checks.map(({ state, n }) => [state, n]))
  log({ step, internal, states, totals })
  return states
}
const previous = await summary('before')
if (process.argv[2] === '--summary') process.exit(0)
assert.equal(process.argv[2], '--fixture')
const node = ['a', 'b'].find((n) => {
  const role = execFileSync(
    'sudo',
    [
      '-n',
      'docker',
      'exec',
      'rerag40-pg-' + n,
      'psql',
      '-XAt',
      '-U',
      'postgres',
      '-d',
      'rerag_demo',
      '-c',
      'select pg_is_in_recovery()',
    ],
    { encoding: 'utf8' },
  )
  return role.trim() === 'f'
})
assert.ok(node)
function query(sql) {
  return execFileSync(
    'sudo',
    [
      '-n',
      'docker',
      'exec',
      '-i',
      'rerag40-pg-' + node,
      'psql',
      '-XAtq',
      '-v',
      'ON_ERROR_STOP=1',
      '-U',
      'postgres',
      '-d',
      'rerag_demo',
    ],
    { input: sql, encoding: 'utf8' },
  )
}
// Synthetic import contract based on two actual receipts. No claim of an independent vendor statement.
const rows = JSON.parse(
  query(`select json_agg(s) from (
  select response_id as id, model,input,output,reasoning from live_generation g
  where complete and tracked and response_id is not null and route='MAX'
    and not exists(select 1 from live_bill b where b.provider_id=g.response_id)
  order by created desc limit 2) s;`),
)
assert.equal(rows.length, 2)
const reference = 'drill-' + randomUUID()
const lines = [
  { ...rows[0], currency: 'CNY', amount: 0.01001 },
  { ...rows[1], output: rows[1].output + 1, currency: 'CNY', amount: 0.00999 },
  { id: 'unknown-' + randomUUID(), model: 'fixture', input: 10, output: 3, currency: 'USD', amount: 0.001 },
]
const post = (values, who = 'curator') => api(path, who, { reference, lines: values })
const denied = [(await api(path, 'learner')).status, (await post(lines, 'learner')).status]
assert.deepEqual(denied, [403, 403])
try {
  const invalid = (await post([{ ...lines[0], reasoning: -1 }])).status
  const first = await post(lines)
  assert.equal(first.status, 200)
  const added = await first.json()
  const repeated = await (await post(lines)).json()
  const conflict = await post([
    { ...lines[2], id: '000-' + randomUUID() },
    { ...lines[0], input: 0 },
  ])
  log({ step: 'fixture', added, repeated, conflict: conflict.status, denied, invalid })
  assert.equal(invalid, 400)
  assert.equal(conflict.status, 409)
  assert.equal(added.added, 3)
  assert.equal(repeated.duplicates, 3)
  assert.equal(Number(query("select count(*) from live_bill where reference='" + reference + "';")), 3)
  const result = await summary('during')
  for (const state of ['MATCH', 'DIFFERENCE', 'BILL_ONLY'])
    assert.equal(result[state], (previous[state] ?? 0) + 1)
} finally {
  // Remove only this generated UUID, never an operator-supplied batch.
  query("delete from live_bill where reference='" + reference + "';")
}
assert.deepEqual(await summary('restored'), previous)
