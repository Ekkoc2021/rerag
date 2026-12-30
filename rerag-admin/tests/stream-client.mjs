// Run against the loopback pilot only. Read test identities from stdin and emit no response text.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const users = Object.fromEntries(
  readFileSync(0, 'utf8')
    .trim()
    .split(/\r?\n/)
    .map((l) => l.split('=')),
)
const pilotPort = Number(process.env.RERAG_STREAM_PORT || 18080)
export async function api(path, actor, body, headers = {}, port = pilotPort) {
  assert.ok([18080, 19089, 19090, 19091, 19092, 19093, 19094].includes(port))
  assert.ok(users[actor])
  if (process.env.RERAG_STREAM_ON_HOST === '1') {
    assert.ok(port >= 19089)
    port -= 1000
  }
  return fetch('http://127.0.0.1:' + port + '/api/v1/' + path, {
    method: body ? 'POST' : 'GET',
    headers: {
      'Content-Type': 'application/json',
      'X-User-Id': actor,
      Authorization: 'Bearer ' + users[actor],
      ...headers,
    },
    body: body && JSON.stringify(body),
    signal: AbortSignal.timeout(155000),
    redirect: 'error',
  })
}
export const live = (mode, body, actor = 'learner', port = pilotPort) =>
  api(
    'answers/stream',
    actor,
    body,
    {
      Accept: 'text/event-stream',
      'X-Rerag-Mode': mode,
    },
    port,
  )
