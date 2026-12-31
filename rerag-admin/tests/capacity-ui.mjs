// Component smoke in Chrome with labelled synthetic counters. Never opens an authenticated page.
import { chromium } from 'playwright-core'
import { createServer } from 'vite'
import { strict as assert } from 'node:assert'
import { resolve } from 'node:path'

const profile = {
  node: 'fixture-api',
  sampledAt: '2026-12-30T10:00:00Z',
  fleet: {
    total: 2,
    fresh: 1,
    nodes: [
      { node: 'fixture-api', role: 'api', ageSeconds: 5, fresh: true },
      { node: 'fixture-worker', role: 'worker', ageSeconds: 39, fresh: false },
    ],
  },
  json: { active: 2, served: 19, limited: 1, rejected: 0, error: 0, meanMs: 241 },
  sse: { active: 1, served: 8, limited: 1, rejected: 0, error: 1, meanMs: 1382 },
  modelActive: 2,
  modelRejected: 1,
  hotLocal: 7,
  hotShared: 4,
  joined: 3,
  waitsExpired: 0,
}
const entry = resolve('src/main.ts').replaceAll('\\', '/')
const server = await createServer({
  server: { host: '127.0.0.1', port: 0, hmr: false },
  plugins: [
    {
      name: 'capacity-component-test',
      enforce: 'pre',
      transform(_, id) {
        if (id !== entry) return
        return `
        import {createApp, h, ref} from 'vue'
        import Panel from './components/CapacityPanel.vue'
        import './style.css'
        import './responsive.css'
        const sample=ref(${JSON.stringify(profile)})
        createApp({render: () => h(Panel, {
          sample:sample.value, busy:false,
          onRefresh:()=>{sample.value.fleet=null}
        })}).mount('#app')
      `
      },
    },
  ],
})
let browser
try {
  await server.listen()
  browser = await chromium.launch({
    executablePath:
      process.env.RERAG_CHROME || String.raw`D:\ProgramFile\other\Google\Chrome\Application\chrome.exe`,
    headless: true,
  })
  for (const width of [1280, 390]) {
    const page = await browser.newPage({ viewport: { width, height: 950 }, locale: 'zh-CN' })
    const errors = []
    page.on('pageerror', (e) => errors.push(e.message))
    page.setDefaultTimeout(15000)
    await page.route('**/mark.svg', (route) => route.fulfill({ status: 204 }))
    await page.goto(server.resolvedUrls.local[0])
    await page.getByText('1 个节点心跳过期').waitFor()
    await page.locator('summary').click()
    for (const [name, expected] of [
      ['客服与营业厅', '相同套餐问题同时涌入'],
      ['宽带装维', '工程师在楼道切换网络后只看到半句'],
      ['网络运维', '集中告警时多跳问答变慢'],
    ]) {
      await page.getByRole('button', { name }).click()
      await page.getByText(expected).waitFor()
    }
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
    if (process.env.RERAG_CAPACITY_SCREENSHOT)
      await page.screenshot({
        path: resolve(process.env.RERAG_CAPACITY_SCREENSHOT, 'fixture-' + width + '.png'),
        fullPage: true,
      })
    await page.getByRole('button', { name: '刷新统计' }).click()
    await page.getByText('心跳暂不可读').waitFor()
    assert.deepEqual(errors, [])
    await page.close()
    console.log(
      'PASS fixture',
      width,
      'px · stale heartbeat, 3 scenarios, refresh, missing heartbeat, no overflow',
    )
  }
} finally {
  await browser?.close()
  await server.close()
}
