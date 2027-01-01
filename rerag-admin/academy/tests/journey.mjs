// Local course check. --online opts into the dedicated development DB and three synthetic manuals.
import { chromium } from 'playwright-core'
import { checkGuide } from './cluster-guide.mjs'
import { useProjectTemp } from './project-temp.mjs'
import { spawn, execFileSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'
import { openSync } from 'node:fs'
import { join } from 'node:path'
import assert from 'node:assert/strict'
import { root, available, findJava } from '../../../scripts/academy/runtime.mjs'
import { configure } from '../../../scripts/local/config.mjs'
useProjectTemp()
const online = process.argv.includes('--online')
const base = 'http://127.0.0.1:18180/learn/'
const children = []
let browser
function launch(command, args, log) {
  const proc = spawn(command, args, { cwd: root, windowsHide: true, stdio: ['ignore', log, log] })
  children.push(proc)
  return proc
}
async function wait(service, url) {
  for (let n = 0; n < 100; n++) {
    assert.equal(service.exitCode, null, 'Service failed to start')
    const status = await fetch(url, { signal: AbortSignal.timeout(2000) }).catch(() => null)
    if (status?.ok) return
    await sleep(700)
  }
  assert.fail('No readiness response from ' + url)
}
async function check(width) {
  const page = await browser.newPage({ viewport: { width, height: 910 } })
  page.setDefaultTimeout(9000)
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  const button = (name) => page.getByRole('button', { name, exact: true })
  const open = async (hash, title) => {
    await page.goto(base + '#' + hash)
    await page.getByRole('heading', { name: title, exact: true }).first().waitFor()
    const size = await page.locator('body').evaluate((el) => el.scrollWidth)
    assert.ok(size <= width + 1, hash + ' overflow at ' + width + ': ' + size)
  }
  await open('home', '从零开始 · 企业专线实训')
  await page.locator('a[href="#books/stack08"]').click()
  const lab = page.getByRole('region', { name: 'Kafka 分区实验' })
  await lab.waitFor()
  await button('取一条').click()
  await button('处理').click()
  await button('模拟重启').click()
  await button('取一条').click()
  await button('处理').click()
  await lab.getByText(/忽略这条重复通知/).waitFor()
  await button('提交位点').click()
  await lab.getByText(/共读取 2 次 · 成功入库 1 次/).waitFor()
  await lab.getByLabel('消费组').selectOption({ label: '观察组' })
  await lab.getByText(/已提交 0/).waitFor()
  await lab.getByLabel('组内人数').selectOption({ label: '4' })
  await lab.getByText('空闲 1 人').waitFor()
  await button('重置实验').click()
  await lab.getByRole('button', { name: /P1/ }).click()
  await button('取一条').click()
  await button('模拟失败').click()
  await button('提交位点').click()
  await lab.getByText('B RETRY', { exact: true }).waitFor()
  await button('推进数据库时钟').click()
  await lab.getByText('B DONE', { exact: true }).waitFor()
  await page.getByText('18 讲目录').click()
  await page.locator('.book').first().waitFor()
  assert.equal(await page.locator('.book').count(), 18)
  for (let i = 1; i <= 18; i++) {
    const id = 'stack' + String(i).padStart(2, '0')
    await page.goto(base + '#books/' + id)
    await page
      .locator('article small')
      .first()
      .filter({ hasText: 'stack70/' + id.slice(-2) })
      .waitFor()
    assert.ok((await page.locator('body').evaluate((el) => el.scrollWidth)) <= width + 1, id)
  }
  await open('field/72', '从 RocketMQ 到 Kafka 的 15 个关键问题')
  await page.locator('a[href="#field/73"]').first().click()
  await page.getByRole('heading', {name:'发一条，收一条，Kafka 里到底长什么样'}).waitFor()
  const cluster = page.frameLocator('iframe[title="Kafka 三副本消息路径"]')
  await cluster.locator('figure').getByText('rerag.ingestion.v1', { exact: true }).waitFor()
  await page.locator('a[href="#field/72"]').first().click()
  await page.locator('.lab-links a').first().waitFor()
  assert.equal(await page.locator('.lab-links a').count(), 15)
  await page.locator('.lab-links a').nth(9).click()
  await page.getByText('先预测，再核对历史真机结果').click()
  await page.getByText("fetched=3 processed=1 unsafe=3 explicit=1",{exact:true}).waitFor()
  await page.goto(base + '#books/story54')
  const graph = page.locator('.tour')
  await graph.getByText(/查找同名套餐/).click()
  await graph.getByText(/渠道和日期/).click()
  await graph.getByText(/说明缺少依据/).click()
  await graph.getByText(/已到终点/).waitFor()
  await open('design', '系统设计中心')
  await page.locator('.studio input').first().uncheck()
  await open('line', '专线业务实操')
  await button('宽带装维').click()
  await page.locator('.studio input').first().check()
  await button('核对依据').click()
  await page.getByText(/判断正确/).waitFor()
  if (online && width > 600) {
    for (const label of ['普通', '流式']) {
      if (label === '流式') await button('普通 · 切换通道').click()
      await button('发送真实请求').click()
      const pane = page.locator('.studio pre')
      await pane.waitFor({ timeout: 94000 })
      const response = await pane.innerText()
      assert.match(response, /现场通过/)
      assert.match(response, /line59-002:.*@1/)
      console.log(label, 'F1', response.split('\n').slice(0, 2).join(' '))
    }
    await page.route(
      '**/api/v1/answers/stream',
      (route) => route.fulfill({ status: 429, headers: { 'Retry-After': '2' } }),
      { times: 1 },
    )
    await button('发送真实请求').click()
    await page.getByRole('button', { name: /秒后可重试/ }).waitFor()
    assert.ok(await page.getByRole('button', { name: /秒后可重试/ }).isDisabled())
    await button('发送真实请求').waitFor()
  }
  await open('walk', '源码走读')
  await button('下一断点').click()
  await button('看断点提示').click()
  await page.locator('.studio .hint').waitFor()
  await open('extend', '二次开发')
  await page.getByText('登录门户填写申请表', { exact: false }).first().click()
  await page.getByText('可以回答', { exact: true }).waitFor()
  await open('incident', '生产故障复盘')
  await button('对齐 clientMs、ms 与等待记录').click()
  await page.getByText('复测记录', { exact: true }).waitFor()
  await button('X48').click()
  assert.equal(await page.locator('.studio textarea').count(), 0)
  await open('blind', '面试盲答')
  await page.getByLabel('本轮题量').selectOption({ label: '1' })
  await button('开始盲答').click()
  const area = page.locator('.studio')
  const hidden = async () => assert.equal(await area.getByText('主答参考').count(), 0)
  await hidden()
  await area.locator('textarea').fill('先说明试点范围并检查现行手册')
  await button('提交主答，进入追问').click()
  await hidden()
  await area.locator('textarea').fill('核对日志与对照实验')
  await button('提交追问，进入判断').click()
  await hidden()
  await area.locator('.tabs button').first().click()
  await area.getByText('追问参考', { exact: true }).waitFor()
  await button('记录 0 分并结束').click()
  await area.getByText('本轮复盘', { exact: true }).waitFor()
  await page.reload()
  await button('错题重练 · 1').click()
  await button('开始盲答').click()
  await hidden()
  await button('结束并清空本轮作答').click()
  await button('随机题库 · 150 题').click()
  await button('开始盲答').click()
  await area.getByText(/Q[0-9]{3}$/).waitFor()
  await page.close()

  assert.deepEqual(errors, [])
  console.log('PASS', width, online ? 'LAN' : 'offline')
}
try {
  for (const port of online ? [18080, 18180, 18181] : [18180])
    assert(await available(port), 'Busy port ' + port)
  if (online) {
    configure()
    const log = openSync(join(root, '.m2/local/academy-check.log'), 'w')
    const app = launch(
      findJava(),
      ['-Xmx640m', '-jar', 'rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar'],
      log,
    )
    await wait(app, 'http://127.0.0.1:18080/actuator/health')
    execFileSync(process.execPath, ['scripts/academy/publish-line.mjs', '--course'], {
      cwd: root,
      windowsHide: true,
      stdio: 'inherit',
    })
  }
  const ui = launch(
    process.execPath,
    ['scripts/start-ui.mjs', '--learn', ...(online ? ['--local', '--idea'] : ['--offline'])],
    'ignore',
  )
  await wait(ui, base + 'status')
  browser = await chromium.launch({
    executablePath: process.env.CHROME_PATH || 'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',
    headless: true,
  })
  for (const width of [1366, 390, 320]) await checkGuide(browser, width, base)
  if (!process.argv.includes('--guide')) {
    for (const width of [1366, 390]) await check(width)
  }
} finally {
  await browser?.close()
  for (const child of children.reverse()) if (child.exitCode === null) child.kill()
}
