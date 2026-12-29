import { chromium } from 'playwright-core'
import assert from 'node:assert/strict'

const browser = await chromium.launch({
  headless: true,
  executablePath: process.env.RERAG_CHROME || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',
})
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 920 } })
  const errors = []
  page.on('pageerror', (e) => errors.push(e.name))
  page.on('request', (r) => {
    if (!r.url().startsWith('file://')) errors.push('external')
  })
  await page.goto(new URL('../../evaluation/telecom/reports/index.html', import.meta.url).href)
  const click = (label) => page.getByRole('button', { name: label, exact: true }).click()
  const results = page.locator('#results')
  assert.ok(await results.isHidden())
  assert.match(await page.locator('#headline').innerText(), /29 \/ 30/)
  await click('对照实测')
  assert.match(await results.innerText(), /3[0-9]{3}\.\d+ ms/)
  assert.match(await results.innerText(), /仅发布原文.*偏差/)
  assert.match(await results.innerText(), /VERIFIED_RELATIONS/)
  await page.setViewportSize({ width: 390, height: 844 })
  await click('复盘下一处偏差')
  assert.match(await page.locator('#context').innerText(), /F04/)
  assert.ok(await results.isHidden())
  await click('对照实测')
  assert.match(await results.innerText(), /GENERATION_REFUSED/)
  const visited = new Set()
  for (let i = 0; i < 30; i++) {
    visited.add(await page.locator('#context').innerText())
    if (await results.isHidden()) await click('对照实测')
    await results.locator('details').first().locator('summary').click()
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
    await click('下一题')
  }
  assert.equal(visited.size, 30)
  await click('客服与营业厅')
  await click('B05')
  await click('对照实测')
  await results.locator('summary').first().click()
  assert.match(await results.innerText(), /金额含税/)
  assert.deepEqual(errors, [])
  console.log(
    JSON.stringify({ chrome: browser.version(), cases: visited.size, widths: [1440, 390], errors }),
  )
} finally {
  await browser.close()
}
