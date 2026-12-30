// Fixed-window admission proof. Use a dedicated, otherwise idle pilot identity.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { setTimeout as sleep } from 'node:timers/promises'
import { api } from './stream-client.mjs'

const actor = 'reviewer'
const offset = Date.now() % 60000
if (offset > 38000) await sleep(61500 - offset)
const calls = []
for (let i = 0; i < 122; i++) {
  const node = i % 2 ? 'b' : 'a'
  const reply = await api('iam/me', actor, undefined, {}, node === 'a' ? 19090 : 19091)
  await reply.arrayBuffer()
  calls.push({ node, status: reply.status, backoff: reply.headers.get('retry-after') })
}
const control = await api('answers/cancel', actor, { id: randomUUID() }, {}, 19090)
console.log(JSON.stringify({ calls, unknownTurn: control.status }))
assert.ok(calls.slice(0, 120).every((row) => row.status === 200))
assert.ok(calls.slice(-2).every((row) => row.status === 429 && Number(row.backoff) > 0))
assert.equal(control.status, 404)
