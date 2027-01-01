// Real browser integration. Run from repository root with the online academy already running.
import assert from 'node:assert/strict'
import { chromium } from 'playwright-core'
import { useProjectTemp } from './project-temp.mjs'
useProjectTemp()
const browser = await chromium.launch({
  headless: true,
  executablePath: process.env.CHROME_PATH || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',
})
const url = 'http://127.0.0.1:18180/learn/'
const errors = []
const shots = process.env.RERAG_SHOTS
try {
  for (const width of [1360, 390]) {
    const page = await browser.newPage({ viewport: { width, height: 850 } })
    page.setDefaultTimeout(8000)
    page.on('pageerror', (e) => errors.push(e.message))
    page.on('console', (c) => {
      if (c.type() === 'error') errors.push(c.text().slice(0, 140))
    })
    const el = (s) => page.locator(s)
    const click = (text) => page.getByText(text, { exact: true }).first().click()
    const open = async (path) => {
      await page.goto(url + '#' + path)
      await page.waitForTimeout(180)
    }
    const verify = async (name) => {
      await page.waitForTimeout(130)
      const extra = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)
      if (shots) await page.screenshot({ path: shots + '/' + name + width + '.png' })
      assert(extra <= 1, name + ' overflow ' + extra)
    }
    await open('home')
    await el('.hero').waitFor()
    await verify('home')
    assert.equal(await el('#question').isVisible(), false)
    for (const [i, id] of [
      [0, 'B01'],
      [1, 'F04'],
      [2, 'G02'],
    ]) {
      await el('.tracks button').nth(i).click()
      await click(id)
      await el('dialog summary').first().click()
      if (id === 'B01') {
        await el('dialog summary').last().click()
        assert((await el('dialog td').count()) > 0)
      }
      assert.match(await el('dialog').innerText(), /HTTP 200/)
      await page.keyboard.press('Escape')
    }
    await click('开始第一课')
    await el('.lesson').waitFor()
    await verify('route')
    await el('.lesson textarea').fill('渠道是业务条件。')
    await el('.lesson .primary').click()
    await page.reload()
    await el('.lesson').waitFor()
    assert.equal(await el('.lesson textarea').inputValue(), '渠道是业务条件。')
    assert.match(await el('.lesson .primary').innerText(), /撤销/)
    if (width < 700) await el('.mobile.text').click()
    await el('.days a').last().click()
    await el('.lesson').getByText('完成一场可核验的演示').waitFor()
    await open('books/search')
    await el('input[type=search]').fill('RRF')
    assert((await el('.book').count()) > 1)
    await open('books/theory08')
    await page.waitForFunction(() => document.querySelector('.diagram img')?.naturalWidth > 0)
    await verify('diagram')
    await open('books/source07')
    await el('.anchors summary').first().click()
    assert((await el('.line.marked').count()) > 0)
    await verify('source')
    await open('code/19')
    assert.match(await el('pre').first().innerText(), /TODO 5/)
    await el('details summary').last().click()
    await verify('code')
    await open('interview/Q041')
    await el('textarea:visible').first().fill('把两路结果按倒数名次融合。')
    await click('接受追问')
    await el('textarea:visible').last().fill('同一路出现两次只算一次。')
    await el('input[type=radio]').first().check()
    await click('对照答案')
    await verify('interview')
    for (const box of await el('input[type=checkbox]:visible').all()) await box.check()
    await el('section .primary:visible').click()
    await page.getByText('已记录 1 分', { exact: false }).waitFor()
    await open('health')
    await click('探测真实课程接口')
    await page.getByText('课程接口可用', { exact: false }).waitFor()
    await verify('health')
    await open('lab')
    await verify('lab')
    async function run() {
      const pending = page.waitForResponse((r) => r.url().endsWith('/lab/study'), { timeout: 158000 })
      await el('form .primary').click()
      const response = await pending
      assert.equal(response.status(), 200)
      const r = await response.json()
      await page.getByText(r.response.traceId, { exact: false }).waitFor()
      return r
    }
    const report = await run()
    await el('.rankMap').scrollIntoViewIfNeeded()
    await el('.ranks tr').nth(2).click()
    await verify('rank')
    await el('.ranks tr').nth(2).scrollIntoViewIfNeeded()
    await page.locator('.rankMap').scrollIntoViewIfNeeded()
    await verify('chart')
    for (let i = 1; i < 4; i++) {
      await el('main .filters button').nth(i).click()
      if (i === 2 && report.prompts.length)
        assert((await el('pre.wrap').first().innerText()).includes(report.options.question))
    }
    await click('固定基线')
    await el('.tuning input[type=checkbox]').first().uncheck()
    const changed = await run()
    assert(changed.searches.every((s) => !s.vectorAvailable))
    assert.match(await el('.comparison').innerText(), /向量检索/)
    const downloading = page.waitForEvent('download')
    await page.locator('section button').filter({ hasText: '导出' }).first().click()
    const file = await downloading
    assert.match(file.suggestedFilename(), /\.json$/)
    await open('home')
    await open('lab')
    assert(await el('.comparison').isVisible())
    console.log(
      JSON.stringify({
        width,
        first: report.response.outcome,
        second: changed.response.outcome,
        checks:
          'home,3 cases,60 days,notes,reload,search,svg,source,java,quiz,health,lab,comparison,download',
      }),
    )
    await page.close()
  }
  assert.deepEqual(errors, [])
} finally {
  await browser.close()
}
