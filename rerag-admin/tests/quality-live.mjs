// Uses real calls and keeps immutable history. The temporary release is withdrawn in finally.
import assert from 'node:assert/strict'
import { readFileSync, writeFileSync } from 'node:fs'
import { randomUUID } from 'node:crypto'
import { setTimeout as pause } from 'node:timers/promises'
const base = 'http://127.0.0.1:18080/api/v1/'
const id = 'quote-' + randomUUID().slice(0, 8)
const candidate = id + '@1'
const baseline = 'course-guide@1'
async function status(users, path, body, method = 'POST', actor = 'curator') {
  const response = await fetch(base + path, {
    method,
    redirect: 'error',
    signal: AbortSignal.timeout(30000),
    headers: {
      'Content-Type': 'application/json',
      'X-User-Id': actor,
      Authorization: 'Bearer ' + users[actor],
    },
    body: JSON.stringify(body),
  })
  return response.status
}
// Explicit opt-in only. One uncached pass over the repository's 60 development cases.
export async function developmentSet({
  open,
  go,
  button,
  target,
  checks,
  users,
  send,
  dialog,
  field,
  outcome,
}) {
  const admin = await open('curator')
  const form = dialog(admin)
  const key = 'lab-regression'
  const ref = 'course-guide@1'
  try {
    await go(admin, 'quality')
    target('import development JSONL')
    const overview = await send(users, 'curator', 'quality')
    let dataset = overview.datasets.find((d) => d.key === key && d.version === 1)
    const lines = readFileSync(new URL('../../evaluation/lab/cases.jsonl', import.meta.url), 'utf8')
      .trim()
      .split(/\r?\n/)
    const items = lines.map((line) => ({ asOf: '2026-06-01T00:00:00Z', ...JSON.parse(line) }))
    assert.equal(items.length, 60)
    if (!dataset) {
      await button(admin, '评测题集').click()
      await button(admin, '新建题集').click()
      await field(form, '题集标识').fill(key)
      await field(form, '题集名称').fill('开发题 · 课程与业务')
      await form.locator('input[type=file]').setInputFiles({
        name: 'cases.jsonl',
        mimeType: 'application/json',
        buffer: Buffer.from(items.map((item) => JSON.stringify(item)).join('\n')),
      })
      await form.getByLabel('切换题目').locator('option').nth(59).waitFor({ state: 'attached' })
      dataset = await outcome(admin, 'quality/datasets', () => button(form, '保存题集版本').click())
      await admin.locator('dialog').waitFor({ state: 'hidden' })
      await button(admin, '评测任务').click()
    }
    assert.equal(dataset.size, 60)
    assert.ok(
      !overview.runs.some(
        (r) =>
          r.dataset === dataset.id &&
          r.candidate === ref &&
          r.status !== 'CANCELLED' &&
          r.status !== 'FAILED',
      ),
      'existing development run',
    )
    target('launch 60 single-version trials')
    await button(admin, '新建评测').click()
    await field(form, '候选版本', 'select').selectOption(ref)
    await field(form, '验收题集', 'select').selectOption(dataset.id)
    const run = await outcome(admin, 'quality/runs', () => button(form, '开始评测').click())
    assert.equal(run.total, 60)
    checks.push('60 tasks accepted ' + run.id)
  } finally {
    await admin.close()
  }
}

