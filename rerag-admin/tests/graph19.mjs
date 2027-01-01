// From repository root, with port 18080 forwarded to the authorized lab. No credential files.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { chromium } from 'playwright-core'

const users = Object.fromEntries(
  readFileSync(0, 'utf8')
    .trim()
    .split(/\r?\n/)
    .map((line) => {
      const separator = line.indexOf('=')
      return [line.slice(0, separator), line.slice(separator + 1)]
    }),
)
const browser = await chromium.launch({
  headless: true,
  executablePath: process.env.RERAG_CHROME || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',
})
const checks = []
const errors = []
const prefix = process.argv[2] || 'graph19-r2-'
const button = (page, name) => page.getByRole('button', { name, exact: true })
const navigate = async (page, key) => page.locator('aside a[href="#' + key + '"]').click()

async function test(actor) {
  assert.ok(users[actor], 'Missing test account')
  const page = await browser.newPage({
    viewport: { width: 1440, height: 960 },
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
  })
  page.setDefaultTimeout(12000)
  page.on('pageerror', (e) => errors.push(e.name))
  page.on('response', (r) => {
    if (r.status() >= 400) errors.push(r.status())
  })
  await page.goto('http://127.0.0.1:18080/admin/index.html')
  await page.locator('input[autocomplete=username]').waitFor()
  const tokenMode = page.getByRole('button', { name: '使用访问令牌', exact: true })
  if (await tokenMode.isVisible()) await tokenMode.click()
  await page.locator('input[autocomplete=username]').fill(actor)
  await page.locator('input[type=password]').fill(users[actor])
  await button(page, '登录').click()
  await page.locator('.metrics').waitFor()
  await navigate(page, 'graph')
  await page.locator('.graph-page').waitFor()
  const publisher = actor === 'curator'
  assert.equal(await page.locator('.graph-build').count(), Number(publisher))
  if (publisher) {
    await page.locator('.graph-build summary').click()
    const build = page.locator('.graph-build')
    await build.getByLabel('知识空间').selectOption('review')
    await build.getByLabel('文档版本').selectOption(prefix + 'room')
    await build
      .getByText(prefix + 'room', { exact: false })
      .last()
      .waitFor()
    await page.locator('.graph-build summary').click()
  }
  const input = page.getByPlaceholder('输入实体名或要查证的问题')
  await input.fill('星桥大厅')
  await page.getByLabel('业务维度 JSON').fill(JSON.stringify({ region: prefix }))
  await page.getByLabel('查询时点').fill('2032-01-10T08:00')
  await page.getByLabel('探索深度').selectOption('4')
  await button(page, '探索图谱').click()
  const paths = page.locator('.paths')
  const depot = paths.locator('.edge').filter({ hasText: '兰亭工坊' })
  await depot.waitFor()
  assert.equal((await paths.innerText()).includes('松石专线'), publisher)
  await page.locator('.neighborhood button').first().click()
  assert.equal(await page.locator('.neighborhood strong').innerText(), '星环投影机')
  await depot.click()
  await page.getByText('松柏小组 | 驻地 | 兰亭工坊', { exact: true }).first().waitFor()
  await page.setViewportSize({ width: 390, height: 844 })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.getByLabel('检索范围').selectOption({ label: '全局社群' })
  await button(page, '探索图谱').click()
  await paths.locator('article').first().waitFor()
  assert.ok((await paths.locator('article').count()) >= 2)
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  checks.push(actor + ' permissions, 4 hops, drilldown, quote, communities, 390px')
  await page.setViewportSize({ width: 1440, height: 960 })
  if (!publisher) {
    await page.getByLabel('检索范围').selectOption({ label: '局部多跳' })
    await input.fill('远帆阅览室配备的打印机归属哪个中心？')
    await button(page, '正式问答').click()
    const answer = page.locator('.panel > article.record')
    await answer.waitFor({ timeout: 160000 })
    assert.ok((await answer.innerText()).includes('文印中心'))
    assert.ok((await answer.innerText()).includes(prefix + 'auto'))
    checks.push('live answer with source')
  } else {
    await navigate(page, 'documents')
    await page.getByLabel('知识空间').selectOption('review')
    await button(page, '发布文档').click()
    for (const [file, anchor] of [
      ['mixed.pdf', 'p2'],
      ['device.png', 'p1'],
      ['device.jpg', 'p1'],
    ]) {
      await page.locator('input[type=file]').setInputFiles('.m2/s19/fixtures/' + file)
      await button(page, '预览解析与 OCR').click()
      await page
        .locator('article .chip')
        .filter({ hasText: new RegExp(anchor + '-.*@ocr-') })
        .first()
        .waitFor()
      await page.locator('article p').filter({ hasText: '350 GEL' }).first().waitFor()
      checks.push(file + ' preview')
    }
  }
  await page.close()
}
try {
  await test('curator')
  await test('reviewer')
  assert.deepEqual(errors, [])
  console.log(JSON.stringify({ browser: browser.version(), prefix, checks, errors }))
} finally {
  await browser.close()
}
