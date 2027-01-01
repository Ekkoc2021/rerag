// Live lab only. Read five authorized identities from stdin. Never record traces or request headers.
import { chromium } from 'playwright-core'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const root = process.argv.includes('--desktop')
  ? 'http://127.0.0.1:18181/admin/index.html'
  : 'http://127.0.0.1:18080/admin/index.html'
const chrome =
  process.env.RERAG_CHROME || String.raw`D:\ProgramFile\other\Google\Chrome\Application\chrome.exe`
const users = Object.fromEntries(
  readFileSync(0, 'utf8')
    .trim()
    .split(/\r?\n/)
    .map((s) => [s.split('=')[0], s.slice(s.indexOf('=') + 1)]),
)
for (const name of ['curator', 'learner', 'editor', 'approver', 'auditor'])
  if (!users[name]) throw Error('Missing lab identity')
const browser = await chromium.launch({ executablePath: chrome, headless: true })
const errors = []
const checks = []
let step = 'open login'
const button = (scope, name) => scope.getByRole('button', { name, exact: true })
async function open(actor, token = users[actor]) {
  step = 'sign in ' + actor
  const page = await browser.newPage({ viewport: { width: 1440, height: 960 }, locale: 'zh-CN' })
  page.setDefaultTimeout(8500)
  page.on('pageerror', (err) => errors.push('browser ' + err.name + ' ' + err.message.slice(0, 80)))
  page.on('response', (r) => {
    if (r.status() >= 400 && !page.expected?.includes(r.status()))
      errors.push(r.status() + ' ' + new URL(r.url()).pathname.split('/').slice(0, 5).join('/'))
  })
  await page.goto(root)
  if (process.argv.includes('--images') && actor === 'curator')
    await page.screenshot({ path: '.m2/admin-login.png' })
  await page.locator('input[autocomplete=username]').waitFor()
  const tokenMode = page.getByRole('button', { name: '使用访问令牌', exact: true })
  if (await tokenMode.isVisible()) await tokenMode.click()
  await page.locator('input[autocomplete="username"]').fill(actor)
  await page.locator('input[type=password]').fill(token)
  await button(page, '登录').click()
  await page.locator('.shell').waitFor()
  await page.locator('.metrics').waitFor()
  await page.locator('.loading').waitFor({ state: 'hidden' })
  assert.equal(await page.locator('.warning').count(), 0)
  assert.equal(await page.evaluate(() => sessionStorage.length + localStorage.length), 0)
  if (process.argv.includes('--images') && actor === 'curator')
    await page.screenshot({ path: '.m2/admin-overview.png' })
  return page
}

async function go(page, key) {
  step = 'view ' + key
  await page
    .locator('aside a[href="#' + key + '"]')
    .last()
    .click()
  await page.waitForURL((url) => url.hash === '#' + key)
  if (key === 'quality') await button(page, '评测任务').waitFor()
  await page.locator('.view>.panel, .studio, .metrics, .view .panel').first().waitFor()
  await page.locator('.loading').waitFor({ state: 'hidden' })
  await page.waitForLoadState('networkidle')
  assert.equal(await page.locator('[role=alert]').count(), 0)
}
async function workspace() {
  step = 'course workspace and admin handoff'
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' })
  page.setDefaultTimeout(12000)
  page.on('pageerror', (err) => errors.push('workspace ' + err.name))
  await page.goto('http://127.0.0.1:18180/')
  await page.locator('#health.online').waitFor()
  await page.locator('.card').first().click()
  assert.match(await page.locator('#q').inputValue(), /HyDE/)
  await page.keyboard.press('Alt+n')
  assert.equal(await page.locator('#q').inputValue(), '')
  await page.keyboard.press('Control+k')
  assert.ok(await page.locator('#filter').evaluate((el) => el === document.activeElement))
  await page.setViewportSize({ width: 375, height: 812 })
  await page.locator('#nav').click()
  await page.locator('#library').click()
  await page.locator('#details input').fill('ch03')
  await page.locator('#details .item').click()
  await page.locator('#details .primary').click()
  assert.match(await page.locator('#q').inputValue(), /ch03/)
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.locator('#nav').click()
  const popup = page.waitForEvent('popup')
  await page.locator('#adminLink').click()
  const admin = await popup
  await admin.waitForURL(root)
  await admin.locator('input[type=password]').waitFor()
  await admin.getByText('返回问答工作台').click()
  await admin.locator('#health.online').waitFor()
  await page.context().close()
  checks.push('workspace shortcuts, mobile library and admin round trip')
}

