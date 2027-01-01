// Opt-in regression for the desktop deployment. Own one disabled fixture; never change bootstrap accounts.
import { chromium } from 'playwright-core'
import { randomBytes, randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'
import { root } from '../../scripts/academy/runtime.mjs'
import { join } from 'node:path'

const base = 'http://127.0.0.1:18096'
const prefix = base + '/api/v1/'
const actor = 'qa_session_rerag'
const name = '网页登录回归专用'
const password = () => randomBytes(24).toString('base64url')
const secret = password(),
  second = password(),
  third = password()
const file = readFileSync(join(root, '.m2/local/lab.users'), 'utf8')
const admin = {
  'X-User-Id': 'curator',
  Authorization: 'Bearer ' + file.match(/^curator=([a-f0-9]{64})$/m)[1],
}
const web = { 'X-Rerag-Browser': '1' }
const cookie = (r) => r.headers.get('set-cookie')?.split(';')[0]
const asUser = (r) => ({ ...web, 'X-User-Id': actor, Cookie: cookie(r) })
const request = (path, headers, method = 'GET', body) =>
  fetch(prefix + path, {
    method,
    headers: { ...headers, 'Content-Type': 'application/json' },
    redirect: 'error',
    body: body ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(90000),
  })
async function check(path, headers, method = 'GET', body, expected = 200) {
  const res = await request(path, headers, method, body)
  assert.equal(res.status, expected, method + ' ' + path + ' returned ' + res.status)
  return res
}
const post = (path, data, status = 200) => check('auth/' + path, web, 'POST', data, status)
const login = (password, status) => post('login', { actor, password }, status)
const activate = (password, code, status) => post('activate', { actor, password, code }, status)
const directory = async () => (await check('iam/directory', admin)).json()
async function member(enabled) {
  const before = await directory()
  const old = before.policy.users[actor]
  assert(!old || (old.name === name && !old.bootstrap), 'Refusing to alter another identity')
  await check('iam/users/' + actor, admin, 'PUT', {
    name,
    enabled,
    department: 'root',
    roles: ['reader'],
    spaces: ['course'],
    revision: before.revision,
  })
}
const invite = async () => (await (await check('auth/invite/' + actor, admin, 'POST')).json()).code
let browser,
  owns = false,
  stage = 'session'
const doc = 'qa-' + randomUUID()
let published = false
const errors = []
function track(page) {
  page.setDefaultTimeout(12000)
  page.on('pageerror', (e) => errors.push(e.name))
  page.on('response', (r) => {
    if (r.status() >= 400) console.log(r.status(), new URL(r.url()).pathname)
  })
}
const button = (page, name) => page.getByRole('button', { name, exact: true })
const fits = async (page) =>
  assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
try {
  assert.equal((await (await check('auth/status', web)).json()).local, true)
  await check('auth/status', {}, 'GET', null, 403)
  await check('auth/status', { ...web, Origin: 'https://unrelated.invalid' }, 'GET', null, 403)
  await member(true)
  owns = true
  const code = await invite()
  await activate('short', code, 422)
  const recovery = (await (await activate(secret, code)).json()).code
  await activate(password(), code, 401)
  await login('wrong', 401)
  const first = await login(secret),
    h = asUser(first)
  assert.match(first.headers.get('set-cookie'), /HttpOnly/)
  assert.match(first.headers.get('set-cookie'), /SameSite=Lax/)
  assert.equal((await (await check('iam/me', h)).json()).actor, actor)
  await check('iam/me', { ...h, 'X-User-Id': 'curator' }, 'GET', null, 401)
  await check('iam/me', { ...h, Authorization: 'Bearer invalid' }, 'GET', null, 401)
  await check('iam/directory', h, 'GET', null, 403)
  await check('auth/sessions?all=true', h, 'GET', null, 403)
  await check('auth/invite/learner', h, 'POST', null, 403)
  await check('knowledge-bases/course/documents', h)
  await check('knowledge-bases/course/documents', h, 'POST', {}, 403)
  const application = await (
    await check('auth/keys', h, 'POST', { password: secret, label: 'regression', days: 1 })
  ).json()
  const appAuth = { 'X-User-Id': actor, Authorization: 'Bearer ' + application.code }
  const keys = await (await check('auth/keys', h)).json()
  assert(keys.length === 1 && !JSON.stringify(keys).includes(application.code))
  await check('knowledge-bases/course/documents', appAuth)
  await check('auth/keys', appAuth, 'GET', null, 403)
  await check('iam/directory', appAuth, 'GET', null, 401)
  await check('auth/keys/' + keys[0].id, h, 'DELETE')
  await check('iam/me', appAuth, 'GET', null, 401)
  console.log('PASS scoped app credential and revocation')
  const another = asUser(await login(secret))
  const peer = (await (await check('auth/sessions', h)).json()).find((d) => !d.current)
  await check('auth/sessions/' + peer.id, h, 'DELETE')
  await check('iam/me', another, 'GET', null, 401)
  await check('auth/events', h)
  await check('auth/logout', h, 'POST')
  await check('iam/me', h, 'GET', null, 401)
  console.log('PASS activation, cookie, tenant permissions, device revocation and logout')
  stage = 'recovery'
  const before = asUser(await login(secret))
  const recovery2 = (await (await activate(second, recovery)).json()).code
  await activate(password(), recovery, 401)
  await login(secret, 401)
  await check('iam/me', before, 'GET', null, 401)
  const h2 = asUser(await login(second))
  await check('auth/change', h2, 'POST', { actor, password: third, code: second })
  await activate(password(), recovery2, 401)
  await check('iam/me', h2, 'GET', null, 401)
  const h3 = asUser(await login(third))
  await member(false)
  await check('iam/me', h3, 'GET', null, 401)
  await member(true)
  await check('iam/me', h3, 'GET', null, 401)
  const api = (
    await (
      await check('iam/users/' + actor + '/token?revision=' + (await directory()).revision, admin, 'POST')
    ).json()
  ).token
  const key = { 'X-User-Id': actor, Authorization: 'Bearer ' + api }
  await check('iam/me', key)
  const replacement = await invite()
  await check('iam/me', key, 'GET', null, 401)
  await login(third, 401)
  console.log('PASS recovery, change password, disable, re-enable, API token, reset')
  stage = 'browser setup'
  browser = await chromium.launch({
    executablePath: process.env.CHROME_PATH || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',
    headless: true,
  })
  const context = await browser.newContext({ viewport: { width: 1440, height: 940 } })
  const page = await context.newPage()
  track(page)
  await page.goto(base + '/')
  await page.locator('#profile').click()
  await page.getByText('首次设置密码', { exact: true }).click()
  await page.locator('#actor').fill(actor)
  await page.locator('#code').fill(replacement)
  await page.locator('#password').fill(secret)
  await page.locator('#confirm').fill(secret)
  await page.locator('#submit').click()
  await page.locator('#saved').check()
  await page.locator('#done').click()
  stage = 'front password'
  await page.setViewportSize({ width: 390, height: 844 })
  await page.locator('#nav').click()
  await page.locator('#profile').click()
  await fits(page)
  await page.getByLabel('账号', { exact: true }).fill(actor)
  await page.getByPlaceholder('输入密码').fill(secret)
  await button(page, '登录').last().click()
  await page.locator('#health.online').waitFor()
  await page.reload()
  await page.locator('#health.online').waitFor()
  assert(await page.evaluate(() => !document.cookie.includes('rerag_session')))
  stage = 'admin shared login'
  const panel = await context.newPage()
  track(panel)
  await panel.goto(base + '/admin/index.html#profile')
  await panel.getByText('身份与权限', { exact: true }).waitFor()
  assert.equal(await panel.locator('a[href="#users"]').count(), 0)
  await panel.reload()
  await panel.getByText('账号安全与在线会话', { exact: false }).click()
  await panel.locator('#sessions .row').first().waitFor()
  stage = 'application token via settings'
  await panel.locator('#apps summary').click()
  await panel.locator('#label').fill('工单助手验证')
  await panel.locator('#current').fill(secret)
  await button(panel, '确认签发').click()
  await panel.locator('#keyvalue').waitFor()
  const apiHeaders = {
    'X-User-Id': actor,
    Authorization: 'Bearer ' + (await panel.locator('#keyvalue').inputValue()),
  }
  await check('knowledge-bases/course/documents', apiHeaders)
  await panel.locator('#hide').click()
  assert.equal(await panel.locator('#keyvalue').inputValue(), '')
  panel.once('dialog', (dialog) => dialog.accept())
  await button(panel, '撤销').click()
  await panel.locator('#keys .row').waitFor({ state: 'detached' })
  await check('iam/me', apiHeaders, 'GET', null, 401)
  console.log('PASS create, use and revoke personal application credential through settings')
  await panel.setViewportSize({ width: 390, height: 844 })
  await fits(panel)
  await button(panel, '退出登录').click()
  await panel.getByPlaceholder('输入账号').waitFor()
  await page.locator('#health.signin').waitFor()
  console.log('PASS mobile front login, refresh, shared login, account security and cross-tab logout')
  stage = 'admin password'
  await fits(panel)
  await panel.getByPlaceholder('输入账号').fill(actor)
  await panel.getByPlaceholder('输入密码').fill(secret)
  await button(panel, '登录').click()
  stage = 'admin first render'
  await panel.locator('button[aria-label="退出登录"]').waitFor({ state: 'attached' })
  stage = 'shared cookie in front'
  await page.locator('#health.online').waitFor()
  stage = 'front signout'
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.locator('#profile').click()
  await button(page, '退出登录').click()
  await page.locator('#health.signin').waitFor()
  await panel.getByPlaceholder('输入账号').waitFor()
  await panel.getByPlaceholder('输入账号').fill(actor)
  await panel.getByPlaceholder('输入密码').fill(secret)
  await button(panel, '登录').click()
  await page.locator('#health.online').waitFor()
  stage = 'admin signout'
  await panel.setViewportSize({ width: 1440, height: 940 })
  await button(panel, '退出登录').click()
  await panel.getByPlaceholder('输入账号').waitFor()
  await page.locator('#health.signin').waitFor()
  stage = 'admin token'
  await button(panel, '使用访问令牌').click()
  await panel.getByPlaceholder('输入账号').fill('curator')
  await panel.getByPlaceholder('输入访问令牌').fill(admin.Authorization.substring(7))
  await button(panel, '登录').click()
  stage = 'open directory'
  await panel.locator('a[href="#users"]').click()
  await panel.getByPlaceholder('搜索编号、名称或角色').fill(actor)
  // Confirm a reset only for the test account, even when the list filter has not yet settled.
  const fixtureRow = panel.locator('tr').filter({ hasText: actor })
  await button(fixtureRow, '设置 / 重置密码').waitFor()
  panel.once('dialog', (dialog) => (dialog.message().includes(actor) ? dialog.accept() : dialog.dismiss()))
  await button(fixtureRow, '设置 / 重置密码').click()
  const resetCode = await panel.getByRole('textbox', { name: '一次性密码设置码', exact: true }).inputValue()
  await button(panel, '已保存，关闭').click()
  await login(secret, 401)
  stage = 'forgot password with administrator reset code'
  await page.locator('#profile').click()
  await page.getByText('忘记密码？', { exact: true }).click()
  await page.locator('#actor').fill(actor)
  await page.locator('#code').fill(resetCode)
  await page.locator('#password').fill(secret)
  await page.locator('#confirm').fill(secret)
  await page.locator('#submit').click()
  await page.locator('#saved').check()
  await page.locator('#done').click()
  await page.locator('#health.signin').waitFor()
  console.log('PASS admin reset dialog, forgotten password and front signout')
  console.log('PASS admin password, reverse shared login, privileged directory via legacy API credential')
  stage = 'RAG'
  if (process.argv.includes('--rag')) {
    const content = readFileSync(join(root, 'docs/quickstart/practice-aurora-701.md'), 'utf8')
    const created = await request('knowledge-bases/course/documents', admin, 'POST', {
      documentId: doc,
      version: 1,
      knowledgeSpace: 'course',
      filename: doc + '.md',
      trustLevel: 'OFFICIAL',
      dimensions: {},
      content,
    })
    published = created.ok
    assert.equal(created.status, 201)
    const result = await created.json()
    assert.equal(result.chunkCount, 3)
    const auth = asUser(await login(secret))
    const list = await (await check('knowledge-bases/course/documents', auth)).json()
    assert(list.documents.some((d) => d.documentId === doc))
    const loginReply = await context.request.post(prefix + 'auth/login', {
      headers: web,
      data: { actor, password: secret },
    })
    assert.equal(loginReply.status(), 200)
    await page.reload()
    await page.locator('#health.online').waitFor()
    await page.locator('#q').fill('极光宽带 701 号套餐每月收费多少元？')
    await page.locator('#send').click()
    await page.locator('.assistant .answer, #messages .warning').first().waitFor({ timeout: 120000 })
    if (await page.locator('#messages .warning').count()) {
      const warning = await page.locator('#messages .warning').first().innerText()
      console.error('Streaming warning', warning.replace(/[a-zA-Z0-9_-]{20,}/g, '[redacted]').slice(0, 100))
      throw Error('The browser received a terminal stream error')
    }
    assert((await page.locator('.sources button').count()) > 0, 'No citations')
    assert((await page.locator('.answer').last().innerText()).includes('89'))
    await page.locator('.sources button').first().click()
    assert((await page.locator('#details').innerText()).includes(doc))
    console.log('PASS authenticated publish, document visibility, streaming answer and citation')
  }
  assert.deepEqual(errors, [])
  stage = 'throttling'
  await login(secret)
  for (let i = 0; i < 8; i++) await login('bad password', 401)
  await login(secret, 429)
  console.log('PASS login rate limit')
} catch (error) {
  console.error(
    'FAIL',
    stage,
    error.name,
    error instanceof assert.AssertionError
      ? error.message
      : error.stack
          ?.split('\n')
          .filter((s) => s.includes('auth-live.mjs:'))
          .join(' '),
  )
  process.exitCode = 1
} finally {
  await browser?.close()
  try {
    if (published) await check('documents/' + doc + '?version=1', admin, 'DELETE', null, 204)
  } finally {
    if (owns) {
      await invite()
      await member(false)
      console.log('Fixture disabled')
    }
  }
}
