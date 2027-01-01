import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { join } from 'node:path'
import { root } from '../../../scripts/academy/runtime.mjs'

// Only a local file and the offline learning UI. No Kafka, Java or shared services.
async function checkSteps(view) {
  await view.locator('figure').getByText('rerag.ingestion.v1', { exact: true }).waitFor()
  assert.equal(await view.locator('.broker').count(), 3)
  assert.equal(await view.locator('.slot').count(), 9)
  const steps = [
    ['write', 1, 41, 41, 41],
    ['sync', 3, 42, 41, 41],
    ['read', 3, 42, 42, 41],
    ['save', 3, 42, 42, 42],
    ['fail', 3, 42, 42, 42],
  ]
  for (const [id, copies, hw, position, committed] of steps) {
    await view.locator('label:has(#' + id + ')').click()
    assert.equal(await view.locator('.note:visible').count(), 1, id)
    assert.equal(await view.locator('.records .record:visible').count(), copies, id)
    const actual = await view.locator('.positions strong:visible span:visible').allTextContents()
    assert.deepEqual(actual, [hw, position, committed].map(String), id)
    const leader = id === 'fail' ? '.b1' : '.b3'
    assert.equal(await view.locator(leader + ' .p2 b:visible').innerText(), 'Leader')
    const overflow = await view
      .locator('body')
      .evaluate((body) =>
        [body, ...body.querySelectorAll('.slot, .broker, .positions>div, .machine')].some(
          (e) => e.scrollWidth > e.clientWidth + 1,
        ),
      )
    assert(!overflow, id + ' diagram overflow')
  }
}

export async function checkGuide(browser, width, base) {
  const page = await browser.newPage({ viewport: { width, height: 950 } })
  page.setDefaultTimeout(6000)
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  await page.goto(pathToFileURL(join(root, 'docs/field78/kafka-cluster.html')).href)
  await checkSteps(page)
  assert(await page.locator('#rocket').isVisible())
  assert.equal(
    await page
      .locator('a[href^="#"]')
      .evaluateAll(
        (links) => links.filter((a) => !document.getElementById(a.hash.slice(1))).length,
      ),
    0,
  )
  await page.goto(base + '#field/73')
  const frame = page.locator('iframe[title="Kafka 三副本消息路径"]')
  await frame.waitFor()
  const view = frame.contentFrame()
  await checkSteps(view)
  assert(!(await view.locator('#rocket').isVisible()))
  await page.waitForFunction(() => {
    const frame = document.querySelector('iframe')
    const figure = frame.contentDocument.querySelector('figure')
    return Math.abs(frame.clientHeight - figure.offsetHeight) < 4
  })
  assert(await page.evaluate(() => document.body.scrollWidth <= innerWidth + 1))
  const full = page.locator('figure a[href="/learn/kafka-cluster.html"]')
  assert.equal(await full.count(), 1)
  await page.goto(await full.evaluate((link) => link.href))
  await page.locator('#rocket').waitFor()
  assert.deepEqual(errors, [])
  await page.close()
  console.log('PASS · Kafka guide · local & embedded · ' + width)
}
