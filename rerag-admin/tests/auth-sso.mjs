// Local TLS identity provider fixture. No real IdP traffic, no external account or client secret.
import { chromium } from 'playwright-core'
import { createServer } from 'node:https'
import { spawn, execFileSync } from 'node:child_process'
import { generateKeyPairSync, randomBytes, createHash, sign } from 'node:crypto'
import { mkdtempSync, readFileSync, unlinkSync, rmdirSync } from 'node:fs'
import { join, dirname } from 'node:path'
import { setTimeout as sleep } from 'node:timers/promises'
import { once } from 'node:events'
import assert from 'node:assert/strict'
import { root, available, findJava } from '../../scripts/academy/runtime.mjs'

const java = findJava()
const host = '127.0.0.1',
  site = 'https://' + host + ':18097',
  issuer = 'https://' + host + ':18098'
const callback = site + '/api/v1/auth/callback'
const folder = mkdtempSync(join(root, '.m2', 'oidc-'))
const store = join(folder, 'fixture.p12')
const trust = join(folder, 'trust.p12')
const pass = randomBytes(18).toString('hex')
const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 })
const jwk = { ...publicKey.export({ format: 'jwk' }), kid: 'integration', alg: 'RS256', use: 'sig' }
const pack = (o) => Buffer.from(JSON.stringify(o)).toString('base64url')
const client = 'integration-client'
let sso,
  app,
  browser,
  state,
  challenge,
  nonce,
  exchanged = 0
