const $ = (id) => document.getElementById(id)
const params = new URLSearchParams(location.search)
const view = params.get('view')
const back = document.querySelector('.back')
if (params.get('from') === 'admin') {
  back.href = './admin/index.html'
  back.textContent = '返回管理平台'
}
const sessionUpdates = window.BroadcastChannel
  ? new BroadcastChannel('rerag-auth')
  : null
if (sessionUpdates) sessionUpdates.onmessage = () => location.replace(back.href)
const format = (s) => new Date(s).toLocaleString('zh-CN', { hour12: false })
let actor = ''

function showError(err) {
  $('error').textContent = err.message
  $('error').hidden = false
  $('error').scrollIntoView({ block: 'nearest' })
}
async function request(path, method = 'GET', body) {
  const headers = { 'X-Rerag-Browser': '1', 'Content-Type': 'application/json' }
  if (actor) headers['X-User-Id'] = actor
  const r = await fetch('./api/v1/auth/' + path, {
    method,
    headers,
    body: JSON.stringify(body),
    cache: 'no-store',
    redirect: 'error',
    signal: AbortSignal.timeout(15000),
  })
  if (!r.ok)
    throw Error(
      {
        401: '凭据不正确或已失效，请核对账号和验证码，或重新登录。',
        403: '当前账号无法执行此操作。',
        404: '该会话已失效，请刷新。',
        422: '请使用不同于原密码、账号或设置码的 12 至 128 位新密码。',
        429: '操作过于频繁，请在 5 分钟后重试。',
      }[r.status] || '操作未完成，请检查服务状态。',
    )
  return r.headers.get('Content-Type')?.includes('application/json')
    ? r.json()
    : null
}

