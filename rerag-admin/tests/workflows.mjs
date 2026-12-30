// Mutating smoke tests. Only the isolated, loopback-forwarded ReRAG pilot is supported.
import assert from 'node:assert/strict'
import { readLive } from '../../rerag-app/rerag-boot/src/main/resources/static/live.js'
import { randomUUID } from 'node:crypto'
import { setTimeout as pause } from 'node:timers/promises'
const server = 'http://127.0.0.1:18080/api/v1/'
const marker = 'admin-test-' + randomUUID().slice(0, 10)
const dialog = (page) => page.locator('dialog[open]').last()
const row = (page, text) => page.locator('tbody tr').filter({ hasText: text }).first()
const field = (parent, label, type = 'input') =>
  parent.locator('label').filter({ hasText: label }).locator(type).first()
async function send(users, actor, path, method = 'GET', body, retry = true) {
  const response = await fetch(server + path, {
    method,
    body: JSON.stringify(body),
    redirect: 'error',
    headers: {
      'X-User-Id': actor,
      Authorization: 'Bearer ' + users[actor],
      'Content-Type': 'application/json',
    },
  })
  // The lab filter rejects 429 before the controller runs. Retry cleanup once after a full window.
  if (response.status === 429 && retry) {
    await pause(61000)
    return send(users, actor, path, method, body, false)
  }
  if (response.status === 204 || response.status === 404) return null
  if (!response.ok) throw Error('verification failed ' + path.split('?')[0] + ' ' + response.status)
  return response.json()
}

async function outcome(page, part, action, expected = 200) {
  const wait = page.waitForResponse(
    (r) =>
      (new URL(r.url()).pathname.endsWith('/' + part) ||
        (part === 'answers' && r.url().endsWith('/answers/stream'))) &&
      r.request().method() !== 'GET',
    { timeout: 150000 },
  )
  await action()
  const response = await wait
  assert.equal(response.status(), expected, 'unexpected response for ' + part + ' ' + response.status())
  if (part === 'answers' && response.url().endsWith('/answers/stream')) {
    const result = await readLive(
      new Response(await response.body(), { headers: response.headers() }),
      () => {},
    )
    return result.answer
  }
  return expected === 204 ? undefined : response.json()
}
async function confirmation(page, action) {
  page.once('dialog', (box) => box.accept())
  await action()
}

async function qa({ open, go, button, checks, target }) {
  const learner = await open('learner')
  await go(learner, 'studio')
  target('knowledge QA with trace')
  const form = learner.locator('.studio-form')
  await form.locator('textarea').fill('按基础篇，HyDE 用什么内容做向量检索？')
  const result = await outcome(learner, 'answers', () => button(learner, '发起问答').click())
  assert.ok(result.traceId)
  const room = new URL(learner.url()).hash.split('thread=')[1]
  assert.ok(room)
  target('open trace')
  await button(learner, '查看轨迹').click()
  await dialog(learner).getByText(result.traceId, { exact: true }).waitFor()
  await learner.keyboard.press('Escape')
  checks.push('real QA and trace ' + result.outcome)
  target('submit learner feedback')
  await learner.getByPlaceholder('说明问题或改进建议（选填）').fill(marker)
  await outcome(learner, 'lab/feedback', () => button(learner, '有帮助').click())
  target('compare retrievers')
  await field(form, '运行模式', 'select').selectOption('rank')
  await outcome(learner, 'lab/rank', () => button(learner, '运行测试').click())
  await learner.locator('article.record').first().waitFor()
  assert.equal(await learner.locator('article.record').count(), 4)
  await field(form, '运行模式', 'select').selectOption('experiment')
  await form.locator('input[type=checkbox]').uncheck()
  await outcome(learner, 'lab/experiment', () => button(learner, '运行测试').click())
  checks.push('four rankings and retrieval-only experiment')
  await go(learner, 'history')
  target('resume and archive test conversation')
  await button(learner, '策略实验 · 最近 50 条').click()
  await button(learner, '查看摘要').first().click()
  await dialog(learner).locator('pre').waitFor()
  await learner.keyboard.press('Escape')
  await button(learner, '我的会话 · 最近 100 条').click()
  await row(learner, room).getByText('继续会话').click()
  await learner.locator('.messages article').first().waitFor()
  await go(learner, 'history')
  await outcome(
    learner,
    'conversations/' + room,
    () => confirmation(learner, () => button(row(learner, room), '归档').click()),
    204,
  )
  checks.push('history and archive')
  const reviewer = await open('curator')
  await go(reviewer, 'feedback')
  target('resolve only this feedback')
  // Resolving moves the row behind pending feedback, often onto another page.
  await reviewer.getByRole('searchbox', { name: '搜索问题、意见或轨迹编号' }).fill(result.traceId)
  await button(row(reviewer, marker), '处理反馈').click()
  await dialog(reviewer).locator('textarea').fill('管理平台联调已核对轨迹')
  await outcome(reviewer, 'admin/feedback/' + result.traceId, () => button(reviewer, '标记已处理').click())
  await button(row(reviewer, marker), '查看详情').waitFor()
  assert.equal(await row(reviewer, marker).getByText('已处理', { exact: true }).count(), 1)
  checks.push('feedback submitted and resolved')
  await learner.close()
  await reviewer.close()
}