try {
  assert((await available(18097)) && (await available(18098)))
  execFileSync(
    join(dirname(java), process.platform === 'win32' ? 'keytool.exe' : 'keytool'),
    [
      '-genkeypair',
      '-alias',
      'test',
      '-keyalg',
      'RSA',
      '-dname',
      'CN=localhost',
      '-ext',
      'SAN=ip:127.0.0.1',
      '-validity',
      '1',
      '-storetype',
      'PKCS12',
      '-keystore',
      store,
      '-storepass:env',
      'FIXTURE_PASS',
    ],
    { env: { ...process.env, FIXTURE_PASS: pass }, windowsHide: true, stdio: 'pipe' },
  )
  const tool = join(dirname(java), process.platform === 'win32' ? 'keytool.exe' : 'keytool')
  const opts = { env: { ...process.env, FIXTURE_PASS: pass }, windowsHide: true, stdio: 'pipe' }
  const cert = execFileSync(
    tool,
    ['-exportcert', '-alias', 'test', '-keystore', store, '-storepass:env', 'FIXTURE_PASS'],
    opts,
  )
  execFileSync(
    tool,
    ['-importcert', '-alias', 'test', '-noprompt', '-keystore', trust, '-storepass:env', 'FIXTURE_PASS'],
    { ...opts, input: cert },
  )
  sso = createServer({ pfx: readFileSync(store), passphrase: pass }, async (req, res) => {
    const url = new URL(req.url, issuer)
    console.log('Provider', url.pathname)
    if (url.pathname === '/authorize') {
      const params = url.searchParams
      state = params.get('state')
      nonce = params.get('nonce')
      challenge = params.get('code_challenge')
      if (
        !state ||
        !nonce ||
        !challenge ||
        params.get('code_challenge_method') !== 'S256' ||
        params.get('client_id') !== client ||
        params.get('redirect_uri') !== callback
      )
        return res.writeHead(400).end()
      return res.writeHead(302, { Location: callback + '?code=test-code&state=' + state }).end()
    }
    res.setHeader('Content-Type', 'application/json')
    if (url.pathname === '/jwks') return res.end(JSON.stringify({ keys: [jwk] }))
    if (url.pathname === '/token' && req.method === 'POST') {
      let body = ''
      for await (const chunk of req) body += chunk
      const params = new URLSearchParams(body)
      if (
        !challenge ||
        params.get('code') !== 'test-code' ||
        params.get('redirect_uri') !== callback ||
        params.get('client_id') !== client ||
        params.get('grant_type') !== 'authorization_code' ||
        createHash('sha256')
          .update(params.get('code_verifier') || '')
          .digest('base64url') !== challenge
      )
        return res.writeHead(400).end()
      exchanged++
      const now = Math.floor(Date.now() / 1000)
      const data =
        pack({ alg: 'RS256', kid: 'integration' }) +
        '.' +
        pack({
          sub: 'learner',
          tenant: 'primary',
          nonce,
          iss: issuer,
          aud: client,
          iat: now,
          exp: now + 120,
        })
      return res.end(
        JSON.stringify({
          id_token: data + '.' + sign('RSA-SHA256', Buffer.from(data), privateKey).toString('base64url'),
        }),
      )
    }
    res.writeHead(404).end()
  })
  sso.listen(18098, host)
  await once(sso, 'listening')
  const jar = join(root, 'rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar')
  app = spawn(
    java,
    [
      '-Xmx560m',
      '-Djavax.net.ssl.trustStore=' + trust,
      '-Djavax.net.ssl.trustStoreType=PKCS12',
      '-Djavax.net.ssl.trustStorePassword=' + pass,
      '-jar',
      jar,
      '--server.address=' + host,
      '--server.port=18097',
      '--server.ssl.enabled=true',
      '--server.ssl.key-store=' + store,
      '--server.ssl.key-store-type=PKCS12',
      '--rerag.oidc.issuer=' + issuer,
      '--rerag.oidc.jwk-set-uri=' + issuer + '/jwks',
      '--rerag.oidc.audience=api',
      '--rerag.oidc.client-id=' + client,
      '--rerag.oidc.authorization-uri=' + issuer + '/authorize',
      '--rerag.oidc.token-uri=' + issuer + '/token',
      '--rerag.oidc.redirect-uri=' + callback,
    ],
    {
      cwd: root,
      env: { ...process.env, SERVER_SSL_KEY_STORE_PASSWORD: pass },
      stdio: ['ignore', 'pipe', 'pipe'],
      windowsHide: true,
    },
  )
  let output = ''
  for (const source of [app.stdout, app.stderr])
    source.on('data', (buf) => {
      output = (output + buf).slice(-24000)
    })
  app.on('exit', (code) => {
    if (code === 1)
      console.error(
        output
          .replaceAll(pass, '[redacted]')
          .split('\n')
          .filter((line) =>
            /Caused by:|^Error |^Description:|^Parameter |^Your |^Action:|^Field |^Failed |^Property:/.test(
              line,
            ),
          )
          .slice(-8)
          .map((l) => l.slice(0, 225))
          .join('\n'),
      )
  })
  browser = await chromium.launch({
    executablePath: process.env.CHROME_PATH || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',
    headless: true,
  })
  const context = await browser.newContext({ ignoreHTTPSErrors: true })
  const headers = { 'X-Rerag-Browser': '1' }
  const status = async () => context.request.get(site + '/api/v1/auth/status', { headers, timeout: 3000 })
  let ready = false
  for (let i = 0; i < 50; i++) {
    assert.equal(app.exitCode, null, 'Java exited before SSO was ready')
    const r = await status().catch(() => null)
    if (r?.ok()) {
      ready = true
      break
    }
    await sleep(1000)
  }
  assert(ready)
  assert.equal((await (await status()).json()).sso, true)
  const local = await context.request.post(site + '/api/v1/auth/login', {
    headers,
    data: { actor: 'learner', password: 'disabled' },
  })
  assert.equal(local.status(), 403)
  const page = await context.newPage()
  page.setDefaultTimeout(24000)
  page.on('response', (r) => console.log('Browser', new URL(r.url()).pathname, r.status()))
  page.on('pageerror', (e) => console.log('Browser error', e.name))
  await page.goto(site + '/')
  await page.waitForFunction(() => document.querySelector('#health').textContent.includes('登录'))
  await page.locator('#profile').click()
  await page.getByRole('button', { name: '企业单点登录' }).click()
  await page
    .locator('#health.online')
    .waitFor()
    .catch(() => {
      throw Error('SSO failed at ' + new URL(page.url()).pathname)
    })
  assert.equal((await (await status()).json()).actor, 'learner')
  const replay = await context.request.get(callback + '?code=test-code&state=' + state, { maxRedirects: 0 })
  assert.equal(replay.status(), 401)
  assert.equal(exchanged, 1)
  const cookie = (await context.cookies()).find((c) => c.name.startsWith('__Secure-rerag_session_'))
  assert(cookie?.secure && cookie.httpOnly && cookie.expires - Date.now() / 1000 <= 121)
  await context.request.post(site + '/api/v1/auth/logout', { headers })
  await page.goto(site + '/admin/index.html')
  await page.getByRole('button', { name: '企业单点登录' }).click()
  await page.locator('.shell').waitFor()
  assert.equal(new URL(page.url()).pathname, '/admin/index.html')
  assert.equal(exchanged, 2)
  await context.request.post(site + '/api/v1/auth/logout', { headers })
  assert.equal((await (await status()).json()).actor, '')
  console.log(
    'PASS HTTPS fixture, front/admin OIDC, PKCE, signed ID token, cookie expiry, replay rejection, local login disabled',
  )
} finally {
  await browser?.close()
  if (app && app.exitCode === null) {
    const ended = once(app, 'exit')
    app.kill()
    await ended
  }
  sso?.closeAllConnections()
  sso?.close()
  for (const f of [store, trust])
    try {
      unlinkSync(f)
    } catch (e) {
      if (e.code !== 'ENOENT') throw e
    }
  rmdirSync(folder)
}