// Verify the immutable report and extract unsuccessful cases without modifying the source.
export async function reviewSet({
  open,
  go,
  button,
  checks,
  target,
  users,
  send,
  dialog,
  row,
  field,
  outcome,
}) {
  const admin = await open('curator')
  const get = (path) => send(users, 'curator', path)
  try {
    target('review completed development run')
    const overview = await get('quality')
    const original = overview.datasets.find((d) => d.key === 'lab-regression' && d.version === 1)
    const run = overview.runs.find(
      (r) => r.dataset === original.id && r.status === 'COMPLETE' && !r.baseline,
    )
    const report = await get('quality/runs/' + run.id)
    assert.equal(report.results.length, 60)
    const failed = report.results.filter((r) => !r.passed).map((r) => r.example)
    assert.equal(failed.length, 60 - run.summary.candidate.passed)
    const safe = {
      id: run.id,
      created: run.created,
      epoch: run.epoch,
      pipeline: run.pipeline,
      candidate: run.candidate,
      dataset: original.key + '@' + original.version,
      rules: original.rules,
      summary: run.summary,
      results: report.results.map(
        ({ example, outcome, reason, passed, missing, firstRank, retrieved, ms }) => ({
          example,
          outcome,
          reason,
          passed,
          missing,
          firstRank,
          retrieved,
          ms,
        }),
      ),
    }
    writeFileSync('.m2/quality-report.json', JSON.stringify(safe, null, 2) + '\n')
    await go(admin, 'quality')
    await button(row(admin, run.id.slice(0, 8)), '查看报告').click()
    await button(admin, '导出报告').waitFor()
    await admin.getByLabel('筛选结果').selectOption('未通过')
    assert.equal(
      await admin.locator('tbody tr').filter({ hasText: '查看明细' }).count(),
      Math.min(failed.length, 10),
    )
    await admin.screenshot({
      path: '.m2/admin-quality-failures.png',
      animations: 'disabled',
      fullPage: true,
    })
    for (const width of [390, 1440]) {
      await admin.setViewportSize({ width, height: 900 })
      assert.ok(
        await admin.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
        'report overflow',
      )
    }
    checks.push('development report, filtered ' + failed.length + ' failed cases')
    if (!failed.length) return
    target('extract regression set')
    const key = 'followup-' + run.id.slice(0, 8)
    let derived = overview.datasets.find((d) => d.key === key)
    if (!derived) {
      await button(admin, '提取问题题目（' + failed.length + '）').click()
      const form = dialog(admin)
      await field(form, '题集标识').fill(key)
      await field(form, '题集名称').fill('开发题 · 待改进集')
      derived = await outcome(admin, 'quality/datasets', () => button(form, '保存题集版本').click())
      await admin.locator('dialog').waitFor({ state: 'hidden' })
    }
    const copy = await get('quality/datasets/' + derived.id)
    assert.deepEqual(
      copy.cases.map((c) => c.id),
      failed,
    )
    assert.equal((await get('quality/datasets/' + original.id)).cases.length, 60)
    checks.push('follow-up set ' + key + '; original remains 60')
  } finally {
    await admin.close()
  }
}