async function withdraw(env, page, space, id) {
  const { go, button, target } = env
  await go(page, 'documents')
  target('withdraw dedicated ' + space + ' document')
  await page.getByLabel('知识空间', { exact: true }).selectOption(space)
  await page.getByPlaceholder('搜索文档编号').fill(id)
  await button(row(page, id), '版本详情').click()
  await button(page, '撤回此版本').click()
  await dialog(page).locator('input').fill(id)
  await outcome(page, 'documents/' + id, () => button(page, '确认撤回').click(), 204)
}
async function publishing(env) {
  const { open, go, button, checks, target, users } = env
  const page = await open('curator')
  const text = '# 联调试验\n\n该记录用于验证管理平台的文档发布和撤回。'
  for (const queue of [false, true]) {
    const id = marker + (queue ? '-queue' : '-direct')
    const action = queue ? '新建入库任务' : '发布文档'
    await go(page, queue ? 'jobs' : 'documents')
    target(action)
    if (!queue) await page.getByLabel('知识空间', { exact: true }).selectOption('review')
    await button(page, action).click()
    const form = dialog(page)
    await field(form, '文档编号').fill(id)
    await field(form, '知识空间', 'select').selectOption('review')
    if (queue) await form.locator('textarea').fill(text)
    else
      await form
        .locator('input[type=file]')
        .setInputFiles({ name: id + '.md', mimeType: 'text/markdown', buffer: Buffer.from(text) })
    await form.locator('textarea').waitFor()
    let created = false
    try {
      await outcome(
        page,
        queue ? 'platform/jobs' : 'knowledge-bases/review/documents',
        () => button(form, queue ? '加入队列' : '确认发布').click(),
        queue ? 202 : 201,
      )
      created = true
      if (queue) await row(page, id).getByText('已完成').waitFor({ timeout: 60000 })
      await withdraw(env, page, 'review', id)
      assert.equal(await send(users, 'curator', 'documents/' + id), null)
      checks.push(action + ' and withdrawal')
    } finally {
      if (created && (await send(users, 'curator', 'documents/' + id)))
        await send(users, 'curator', 'documents/' + id + '?version=1', 'DELETE')
    }
  }
  await page.close()
}
async function approval(env) {
  const { open, go, button, checks, target, users } = env
  const author = await open('editor')
  const reviewer = await open('approver')
  const id = 'sandbox-' + marker
  await go(author, 'submissions')
  target('submit draft')
  await button(author, '新建投稿').click()
  const form = dialog(author)
  await field(form, '文档编号').fill(id)
  await form.locator('textarea').fill('# 稿件验收\n\n此稿件只用于验证审批及沙箱撤回。')
  const draft = await outcome(author, 'lab/submissions', () => button(form, '提交审批').click())
  try {
    await row(author, id).getByText('待审批').waitFor()
    await go(reviewer, 'reviews')
    target('independent approval')
    await button(row(reviewer, id), '核对稿件').click()
    await dialog(reviewer)
      .getByText(/此稿件只用于/)
      .waitFor()
    await outcome(reviewer, 'lab/submissions/' + draft.id + '/approve', () =>
      confirmation(reviewer, () => button(reviewer, '审批通过并发布').click()),
    )
    await row(reviewer, id).getByText('已发布').waitFor()
    await withdraw(env, reviewer, 'sandbox', id)
    checks.push('submit, approve and withdraw sandbox publication')
  } finally {
    const submitted = (await send(users, 'approver', 'lab/submissions')).find(
      (item) => item.id === draft.id,
    )
    if (['PENDING', 'FAILED'].includes(submitted?.state))
      await send(users, 'approver', 'lab/submissions/' + draft.id + '/reject', 'POST', {})
    if (await send(users, 'approver', 'documents/' + id))
      await send(users, 'approver', 'documents/' + id + '?version=1', 'DELETE')
  }
  await author.close()
  await reviewer.close()
}
async function directory(env) {
  const { open, go, button, checks, target, users } = env
  const admin = await open('curator')
  const other = await open('curator')
  const role = marker + '-role'
  const dept = marker + '-team'
  const actor = 'admin-ui-probe'
  const name = '管理平台浏览器专用探针'
  const retired = { name, department: 'root', roles: [], spaces: [], enabled: false }
  const initial = await send(users, 'curator', 'iam/directory')
  const old = initial.policy.users[actor]
  if (
    old &&
    (old.enabled ||
      old.bootstrap ||
      old.name !== name ||
      old.department !== 'root' ||
      old.roles.length ||
      old.spaces.length)
  )
    throw Error('probe account occupied')
  let createdRole = false,
    createdDept = false,
    changed = false
  async function manage(kind, id, method, body) {
    const current = await send(users, 'curator', 'iam/directory')
    const path = 'iam/' + kind + '/' + id
    if (!current.policy[kind][id]) return
    if (body) await send(users, 'curator', path, method, { ...body, revision: current.revision })
    else await send(users, 'curator', path + '?revision=' + current.revision, method)
  }
  async function create(page, label, id, title) {
    await button(page, '新增' + label).click()
    const form = dialog(page)
    await field(form, label + '编号').fill(id)
    await field(form, label + '名称').fill(title)
    return form
  }
  async function find(page, id) {
    await page.getByPlaceholder('搜索编号、名称或角色').fill(id)
    return row(page, id)
  }
  try {
    await go(other, 'roles')
    await go(admin, 'roles')
    target('custom role')
    const roleForm = await create(admin, '角色', role, marker)
    await roleForm.getByText('知识查阅', { exact: true }).click()
    await roleForm.getByText(/课程知识库/).click()
    await outcome(admin, 'iam/roles/' + role, () => button(roleForm, '保存角色').click())
    createdRole = true
    target('reject stale form')
    const stale = await create(other, '角色', role, marker)
    other.expected = [409]
    await outcome(other, 'iam/roles/' + role, () => button(stale, '保存角色').click(), 409)
    await stale.getByText(/HTTP 409/).waitFor()
    await other.close()
    checks.push('stale admin update denied')
    await go(admin, 'departments')
    target('create department with inherited rights')
    const department = await create(admin, '部门', dept, marker)
    await department.locator('input[type=checkbox][value="' + role + '"]').check()
    await outcome(admin, 'iam/departments/' + dept, () => button(department, '保存部门').click())
    createdDept = true
    await go(admin, 'users')
    target('assign user to department')
    if (old) await button(await find(admin, actor), '编辑').click()
    else await create(admin, '用户', actor, name)
    const form = dialog(admin)
    await field(form, '所属部门', 'select').selectOption(dept)
    await form.locator('label.check').filter({ hasText: '启用用户' }).locator('input').check()
    await outcome(admin, 'iam/users/' + actor, () => button(form, '保存用户').click())
    changed = true
    const account = await find(admin, actor)
    await account.locator('.chip').filter({ hasText: marker }).waitFor()
    target('temporary credential')
    await confirmation(admin, () => button(account, '签发令牌').click())
    const once = dialog(admin).getByLabel('临时访问令牌')
    const secret = await once.inputValue()
    await button(admin, '已保存，关闭').click()
    assert.equal(await once.count(), 0)
    const member = await open(actor, secret)
    await go(member, 'documents')
    assert.ok(await member.locator('tbody tr').count())
    target('revoke credential')
    await outcome(admin, 'iam/users/' + actor + '/token', () =>
      confirmation(admin, () => button(account, '撤销令牌').click()),
    )
    member.expected = [401]
    await button(member, '刷新页面数据').click()
    await button(member, '登录').waitFor()
    await member.close()
    checks.push('department inheritance and live token revocation')
    await button(account, '编辑').click()
    await field(form, '所属部门', 'select').selectOption('root')
    await form.locator('label.check').filter({ hasText: '启用用户' }).locator('input').uncheck()
    await outcome(admin, 'iam/users/' + actor, () =>
      confirmation(admin, () => button(form, '保存用户').click()),
    )
    changed = false
    for (const [kind, id] of [
      ['departments', dept],
      ['roles', role],
    ]) {
      await go(admin, kind)
      target('delete unused ' + kind)
      const entry = await find(admin, id)
      await outcome(admin, 'iam/' + kind + '/' + id, () =>
        confirmation(admin, () => button(entry, '删除').click()),
      )
      if (kind === 'departments') createdDept = false
      else createdRole = false
    }
    checks.push('retire and remove unused resources')
  } finally {
    if (changed) await manage('users', actor, 'PUT', retired)
    if (createdDept) await manage('departments', dept, 'DELETE')
    if (createdRole) await manage('roles', role, 'DELETE')
  }
  await admin.close()
}
async function vectors({ open, go, target, button, checks }) {
  const admin = await open('curator')
  await go(admin, 'operations')
  target('synchronize Milvus')
  const result = await outcome(admin, 'platform/vectors', () =>
    confirmation(admin, () => button(admin, '同步向量').click()),
  )
  await admin.getByText(/Milvus 已与当前版本同步/).waitFor()
  checks.push('active vector release ' + result.epoch + ' · ' + result.count + ' vectors')
  await admin.close()
}
// Supplemental regression: Chromium generates a non-confidential, text-only PDF in memory.
async function extended(env) {
  const { open, go, target, button, checks, users } = env
  const reader = await open('learner')
  await go(reader, 'studio')
  target('diagnostic pipeline')
  const form = reader.locator('.studio-form')
  await field(form, '运行模式', 'select').selectOption('diagnose')
  await form.locator('textarea').fill('按基础篇，HyDE 用什么内容做向量检索？')
  const diagnostic = await outcome(reader, 'lab/diagnose', () => button(reader, '运行测试').click())
  assert.ok(diagnostic.diagnostic)
  await reader.locator('details[open]').filter({ hasText: '执行记录' }).locator('pre').waitFor()
  checks.push('live diagnostic steps')
  await reader.close()

  const admin = await open('curator')
  const paper = await admin.context().browser().newPage()
  await paper.setContent(
    '<h1>Internal training fixture</h1><p>This is an isolated administration workflow test for document versioning. The training identifier is Riverstone.</p>',
  )
  const buffer = await paper.pdf()
  await paper.close()
  const id = marker + '-pdf'
  await go(admin, 'documents')
  await admin.getByLabel('知识空间', { exact: true }).selectOption('review')
  target('PDF publication')
  await button(admin, '发布文档').click()
  const modal = dialog(admin)
  await field(modal, '文档编号').fill(id)
  await modal
    .locator('input[type=file]')
    .setInputFiles({ name: id + '.pdf', mimeType: 'application/pdf', buffer })
  await modal.getByText(id + '.pdf', { exact: true }).waitFor()
  let created = false
  try {
    const result = await outcome(
      admin,
      'knowledge-bases/review/documents',
      () => button(modal, '确认发布').click(),
      201,
    )
    created = true
    assert.ok(result.chunkCount > 0)
    target('new document version')
    await admin.getByPlaceholder('搜索文档编号').fill(id)
    await button(row(admin, id), '新版本').click()
    await modal.locator('textarea').fill('Training identifier updated for test version two.')
    const second = await outcome(
      admin,
      'knowledge-bases/review/documents',
      () => button(modal, '确认发布').click(),
      201,
    )
    assert.equal(second.version, 2)
    await button(row(admin, id), '版本详情').click()
    await modal.locator('article').nth(1).waitFor()
    assert.equal(await modal.locator('article').count(), 2)
    target('protect newest version')
    admin.expected = [409]
    await button(admin, '撤回此版本').first().click()
    await modal.locator('input').fill(id)
    await outcome(admin, 'documents/' + id, () => button(admin, '确认撤回').click(), 409)
    await modal.getByText(/HTTP 409/).waitFor()
    admin.expected = []
    await admin.keyboard.press('Escape')
    await button(admin, '撤回此版本').last().click()
    await modal.locator('input').fill(id)
    await outcome(admin, 'documents/' + id, () => button(admin, '确认撤回').click(), 204)
    await admin.locator('.loading').waitFor({ state: 'hidden' })
    await withdraw(env, admin, 'review', id)
    assert.equal(await send(users, 'curator', 'documents/' + id), null)
    checks.push('PDF, two versions, 409 protection and ordered withdrawal')
  } finally {
    if (created && (await send(users, 'curator', 'documents/' + id)))
      await send(users, 'curator', 'documents/' + id, 'DELETE')
    await admin.close()
  }
}
export async function exercise(env) {
  const tasks = { qa, publishing, approval, directory, vectors }
  const selected = process.argv.find((arg) => arg.startsWith('--only='))?.split('=')[1]
  if (selected === 'qualityReview') {
    const { reviewSet } = await import('./quality-live.mjs')
    await reviewSet({ ...env, send, dialog, row, field, outcome })
    return
  }
  if (selected === 'quality60') {
    const { developmentSet } = await import('./quality-live.mjs')
    await developmentSet({ ...env, send, dialog, row, field, outcome })
    return
  }
  if (selected === 'quality') {
    const { quality } = await import('./quality-live.mjs')
    await quality({ ...env, send, dialog, row, field, outcome, confirmation })
    return
  }
  if (selected === 'agents') {
    const { agents } = await import('./agents-live.mjs')
    await agents({ ...env, send, dialog, row, field, outcome, confirmation })
    return
  }
  if (selected === 'extended') {
    await extended(env)
    await vectors(env)
    return
  }
  if (selected && !tasks[selected]) throw Error('unknown test group')
  for (const [name, task] of Object.entries(tasks)) {
    if (selected && name !== selected) continue
    // A separate request window for directory changes keeps capacity available for other users.
    if (!selected && name === 'directory') await pause(61000)
    await task(env)
  }
}
