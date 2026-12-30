// Run against the loopback pilot only. Read test identities from stdin and emit no response text.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const users = Object.fromEntries(
  readFileSync(0, 'utf8')
    .trim()
    .split(/\r?\n/)
    .map((l) => l.split('=')),
)
export async function api(path, actor, body, headers = {}) {
  assert.ok(users[actor])
  return fetch('http://127.0.0.1:18080/api/v1/' + path, {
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
export const live = (mode, body, actor = 'learner') =>
  api('answers/stream', actor, body, {
    Accept: 'text/event-stream',
    'X-Rerag-Mode': mode,
  })