export async function quality({
  open,
  go,
  users,
  button,
  checks,
  target,
  send,
  dialog,
  row,
  field,
  outcome,
  confirmation,
}) {
  const admin = await open('curator')
  const get = (path) => send(users, 'curator', path)
  const write = (path, body) => send(users, 'curator', path, 'POST', body)
  const registry = () => get('governance')
  const click = (name) => button(admin, name).click()
  const done = () => admin.locator('dialog[open]').waitFor({ state: 'hidden' })
  const form = dialog(admin)
  const release = async () => ({ ref: candidate, revision: (await registry()).revision })
  let job
  try {
    await go(admin, 'quality')
    target('quality role boundary and test agent')
    assert.equal(await status(users, 'quality', undefined, 'GET', 'learner'), 403)
    const config = await registry()
    assert.ok(config.catalog.agents[baseline] && config.catalog.agents['course-guide@2'])
    const draft = {
      ...config.catalog.agents['course-guide@2'],
      name: '资费验收助手',
      audience: '营业厅坐席',
    }
    await write('governance/agents', { revision: config.revision, id, item: draft })
    target('create versioned dataset')
    await click('评测题集')
    await click('新建题集')
    await field(form, '题集标识').fill(id)
    await field(form, '题集名称').fill('营业厅资费与时效')
    await button(form, '载入营业厅示例').click()
    const dataset = await outcome(admin, 'quality/datasets', () => button(form, '保存题集版本').click())
    await done()
    assert.equal(dataset.size, 3)
    const { cases } = await get('quality/datasets/' + dataset.id)
    const spec = { name: dataset.name, key: id, rules: dataset.rules, previous: 0, cases }
    assert.equal(await status(users, 'quality/datasets', spec), 409)
    assert.equal(
      await status(users, 'quality/datasets', {
        ...spec,
        previous: 1,
        cases: [{ ...cases[0], grantedSpaces: ['foreign'] }],
      }),
      403,
    )
    checks.push('dataset ' + id + ' 3 labels; access 403, conflict 409')
    target('configure real gate and reject untested release')
    await click('发布门禁')
    await click('设置发布门禁')
    await field(form, '受保护', 'select').selectOption(id)
    await field(form, '验收题集', 'select').selectOption(dataset.id)
    await field(form, '对照版本', 'select').selectOption(baseline)
    await field(form, '变更原因', 'textarea').fill('核对资费的时间边界与拒答，保留对照证据')
    await outcome(admin, 'quality/gates', () => confirmation(admin, () => button(form, '保存门禁').click()))
    await done()
    assert.equal(await status(users, 'governance/publish', await release()), 412)
    checks.push('unassessed release blocked by server 412')
    target('paired run')
    await click('评测任务')
    await click('新建评测')
    await field(form, '候选版本', 'select').selectOption(candidate)
    assert.equal(await field(form, '验收题集', 'select').inputValue(), dataset.id)
    assert.equal(await field(form, '对照版本', 'select').inputValue(), baseline)
    const submitted = admin.waitForRequest(
      (r) => r.url().endsWith('/quality/runs') && r.method() === 'POST',
    )
    job = await outcome(admin, 'quality/runs', () => button(form, '开始评测').click())
    await done()
    const payload = (await submitted).postDataJSON()
    const retry = await write('quality/runs', payload)
    assert.equal(job.id, retry.id)
    assert.equal(await status(users, 'quality/runs', { ...payload, baseline: null }), 409)
    const report = () => get('quality/runs/' + job.id)
    let result = await report()
    target('finish six real answers')
    for (let i = 0; i < 110 && ['QUEUED', 'RUNNING'].includes(result.run.status); i++) {
      await pause(4000)
      result = await report()
    }
    assert.equal(result.run.status, 'COMPLETE', result.run.failure || 'did not finish')
    const summary = result.run.summary
    assert.equal(result.results.length, 6)
    assert.ok(summary.candidate.tokens > 0 && summary.baseline.tokens > 0)
    assert.equal(summary.candidate.cost, null)
    checks.push('report ' + job.id + ' ' + JSON.stringify(summary))
    target('compare results and export')
    await click('刷新')
    await button(row(admin, candidate), '查看报告').click()
    await button(admin, '导出报告').waitFor()
    const exported = admin.waitForEvent('download')
    await click('导出报告')
    await (await exported).delete()
    const testRow = row(admin, 'B01')
    await button(testRow, '查看明细').click()
    await form.locator('.trial').nth(1).waitFor()
    target('dispute blocks release')
    await field(form, '复核说明', 'textarea').fill('验收演练，核对营业厅证据与金额')
    const review = 'quality/runs/' + job.id + '/reviews/B01'
    await outcome(admin, review, () => button(form, '保存复核').click())
    await form.getByText(/有问题 · curator/).waitFor()
    assert.equal((await report()).run.issues, 1)
    assert.equal(await status(users, 'governance/publish', await release()), 412)
    assert.equal(
      await status(users, review, { previous: 0, verdict: 'CONFIRMED', note: 'stale' }, 'PUT'),
      409,
    )
    target('resolve human review')
    await field(form, '人工结论', 'select').selectOption('CONFIRMED')
    await field(form, '复核说明', 'textarea').fill('已结束人工拦截演练，保留系统评分')
    await outcome(admin, review, () => button(form, '保存复核').click())
    await form.getByText(/已确认 · curator/).waitFor()
    await admin.keyboard.press('Escape')
    await done()
    assert.equal((await report()).run.issues, 0)
    const blocked = summary.blockers.length > 0
    assert.equal(await status(users, 'governance/publish', await release()), blocked ? 412 : 200)
    if (!blocked) await write('governance/withdraw', await release())
    checks.push(
      'review 412; stale review 409; release after review ' +
        (blocked ? 'blocked by metrics' : 'passed then withdrawn'),
    )
    target('cancel queued task')
    const task = await write('quality/runs', { ...payload, requestId: randomUUID(), baseline: null })
    const cancelled = await write('quality/runs/' + task.id + '/cancel', {})
    assert.equal(cancelled.status, 'CANCELLED')
    checks.push('cancelled single-version run')
  } finally {
    const state = await registry()
    if (state.catalog.active[id] === candidate) await write('governance/withdraw', await release())
    await admin.close()
  }
}
