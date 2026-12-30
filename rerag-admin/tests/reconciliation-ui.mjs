// Offline browser regression against the built application. No real identity or network.
import assert from 'node:assert/strict'
import { chromium } from 'playwright-core'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

const fixture = new URL('../../evaluation/lab/reports/s40/fixed.jsonl', import.meta.url)
const [before, , during] = readFileSync(fixture, 'utf8').trim().split('\n').map(JSON.parse)
const origin = 'http://127.0.0.1:18140'
const browser = await chromium.launch({ headless: true, executablePath: process.env.CHROME_PATH })
try {
  for (const width of [1280, 390]) {
    const page = await browser.newPage({ viewport: { width, height: 930 }, locale: 'zh-CN' })
    const errors = []
    let writes = 0
    page.on('pageerror', (e) => errors.push(e.message))
    await page.route('**/*', async (route) => {
      const url = new URL(route.request().url())
      if (url.origin !== origin) return route.abort()
      const path = url.pathname
      if (/^\/admin\/(?:index\.html|assets\/[\w.-]+)$/.test(path))
        return route.fulfill({ path: fileURLToPath(new URL('../dist/' + path.slice(7), import.meta.url)) })
      if (path === '/api/v1/iam/me')
        return route.fulfill({
          headers: { 'X-Rerag-Reconciliation': '40' },
          json: {
            actor: 'curator',
            tenant: 'fixture',
            revision: 1,
            access: {
              active: true,
              permissions: ['OPERATE'],
              roles: [],
              spaces: [],
              publicationSpaces: [],
            },
          },
        })
      if (path === '/api/v1/platform/status')
        return route.fulfill({
          json: {
            epoch: 1,
            vectors: [],
            cache: {},
            alerts: [],
            quality: [],
            usage: [],
            policies: [],
            jobs: [],
          },
        })
      if (path === '/api/v1/answers/reconciliation') {
        if (route.request().method() === 'POST') {
          assert.equal(route.request().postDataJSON().lines.length, 3)
          writes++
          return route.fulfill({ json: { added: 3, duplicates: 0 } })
        }
        const r = writes ? during : before
        return route.fulfill({
          json: {
            internal: r.internal,
            checks: Object.entries(r.states).map(([state, n]) => ({ state, n })),
            totals: r.totals,
            exceptions: [],
          },
        })
      }
      return route.fulfill({ json: {} })
    })
    page.setDefaultTimeout(7000)
    await page.goto(origin + '/admin/index.html#operations')
    await page.locator('[autocomplete=username]').fill('curator')
    await page.locator('[type=password]').fill('fixture'.repeat(10))
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await page.evaluate(() => {
      location.hash = 'operations'
    })
    const card = page.locator('.reconciliation')
    await card.locator('.balance').waitFor()
    assert.match(await card.innerText(), /尚未导入/)
    let confirmImport = false
    page.on('dialog', (d) => (confirmImport ? d.accept() : d.dismiss()))
    const select = () =>
      card
        .locator('input[type=file]')
        .setInputFiles({
          name: 'fixture.json',
          mimeType: 'application/json',
          buffer: Buffer.from(
            JSON.stringify({
              reference: 'ui-test',
              lines: [1, 2, 3].map((n) => ({ id: 'example-' + n, model: 'demo', input: n, output: 1 })),
            }),
          ),
        })
    await select()
    await card.locator('button.primary:enabled').waitFor()
    assert.equal(writes, 0)
    confirmImport = true
    await select()
    await card.getByText(/USD/).waitFor()
    assert.equal(writes, 1)
    assert.match(await card.innerText(), /用量或模型不同/)
    assert.equal(await card.evaluate((el) => el.scrollWidth <= el.clientWidth + 1), true)
    assert.deepEqual(errors, [])
    if (process.argv[2]) await card.screenshot({ path: process.argv[2] + '/ledger-' + width + '.png' })
    console.log('Ledger replay', width, 'cancel, confirm, currency split and layout passed')
    await page.close()
  }
} finally {
  await browser.close()
}
