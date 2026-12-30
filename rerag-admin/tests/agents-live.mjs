import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'

// Only for the forwarded pilot. Keep version history, but take test agents offline.
const sample = process.env.RERAG_AGENT_SAMPLE === '1'
const key = sample ? 'course' : 'check-' + randomUUID().slice(0, 8)
const modelId = key + '-flash',
  promptId = key + '-style',
  agentId = key + '-guide'
async function status(users, actor, path, body, headers = {}) {
  const reply = await fetch('http://127.0.0.1:18080/api/v1/' + path, {
    method: body ? 'POST' : 'GET',
    redirect: 'error',
    signal: AbortSignal.timeout(155000),
    body: JSON.stringify(body),
    headers: {
      'X-User-Id': actor,
      Authorization: 'Bearer ' + users[actor],
      'Content-Type': 'application/json',
      ...headers,
    },
  })
  return reply.status
}

export async function agents({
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
  confirmation,
}) {
  const admin = await open('curator')
  const view = () => send(users, 'curator', 'governance')
  const list = () => send(users, 'learner', 'agents')
  const wait = () => admin.locator('.loading').waitFor({ state: 'hidden' })
  const click = async (label) => button(admin, label).click()
  const base = await view()
  const v1 = agentId + '@1',
    v2 = agentId + '@2'
  const model = modelId + '@1',
    prompt = promptId + '@1'
  if ([model, prompt, v1].some((ref, i) => base.catalog[['models', 'prompts', 'agents'][i]][ref]))
    throw Error('Existing sample: use a fresh test ID')
  let success = false,
    learner,
    room
  async function create(kind, label, id, name, fill, source) {
    target('create ' + kind + ' ' + name)
    // A rehearsal can run against a catalog with more than one page of older releases.
    await admin.getByPlaceholder('搜索名称或版本').fill(id)
    if (source) await button(row(admin, source), '新版本').click()
    else await click('新建' + label)
    const form = dialog(admin)
    if (!source) await field(form, '标识').fill(id)
    await field(form, '显示名称').fill(name)
    if (fill) await fill(form)
    const receipt = await outcome(admin, 'governance/' + kind, () => button(form, '保存版本').click())
    await wait()
    assert.equal(receipt.target, id + (source ? '@2' : '@1'))
  }
  async function move(ref, action) {
    target(action + ' ' + ref)
    await outcome(admin, 'governance/' + (action === '下线' ? 'withdraw' : 'publish'), () =>
      confirmation(admin, () => button(row(admin, ref), action).click()),
    )
    await wait()
    const choices = (await list()).filter((item) => item.ref.startsWith(agentId + '@'))
    assert.deepEqual(
      choices.map((item) => item.ref),
      action === '下线' ? [] : [ref],
    )
    assert.ok(choices.every((x) => !('modelRef' in x || 'promptRef' in x || 'instruction' in x)))
  }
  try {
    await go(admin, 'governance')
    const other = await status(users, 'learner', 'governance')
    assert.equal(other, 403)
    assert.equal(
      await status(users, 'learner', 'governance/publish', { revision: base.revision, ref: v1 }),
      403,
    )
    assert.equal(
      await status(users, 'curator', 'governance/models', {
        revision: base.revision,
        id: 'unsupported',
        item: { model: 'not-allowed', temperature: 0, maxTokens: 512, name: 'unknown' },
      }),
      400,
    )
    await create('models', '模型配置', modelId, '低温度回答')
    assert.equal(
      await status(users, 'curator', 'governance/probe', { revision: base.revision, ref: model }),
      409,
    )
    checks.push('403, invalid model 400, stale edit 409')
    target('probe registered model')
    await outcome(admin, 'governance/probe', () => button(row(admin, model), '测试连接').click())
    await wait()
    const probe = (await view()).catalog.checks[model]
    assert.ok(probe.ok, 'model probe failed')
    checks.push('verified ' + probe.reportedModel + ' ' + probe.elapsedMs + ' ms')
    await click('提示词')
    await create('prompts', '提示词', promptId, '概念讲解')
    await create(
      'prompts',
      '提示词',
      promptId,
      '精简讲解',
      (form) =>
        field(form, '提示词正文', 'textarea').fill(
          '你是{{agent}}，为{{audience}}先给结论，使用简明的短句。',
        ),
      prompt,
    )
    await click('智能体')
    await create('agents', '智能体', agentId, '课程助手', async (form) => {
      await field(form, '模型版本', 'select').selectOption(model)
      await field(form, '提示词版本', 'select').selectOption(prompt)
      await form.getByText(/你是 课程助手/).waitFor()
    })
    const body = { question: '按基础篇，HyDE 用什么内容做向量检索？', dimensions: {} }
    const headers = { 'X-Rerag-Agent': v1 }
    assert.equal(await status(users, 'learner', 'answers', body, headers), 404)
    await move(v1, '发布')
    assert.equal(
      await status(users, 'learner', 'answers', body, { ...headers, 'X-Rerag-Strategy': 'NAIVE' }),
      400,
    )
    learner = await open('learner')
    await go(learner, 'studio')
    target('published agent real QA')
    const form = learner.locator('.studio-form')
    await field(form, '智能体', 'select').selectOption(v1)
    await form.locator('textarea').fill(body.question)
    const observed = learner.waitForResponse((r) => /\/answers(?:\/stream)?$/.test(r.url()), {
      timeout: 150000,
    })
    const answer = await outcome(learner, 'answers', () => button(learner, '发起问答').click())
    const reply = await observed
    room = reply.request().postDataJSON().conversationId
    assert.equal(await reply.headerValue('X-Rerag-Agent'), v1)
    assert.equal(answer.outcome, 'ANSWER_READY')
    assert.ok(answer.citations.length && !answer.degraded && !answer.cached)
    assert.equal(await status(users, 'learner', 'answers', reply.request().postDataJSON()), 409)
    checks.push(
      'uncached answer ' +
        answer.traceId +
        ' citations ' +
        answer.citations.length +
        ' and idempotency conflict',
    )
    await create(
      'agents',
      '智能体',
      agentId,
      '课程助手 · 精简',
      async (form) => {
        await field(form, '提示词版本', 'select').selectOption(promptId + '@2')
        await field(form, '问答策略', 'select').selectOption('ADVANCED')
      },
      v1,
    )
    await move(v2, '切换')
    assert.equal(await status(users, 'learner', 'answers', body, headers), 404)
    await move(v1, '回退')
    await move(v1, '下线')
    assert.equal(await status(users, 'learner', 'answers', body, headers), 404)
    if (sample) await move(v1, '发布')
    await click('变更记录')
    await row(admin, v1).waitFor()
    checks.push('publish, switch, rollback, withdraw and event log')
    success = true
  } finally {
    const state = await view()
    const ref = state.catalog.active[agentId]
    if (ref && !(success && sample))
      await send(users, 'curator', 'governance/withdraw', 'POST', { ref, revision: state.revision })
    if (room) await send(users, 'learner', 'conversations/' + room, 'DELETE')
    await learner?.close()
    await admin.close()
  }
}
