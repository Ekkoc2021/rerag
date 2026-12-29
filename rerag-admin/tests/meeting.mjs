// Signed-in Chromium regression. Only the local SSH tunnel receives the tokens.
import { chromium } from 'playwright-core'
import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'

const tokens = new Map(
  readFileSync(0, 'utf8')
    .trim()
    .split(/\r?\n/)
    .map((s) => {
      const pos = s.indexOf('=')
      return [s.slice(0, pos), s.slice(pos + 1)]
    }),
)
const browser = await chromium.launch({
  headless: true,
  executablePath: process.env.RERAG_CHROME || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',
})
const button = (page, name) => page.getByRole('button', { name, exact: true })
const failed = []
async function open(user) {
  const page = await browser.newPage({ viewport: { width: 1440, height: 960 }, locale: 'zh-CN' })
  page.on('pageerror', (e) => failed.push(e.name))
  page.on('response', (r) => {
    if (r.status() >= 400) failed.push(r.status())
  })
  page.setDefaultTimeout(16000)
  await page.goto('http://127.0.0.1:18080/admin/index.html')
  await page.locator('input[autocomplete=username]').fill(user)
  await page.locator('input[type=password]').fill(tokens.get(user))
  await button(page, '登录').click()
  await page.locator('.metrics').waitFor()
  return page
}
async function check(page, name, expected) {
  await button(page, name).click()
  await button(page, '核对依据').click()
  const response = page.locator('.desk .response')
  await response.waitFor({ timeout: 150000 })
  assert.ok((await response.innerText()).includes(expected), name)
  await response.locator('summary').first().click()
  await page.setViewportSize({ width: 390, height: 844 })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.setViewportSize({ width: 1440, height: 960 })
}
try {
  const learner = await open('learner')
  assert.equal(await learner.locator('nav a[href="#meeting"]').count(), 0)
  await learner.close()
  const page = await open('operator')
  await page.locator('aside a[href="#meeting"]').click()
  await check(page, '选厅与报价', '12')
  assert.equal(await button(page, '维修分工').count(), 0)
  await check(page, '故障上报', '前台')
  await page.getByLabel('人工判断').selectOption('HANDOFF')
  await button(page, '记录判断').click()
  await page.getByText('已记录 · 需报修交接').waitFor()
  await page.close()
  const tech = await open('staff')
  await tech.locator('aside a[href="#meeting"]').click()
  await check(tech, '查巡检单', '350')
  assert.ok((await tech.locator('.desk .response').innerText()).includes('@ocr-'))
  await tech.close()
  assert.deepEqual(failed, [])
  console.log(
    JSON.stringify({
      browser: browser.version(),
      checks: ['roles', 'capacity', 'handoff', 'ledger', 'ocr', '390px'],
      failed,
    }),
  )
} finally {
  await browser.close()
}
