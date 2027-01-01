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
  await page.locator('input[autocomplete=username]').waitFor()
  const tokenMode = page.getByRole('button', { name: '使用访问令牌', exact: true })
  if (await tokenMode.isVisible()) await tokenMode.click()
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
// Read-only mode avoids submitting new repair orders during a capacity review.
async function checkRelations() {
  const page = await open('staff')
  await page.locator('aside a[href="#meeting"]').click()
  await check(page, '维修分工', '青杉小组')
  await page.getByText('同题对照实验').click()
  await page.getByLabel('实验组合').selectOption('VERIFIED')
  await button(page, '运行一次').click()
  await page.getByText(/调用 0 次 · 0 Token/).waitFor()
  const proof = page.locator('article').filter({ hasText: 'VERIFIED ·' })
  const content = await proof.innerText()
  for (const key of ['meet20-place', 'meet20-serial', 'meet20-owner', '[1]', '[2]', '[3]']) {
    assert.ok(content.includes(key), key)
  }
  await page.setViewportSize({ width: 390, height: 844 })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.close()
  assert.deepEqual(failed, [])
  console.log(
    JSON.stringify({
      browser: browser.version(),
      checks: ['formal', 'VERIFIED', 'citations', '390px'],
      failed,
    }),
  )
}

async function checkOrders() {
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
  const tech = await open('staff')
  await tech.locator('aside a[href="#meeting"]').click()
  await page.getByText('同题对照实验').click()
  await page.getByLabel('实验组合').selectOption('D')
  await button(page, '运行一次').click()
  await page.getByText(/Token · 核验/).waitFor({ timeout: 155000 })
  await tech.getByText('设备台账与扫描单核对').click()
  await tech
    .locator('.assets')
    .getByText(/湖光投影仪/)
    .first()
    .waitFor()
  assert.equal(await page.locator('.assets').count(), 0)
  await page.getByLabel('确认资产').selectOption('QS-SY-01')
  await button(page, '生成报修草稿').click()
  const myOrder = page.locator('.orders article').first()
  await button(myOrder, '确认提交报修').waitFor()
  const id = (await myOrder.locator('small').innerText()).split(' ')[1]
  assert.match(id, /^[0-9a-f-]{36}$/)
  await button(myOrder, '确认提交报修').click()
  await myOrder.getByText(/等待受理/).waitFor()
  await button(tech, '刷新工单').click()
  const assigned = tech.locator('.orders article').filter({ hasText: id })
  await assigned.getByText(/石榴小组/).waitFor()
  await button(assigned, '确认受理').click()
  await assigned.getByLabel('处理方式').selectOption('SPARE')
  await button(assigned, '登记处理结果').click()
  await assigned.getByText(/待报修人复核/).waitFor()
  await button(page, '刷新工单').click()
  await button(myOrder, '复核并结案').click()
  await myOrder.getByText(/已复核结案/).waitFor()
  assert.doesNotMatch(await myOrder.innerText(), /石榴小组/)
  await page.close()
  await check(tech, '查巡检单', '350')
  assert.ok((await tech.locator('.desk .response').innerText()).includes('@ocr-'))
  await tech.close()
  assert.deepEqual(failed, [])
  console.log(
    JSON.stringify({
      browser: browser.version(),
      checks: [
        'roles',
        'capacity',
        'handoff',
        'ledger',
        'ocr',
        '390px',
        'trial',
        'inventory',
        'dispatch',
        'review',
      ],
      id,
      failed,
    }),
  )
}

try {
  if (process.argv.includes('--relations')) await checkRelations()
  else await checkOrders()
} finally {
  await browser.close()
}