async function smoke() {
  if (process.argv.includes('--desktop')) await workspace()
  const roles = {
    curator: [
      'overview',
      'documents',
      'graph',
      'jobs',
      'meeting',
      'studio',
      'history',
      'feedback',
      'governance',
      'quality',
      'users',
      'departments',
      'roles',
      'operations',
      'audit',
    ],
    learner: ['overview', 'documents', 'graph', 'studio', 'history'],
    editor: ['overview', 'documents', 'graph', 'submissions', 'studio', 'history'],
    approver: ['overview', 'documents', 'graph', 'reviews', 'studio', 'history'],
    auditor: ['overview', 'audit'],
  }
  const covered = new Set()
  for (const [actor, keys] of Object.entries(roles)) {
    const page = await open(actor)
    const links = await page.locator('nav a').evaluateAll((nodes) => nodes.map((a) => a.hash.slice(1)))
    assert.deepEqual(links, keys)
    for (const key of [...keys, 'profile']) {
      if (!covered.has(key) || key === 'audit') {
        await go(page, key)
        if (actor === 'auditor' && key === 'audit') {
          assert.ok(await page.locator('tbody tr').count())
          const download = page.waitForEvent('download')
          await button(page, '导出筛选结果').click()
          await (await download).delete()
        }
        if (key === 'feedback' && (await button(page, '标注与数据集').count())) {
          await button(page, '标注与数据集').click()
          await page.locator('.sample-rows').waitFor()
          for (const width of [375, 1440]) {
            await page.setViewportSize({ width, height: 900 })
            assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
          }
          if (await page.locator('.sample button').count()) {
            await page.locator('.sample button').first().click()
            await page.locator('dialog .supervision').waitFor()
            await page.keyboard.press('Escape')
            checks.push('reviewed sample detail')
          }
          await button(page, '评测与灰度').click()
          await page.locator('.compare').waitFor()
          await page.setViewportSize({ width: 375, height: 844 })
          assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
          await page.setViewportSize({ width: 1440, height: 900 })
          await button(page, '反馈收件箱').click()
          checks.push('feedback datasets and rollout views')
        }
        if (key === 'governance' && process.argv.includes('--images')) {
          await button(page, '智能体').click()
          await page.locator('.tabs .chosen').filter({ hasText: '智能体' }).waitFor()
          await page.screenshot({ path: '.m2/admin-agents.png', animations: 'disabled' })
        }
        if (key === 'quality') {
          await button(page, '持续巡检').click()
          await page.getByText('最近巡检记录', { exact: true }).waitFor()
          await page.setViewportSize({ width: 390, height: 900 })
          assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
          await page.setViewportSize({ width: 1440, height: 900 })
          await button(page, '评测任务').click()
          const judged = page.locator('tbody tr').filter({ hasText: '联合' }).first()
          if (await judged.count()) {
            await button(judged, '查看报告').click()
            await page
              .getByText(/联合通过/)
              .first()
              .waitFor()
            await button(page, '查看明细').first().click()
            await page
              .getByText(/语义裁判 · /)
              .first()
              .waitFor()
            const detail = page.locator('.trial').first()
            if (await detail.getByText(/grounded-zh-v2/).count()) {
              if (await detail.getByText(/policy ·/).count()) {
                await detail.getByText(/未请求裁判模型/).waitFor()
                checks.push('refusal policy')
              } else if (await detail.getByText(/正确 [012] \/ 2/).count()) {
                await detail.getByText(/[23] 次独立判分/).click()
                await detail.getByText(/第 2 次 · 正确/).waitFor()
                checks.push('judge ballots')
              }
            }
            await page.keyboard.press('Escape')
            await button(page, '返回评测列表').click()
            checks.push('semantic report')
          }
          checks.push('monitor')
        }
        if (key === 'quality' && process.argv.includes('--images')) {
          await page.screenshot({ path: '.m2/admin-quality.png', animations: 'disabled' })
          const paired = page
            .locator('tbody tr')
            .filter({ hasText: '对照 course-guide@1' })
            .filter({ hasText: '已通过' })
            .first()
          if (await paired.count()) {
            await button(paired, '查看报告').click()
            await button(page, '导出报告').waitFor()
            await page.screenshot({ path: '.m2/admin-comparison.png', animations: 'disabled' })
          }
        }
        if (key === 'overview' && actor === 'curator' && process.argv.includes('--desktop')) {
          await button(page, '收起侧栏').click()
          await button(page, '展开侧栏').click()
          await button(page, '片段').click()
          assert.equal(await page.locator('.ring small').innerText(), '片段总数')
          await button(page, '服务错误').click()
          await page.locator('.chart.errors').waitFor()
          const link = page.locator('.legend a').first()
          const space = new URL(await link.getAttribute('href'), root).hash.split('=')[1]
          await link.click()
          await page.locator('.tools select[aria-label=知识空间]').waitFor()
          assert.equal(
            await page.locator('.tools select[aria-label=知识空间]').inputValue(),
            decodeURIComponent(space),
          )
          await page.keyboard.press('Control+k')
          await page.locator('dialog input').fill('studio')
          await page.keyboard.press('Enter')
          await page.locator('.studio-form').waitFor()
          step = 'select an authorized studio example'
          await page.getByLabel('运行模式').selectOption('rank')
          await page.locator('.sample-list button').filter({ hasText: 'HyDE' }).click()
          assert.match(await page.locator('.studio-form textarea').inputValue(), /HyDE/)
          // The rank endpoint stores a lab experiment even without generating an answer.
          if (process.argv.includes('--rank-example')) {
            await button(page, '运行测试').click()
            await page
              .locator('h3')
              .filter({ hasText: /重排结果 · [1-9]/ })
              .waitFor({ timeout: 35000 })
            checks.push('studio example and four-way retrieval')
          }
          await go(page, 'overview')
          checks.push('chart, space filter and keyboard navigation')
        }
        if (key === 'documents') {
          const first = page.locator('tbody tr').first()
          await button(first, '版本详情').click()
          await page.locator('dialog article').first().waitFor()
          await page.keyboard.press('Escape')
        }
        for (const width of [390, 1440]) {
          await page.setViewportSize({ width, height: 900 })
          assert.ok(
            await page.locator('.topbar').evaluate((bar) => {
              const bounds = bar.getBoundingClientRect()
              return Array.from(bar.children).every((el) => {
                const box = el.getBoundingClientRect()
                return !box.width || (box.top >= bounds.top && box.bottom <= bounds.bottom)
              })
            }),
            'header overlap ' + key,
          )
          assert.ok(
            await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
            'horizontal overflow ' + key,
          )
        }
        covered.add(key)
      }
    }
    if (actor === 'learner') {
      await page.evaluate(() => (location.hash = 'users'))
      await page.getByRole('heading', { level: 1, name: '工作概览' }).waitFor()
      assert.equal(await page.locator('nav a[href="#users"]').count(), 0)
    }
    await button(page, '退出登录').click()
    await button(page, '登录').waitFor()
    await page.close()
    checks.push(actor + ' navigation')
  }
  checks.push(covered.size + ' pages at 390px and 1440px')
}
try {
  if (process.argv.includes('--exercise')) {
    const { exercise } = await import('./workflows.mjs')
    await exercise({ open, go, button, checks, users, target: (s) => (step = s) })
  } else await smoke()
  if (errors.length) throw Error('browser errors')
  console.log(JSON.stringify({ passed: checks }))
} catch (error) {
  for (const c of browser.contexts())
    for (const p of c.pages()) {
      console.error(
        JSON.stringify(
          await p
            .evaluate(() => ({
              hash: location.hash.slice(0, 12),
              dialogs: document.querySelectorAll('dialog[open]').length,
              notice: document.querySelector('.toast')?.innerText.slice(0, 80),
              alerts: document.querySelector('[role=alert]')?.innerText.slice(0, 80),
            }))
            .catch(() => ({})),
        ),
      )
    }
  console.error(
    JSON.stringify({
      step,
      checks,
      errors,
      reason: error.name,
      detail: error.message
        .split('\n')[0]
        .replace(/Bearer .*/, '[redacted]')
        .slice(0, 150),
    }),
  )
  process.exitCode = 1
} finally {
  await browser.close()
}
