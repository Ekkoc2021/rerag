// With desktop stopped, from the repository root: node rerag-admin/academy/tests/offline.mjs
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { setTimeout as delay } from 'node:timers/promises'
const server = spawn(process.execPath, ['scripts/start-ui.mjs', '--learn', '--offline'], {
  stdio: ['ignore', 'pipe', 'inherit'],
  windowsHide: true,
})
let output = ''
server.stdout.setEncoding('utf8').on('data', (chunk) => (output += chunk))
try {
  for (let i = 0; i < 80 && !output.includes('/learn/') && server.exitCode === null; i++) await delay(150)
  assert(output.includes('/learn/'), 'offline server did not start, check port 18180')
  const home = 'http://127.0.0.1:18180'
  for (const file of ['', 'status', 'library', 'fig010.svg']) {
    const result = await fetch(home + '/learn/' + file)
    assert.equal(result.status, 200)
    if (file === 'status') assert((await result.json()).offline)
  }
  const guide = await fetch(home + '/learn/kafka-cluster.html')
  assert.equal(guide.status, 200)
  assert.match(guide.headers.get('content-security-policy'), /default-src 'none'/)
  assert.match(guide.headers.get('content-security-policy'), /frame-ancestors 'self'/)
  assert.match(await guide.text(), /rerag.ingestion.v1/)
  for (const route of [
    '/learn/kafka-optional.md',
    '/api/v1/answers',
    '/api/v1/lab/study',
    '/admin/index.html',
    '/learn/.env',
    '/learn/assets/index.js.map',
    '/learn/..%2fdocs%2fknowledge',
  ]) {
    const result = await fetch(home + route, { redirect: 'error' })
    assert.equal(result.status, 404, route)
  }
  assert.equal(
    (await fetch(home + '/learn/library', { headers: { Origin: 'https://example.org' } })).status,
    403,
  )
  console.log('PASS · offline course, asset boundaries and blocked online routes')
} finally {
  if (server.exitCode === null) {
    const closed = once(server, 'exit')
    server.kill('SIGTERM')
    await closed
  }
}
