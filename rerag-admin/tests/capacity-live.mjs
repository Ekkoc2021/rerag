// Read-only check on the locally started cluster. Never print credentials or page contents.
import { chromium } from 'playwright-core'
import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'
const base = 'http://127.0.0.1:18080'
const token = readFileSync('.m2/local/lab.users', 'utf8').match(/^curator=(.+)$/m)?.[1].trim()
assert(token)
const chrome = process.env.RERAG_CHROME || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe'
const browser = await chromium.launch({ executablePath:chrome, headless:true })
try {
  const page = await browser.newPage({ viewport:{width:1366,height:920}, locale:'zh-CN' })
  page.setDefaultTimeout(15000)
  const errors = []
  page.on('pageerror', e=>errors.push(e.name))
  await page.goto(base+'/admin/index.html')
  await page.locator('input[autocomplete=username]').waitFor()
  const tokenMode = page.getByRole('button', { name: '使用访问令牌', exact: true })
  if (await tokenMode.isVisible()) await tokenMode.click()
  await page.locator('input[autocomplete="username"]').fill('curator')
  await page.locator('input[type=password]').fill(token)
  await page.getByRole('button',{name:'登录',exact:true}).click()
  const operation = page.locator('aside a[href="#operations"]').last()
  await operation.waitFor()
  await operation.click()
  const panel = page.locator('.capacity')
  await panel.waitFor()
  for (const node of [18681,18682,18683]) {
    await panel.getByText('local-'+node+' · 活跃').waitFor()
  }
  await panel.getByRole('button',{name:'刷新统计'}).click()
  await page.waitForLoadState('networkidle')
  assert.equal(await panel.locator('.lanes article').count(),2)
  assert.equal(errors.length,0)
  assert.equal(await page.evaluate(()=>sessionStorage.length+localStorage.length),0)
  console.log('PASS: real admin, two API nodes, one worker, two lanes, refresh, no browser storage')
} finally {
  await browser.close()
}