function row(title, detail) {
  const line = document.createElement('div'),
    text = document.createElement('div'),
    sub = document.createElement('small')
  line.className = 'row'
  text.textContent = title
  sub.textContent = detail
  text.append(sub)
  line.append(text)
  return line
}
const labels = {
  KEY_ISSUED: '签发应用令牌',
  KEY_REVOKED: '撤销应用令牌',
  LOGIN_PASSWORD: '密码登录',
  LOGIN_SSO: '企业登录',
  LOGOUT: '退出登录',
  INVITE: '签发设置码',
  CHANGE: '修改密码',
  SET_PASSWORD: '设置或找回密码',
  DENIED: '验证未通过',
  SSO_DENIED: '企业身份未通过验证',
  REVOKE: '强制下线',
}
async function refresh() {
  $('error').hidden = true
  const all = $('all').checked
  const suffix = '?all=' + all
  $('sessions').replaceChildren()
  $('events').replaceChildren()
  const [devices, events] = await Promise.all([
    request('sessions' + suffix),
    request('events' + suffix),
  ])
  if (all !== $('all').checked) return
  for (const d of devices) {
    const line = row(
      d.actor +
        ' · ' +
        (d.current ? '本设备 · ' : '') +
        (d.mode === 'SSO' ? '企业登录' : '密码登录'),
      '最近活动 ' +
        format(d.seen) +
        ' · 登录时间 ' +
        format(d.created) +
        ' · ' +
        d.device,
    )
    const revoke = document.createElement('button')
    revoke.textContent = d.current ? '退出本设备' : '强制下线'
    revoke.onclick = async () => {
      if (!confirm('确认终止 ' + d.actor + ' 的这个会话？')) return
      try {
        if (d.current) return await exit()
        await request('sessions/' + d.id, 'DELETE')
        await refresh()
      } catch (e) {
        showError(e)
      }
    }
    line.append(revoke)
    $('sessions').append(line)
  }
  for (const event of events)
    $('events').append(
      row(
        event.actor +
          ' · ' +
          (labels[event.action] || event.action) +
          (event.target !== event.actor ? ' · ' + event.target : ''),
        format(event.at) + ' · ' + event.remote,
      ),
    )
}
async function listKeys() {
  const keys = await request('keys')
  $('keys').replaceChildren()
  for (const key of keys) {
    const line = row(key.label, '到期时间 ' + format(key.expires))
    const remove = document.createElement('button')
    remove.textContent = '撤销'
    remove.onclick = async () => {
      if (!confirm('撤销令牌将立即停止对应应用的访问，确认继续？')) return
      try {
        await request('keys/' + key.id, 'DELETE')
        $('hide').click()
        await Promise.all([refresh(), listKeys()])
      } catch (e) {
        showError(e)
      }
    }
    line.append(remove)
    $('keys').append(line)
  }
}
$('keyform').onsubmit = async (e) => {
  e.preventDefault()
  const submit = e.submitter
  submit.disabled = true
  try {
    const value = await request('keys', 'POST', {
      label: $('label').value.trim(),
      days: Number($('days').value),
      password: $('current').value,
    })
    $('keyform').reset()
    $('keyform').closest('details').open = false
    $('once').hidden = false
    $('keyvalue').value = value.code
    await Promise.all([refresh(), listKeys()])
  } catch (err) {
    showError(err)
  } finally {
    submit.disabled = false
    $('current').value = ''
  }
}
$('keyvalue').onfocus = () => $('keyvalue').select()
$('hide').onclick = () => {
  $('keyvalue').value = ''
  $('once').hidden = true
}
async function exit() {
  await request('logout', 'POST')
  sessionUpdates?.postMessage('changed')
  location.replace(back.href)
}
$('exit').onclick = () => exit().catch(showError)
$('refresh').onclick = $('all').onchange = () => refresh().catch(showError)
$('change').onclick = () => {
  const href = new URL(location.href)
  href.searchParams.set('view', 'change')
  location.assign(href)
}
$('recovery').onfocus = () => $('recovery').select()
$('saved').onchange = () => ($('done').disabled = !$('saved').checked)
$('done').onclick = () => {
  $('recovery').value = ''
  location.replace(back.href)
}
window.addEventListener('pagehide', () => {
  $('hide').click()
  $('keyform').reset()
  $('recovery').value = ''
  $('form').reset()
})
window.addEventListener('pageshow', (e) => {
  if (e.persisted) location.reload()
})
$('form').onsubmit = async (e) => {
  e.preventDefault()
  if ($('submit').disabled) return
  $('submit').disabled = true
  $('error').hidden = true
  try {
    if ($('password').value !== $('confirm').value)
      throw Error('两次输入的密码不一致。')
    const changed = $('actor').value.trim()
    const data = await request(
      view === 'change' ? 'change' : 'activate',
      'POST',
      {
        actor: $('actor').value.trim(),
        code: $('code').value,
        password: $('password').value,
      },
    )
    $('form').reset()
    $('setup').hidden = true
    $('receipt').hidden = false
    $('recovery').value = data.code
    if (actor === changed) sessionUpdates?.postMessage('changed')
  } catch (err) {
    showError(err)
  } finally {
    $('submit').disabled = false
  }
}

async function init() {
  const status = await request('status')
  actor = status.actor
  if (['activate', 'recover', 'change'].includes(view)) {
    if (!status.local) throw Error('请在企业身份平台管理密码。')
    if (view === 'recover') {
      $('heading').textContent = '找回密码'
      $('proof').textContent = '恢复码或管理员签发的一次性设置码'
      $('hint').textContent =
        '使用上次设置密码时保存的恢复码。遗失后请联系管理员核实身份并重置密码。'
    } else if (view === 'change') {
      if (!actor) throw Error('请先登录，再修改密码。')
      $('actor').value = actor
      $('actor').readOnly = true
      $('code').autocomplete = 'current-password'
      $('heading').textContent = '修改密码'
      $('proof').textContent = '当前密码'
      $('hint').textContent =
        '修改后会退出所有设备，撤销临时 API 令牌，并生成新的恢复码。'
    }
    $('setup').hidden = false
    return
  }
  if (!actor) throw Error('登录已过期，请返回登录。')
  $('owner').textContent = actor
  $('security').hidden = false
  $('admin').hidden = !status.admin
  $('change').hidden = !status.local
  await refresh()
  if (status.keys) {
    $('apps').hidden = false
    await listKeys()
  }
}
init().catch(showError)
