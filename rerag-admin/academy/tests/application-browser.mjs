// Offline browser contract check against production bundles and a synthetic operator session.
import { chromium } from 'playwright-core'
import { useProjectTemp } from './project-temp.mjs'
import { library } from '../../../scripts/academy/library.mjs'
import { root } from '../../../scripts/academy/runtime.mjs'
import { join } from 'node:path'
import assert from 'node:assert/strict'
useProjectTemp()
const browser = await chromium.launch({
  executablePath: process.env.RERAG_CHROME || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',
  headless: true,
})
const course = library()
const base = 'http://127.0.0.1:18189'
const actor = {
  tenant: 'test',
  revision: 1,
  actor: 'operator',
  administrator: true,
  bootstrap: true,
  access: {
    active: true,
    roles: [],
    permissions: ['READ'],
    spaces: ['course'],
    publicationSpaces: [],
    historyAfter: '',
  },
}
const models = {
  revision: 1,
  allowedModels: [],
  events: [],
  catalog: { models: {}, prompts: {}, agents: {}, checks: {}, active: {} },
}
try {
  for (const width of [1366, 390]) {
    const page = await browser.newPage({ viewport: { width, height: 940 } })
    const errors = []
    page.setDefaultTimeout(16000)
    page.on('pageerror', (err) => errors.push(err.message))
    page.on('dialog', (dialog) => dialog.accept())
    const view = {
      node: 'qa',
      reports: {},
      jvm: { usedMiB: 85, maxMiB: 512, platformThreads: 18, gcMillis: 210 },
      revision: 0,
      health: {},
      loads: {},
      resources: [],
    }
    let probes = 0
    await page.route('**/*', async (route) => {
      const req = route.request()
      const u = new URL(req.url())
      if (u.origin !== base) return route.abort()
      const path = u.pathname
      const file = path.match(/^\/(learn|admin)\/(assets\/[\w.-]+)?$/)
      if (file)
        return route.fulfill({
          path: join(
            root,
            'rerag-admin',
            file[1] === 'learn' ? 'academy' : '',
            'dist',
            file[2] || 'index.html',
          ),
        })
      if (path === '/learn/library') return route.fulfill({ json: course })
      if (path === '/learn/status')
        return route.fulfill({ json: { services: [], practice: {}, offline: true } })
      if (path.endsWith('/iam/me')) return route.fulfill({ json: actor })
      if (path.endsWith('/governance')) return route.fulfill({ json: models })
      if (path.endsWith('/resources/probe')) {
        probes++
        return route.fulfill({ json: view })
      }
      if (path.endsWith('/resources')) {
        if (req.method() === 'POST') {
          const edit = req.postDataJSON()
          assert.equal(edit.id, 'care-a')
          assert.equal(edit.revision, view.revision++)
          view.resources = [{ ...edit, group: 'care', model: 'qwen-test' }]
          view.health[edit.id] = edit.enabled ? 'CLOSED' : 'OFF'
        }
        return route.fulfill({ json: view })
      }
      return route.fulfill({ json: {} })
    })
    await page.goto(base + '/learn/#books')
    await page.locator('.engineering').waitFor()
    assert.equal(await page.locator('.engineering a').count(), 12)
    await page.locator('.engineering a').last().click()
    await page.locator('.sizing summary').click()
    await page.locator('.sizing input').first().fill('2')
    assert.match(await page.locator('.forecast').innerText(), /5.00/)
    assert.equal(
      await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),
      true,
      'lesson overflow',
    )
    await page.goto(base + '/admin/#governance')
    await page.locator('input[autocomplete=username]').fill('operator')
    await page.locator('input[type=password]').fill('synthetic-browser-fixture'.repeat(2))
    const click = (name) => page.getByRole('button', { name, exact: true }).click()
    await click('登录')
    await click('登记资源')
    await page.locator('.resources input[placeholder]').fill('care-a')
    await click('保存资源')
    await page.getByText('已停用', { exact: true }).waitFor()
    await click('测试连接')
    await click('编辑')
    await page.locator('.resources form input[type=checkbox]').check()
    await click('保存资源')
    await page.getByText('可调度', { exact: true }).waitFor()
    assert.equal(probes, 1)
    assert.equal(view.revision, 2)
    assert.deepEqual(errors, [])
    assert.equal(
      await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),
      true,
      'admin overflow',
    )
    console.log(width, '12 lessons, sizing, add, probe, enable, viewport OK')
    await page.close()
  }
} finally {
  await browser.close()
}
