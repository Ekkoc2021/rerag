import { chromium } from 'playwright-core'
import assert from 'node:assert/strict'
const url = new URL('../../evaluation/meeting/reports/s25/index.html', import.meta.url)
const browser = await chromium.launch({
  headless: true,
  executablePath: process.env.RERAG_CHROME || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',
})
try {
  const page = await browser.newPage()
  const errors = []
  page.on('pageerror', (e) => errors.push(e.name))
  page.on('request', (r) => {
    if (!r.url().startsWith('file://')) errors.push('remote')
  })
  await page.goto(url.href)
  assert.equal(await page.locator('article').count(), 4)
  assert.match(await page.locator('#view').innerText(), /青杉小组/)
  await page.locator('#run').selectOption('7')
  assert.equal(await page.locator('nav button').count(), 60)
  await page.locator('#filter').selectOption('fail')
  assert.equal(await page.locator('nav button').count(), 0)
  await page.locator('#run').selectOption('6')
  assert.equal(await page.locator('nav button').count(), 1)
  await page.locator('#run').selectOption('0')
  await page.locator('#find').fill('S02')
  assert.equal(await page.locator('nav button').count(), 1)
  await page.locator('#run').selectOption('1')
  assert.equal(await page.locator('nav button').count(), 0)
  await page.locator('#filter').selectOption('all')
  assert.equal(await page.locator('article strong.bad').count(), 0)
  assert.equal(await page.locator('article').count(), 2)
  await page.setViewportSize({ width: 390, height: 844 })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  assert.deepEqual(errors, [])
  console.log('Offline report, task filter, responsive view and before/after comparison passed')
} finally {
  await browser.close()
}
