'use strict';

const $ = id => document.getElementById(id);
const kinds = {users: '用户', departments: '部门', roles: '角色'};
const labels = {
  READ: '问答与查阅', PUBLISH: '发布与撤回', SUBMIT: '沙箱投稿',
  REVIEW: '沙箱审批', AUDIT: '审计查询', OPERATE: '平台运维'
};
const mistakes = {
  400: '请检查编号、名称、权限范围和部门层级。',
  401: '身份验证失败，请检查账号与令牌，或刷新页面重新登录。',
  403: '当前身份无权执行此操作，或目标受保护。',
  404: '记录不存在，或该用户没有可撤销的令牌。',
  409: '目录已更新或存在引用冲突。请刷新目录，确认引用关系后再试。',
  429: '操作太频繁，请稍后再试。'
};
let credentials, directory, me, selected;
let kind = 'users';
let pending = false;

function element(tag, text, className) {
  const item = document.createElement(tag);
  if (text !== undefined) item.textContent = text;
  if (className) item.className = className;
  return item;
}

function button(text, action, className) {
  const item = element('button', text, className);
  item.type = 'button';
  item.onclick = action;
  return item;
}

async function request(path, method = 'GET', body) {
  const headers = {'X-User-Id': credentials.actor, Authorization: 'Bearer ' + credentials.token};
  if (body) headers['Content-Type'] = 'application/json';
  const response = await fetch('./api/v1/iam/' + path, {
    method, headers, body: body && JSON.stringify(body), cache: 'no-store',
    redirect: 'error', signal: AbortSignal.timeout(15000)
  });
  if (response.status === 401 && me) signOut();
  if (!response.ok) throw Error(mistakes[response.status] || '请求失败，HTTP ' + response.status);
  return response.json();
}

async function run(action) {
  if (pending) return;
  pending = true;
  $('notice').className = '';
  $('notice').textContent = '正在处理…';
  $('admin').inert = $('login').inert = true;
  try {
    $('notice').textContent = (await action()) || '';
  } catch (error) {
    $('notice').className = 'error';
    $('notice').textContent = error.message;
  } finally {
    pending = false;
    $('admin').inert = $('login').inert = false;
  }
}

function showEvents(events) {
  $('log').hidden = false;
  const rows = events.map(event => element('div',
    ['#' + event.revision, new Date(event.created).toLocaleString(), event.actor,
      event.operation, event.target].join('  ·  '), 'event'));
  $('events').replaceChildren(...(rows.length ? rows : [element('small', '暂无变更记录')]));
}

async function refresh(id = null) {
  directory = await request('directory');
  $('identity').textContent = [me.actor, '租户 ' + directory.tenant,
    '目录版本 ' + directory.revision, '目录管理员'].join('  ·  ');
  $('admin').hidden = false;
  selectKind(kind, id);
  showEvents(await request('events'));
}

$('login').onsubmit = event => {
  event.preventDefault();
  run(async () => {
    credentials = {actor: $('actor').value.trim(), token: $('secret').value.trim()};
    $('secret').value = '';
    me = await request('me');
    $('login').hidden = true;
    $('exit').hidden = false;
    const rights = me.access.permissions.map(p => labels[p]).join('、') || '暂无业务权限';
    $('identity').textContent = [me.actor, '租户 ' + me.tenant, rights,
      '知识空间 ' + (me.access.spaces.join('、') || '无')].join('  ·  ');
    if (me.administrator) await refresh();
    else if (me.access.permissions.includes('AUDIT')) showEvents(await request('events'));
  });
};
function signOut() {
  credentials = undefined;
  $('once').value = '';
  location.reload();
}
window.addEventListener('pageshow', event => { if (event.persisted) signOut(); });
$('exit').onclick = signOut;
$('refresh').onclick = () => run(() => refresh());
$('find').oninput = renderRecords;
$('create').onclick = () => selectRecord(null);
$('close').onclick = () => $('issued').close();
$('issued').onclose = () => { $('once').value = ''; };

function selectKind(next, id = null) {
  kind = next;
  $('find').value = '';
  $('tabs').replaceChildren(...Object.keys(kinds).map(key =>
    button(kinds[key], () => selectKind(key), key === kind ? 'selected' : '')));
  selectRecord(id);
}

function renderRecords() {
  const search = $('find').value.trim().toLowerCase();
  const rows = [];
  for (const [id, record] of Object.entries(directory.policy[kind]).sort(([a], [b]) => a.localeCompare(b))) {
    if (!(id + record.name).toLowerCase().includes(search)) continue;
    const entry = button(record.name, () => selectRecord(id), selected === id ? 'selected' : '');
    const status = record.enabled === false ? ' · 已停用' : '';
    entry.append(element('small', id + status));
    rows.push(entry);
  }
  $('records').replaceChildren(...(rows.length ? rows : [element('p', '没有匹配的记录')]));
}

function field(name, title, value, options) {
  const label = element('label', title);
  const input = element(options ? 'select' : 'input');
  input.name = name;
  input.required = true;
  if (options) {
    for (const [id, item] of Object.entries(options)) input.add(new Option(item.name + ' · ' + id, id));
  }
  input.value = value;
  if (!options) input.maxLength = name === 'code' ? 64 : 80;
  if (name === 'code') {
    input.readOnly = Boolean(selected);
    input.pattern = '[a-zA-Z0-9_\\-]+';
    input.placeholder = '英文、数字、下划线或短横线';
  }
  label.append(input);
  return label;
}

function check(name, value, title, checked) {
  const label = element('label', undefined, 'check');
  const input = element('input');
  Object.assign(input, {name, value, checked, type: 'checkbox'});
  label.append(input, title);
  return label;
}

function choices(name, title, options, values = []) {
  const group = element('fieldset');
  group.append(element('legend', title));
  for (const [value, label] of Object.entries(options)) {
    group.append(check(name, value, label, values.includes(value)));
  }
  return group;
}

function selectRecord(id) {
  selected = id;
  renderRecords();
  const record = id ? directory.policy[kind][id] : {};
  const form = $('edit');
  $('title').textContent = (id ? '编辑' : '新增') + kinds[kind];
  const locked = (kind === 'users' && directory.administrators.includes(id))
    || (kind === 'roles' && directory.builtIns.includes(id))
    || (kind === 'departments' && id === 'root');
  form.replaceChildren(field('code', '编号', id || ''), field('name', '名称', record.name || ''));
  if (kind === 'roles') {
    form.append(choices('permissions', '业务权限', labels, record.permissions));
  } else {
    const user = kind === 'users';
    const key = user ? 'department' : 'parent';
    const options = {...directory.policy.departments};
    if (!user && id) delete options[id];
    const roles = Object.fromEntries(Object.entries(directory.policy.roles)
      .map(([code, item]) => [code, item.name + ' · ' + code]));
    form.append(field(key, user ? '所属部门' : '上级部门', record[key] || 'root', options),
      choices('roles', '直接分配的角色', roles, record.roles),
      check('enabled', 'yes', '启用' + kinds[kind], record.enabled !== false));
  }
  if (kind !== 'departments') {
    const spaces = Object.fromEntries(directory.spaces.map(value => [value, value]));
    form.append(choices('spaces', '直接授予的知识空间', spaces, record.spaces));
  }
  if (locked) {
    for (const control of form.elements) control.disabled = true;
    form.append(element('small', '内置或受保护的记录，仅供查看。'));
    return;
  }
  form.append(element('small', '用户继承上级部门的角色。查阅空间取并集。发布仅限发布角色指定的空间，未指定时只使用用户直接获授的空间。'));
  const actions = element('div', undefined, 'actions');
  actions.append(element('button', '保存' + kinds[kind], 'primary'));
  if (id && kind !== 'users') actions.append(button('删除', () => mutate('DELETE'), 'danger'));
  if (id && kind === 'users' && !record.bootstrap && directory.localTokens && record.enabled) {
    actions.append(button('签发临时令牌', () => mutate('POST', '/token')),
      button('撤销令牌', () => mutate('DELETE', '/token'), 'danger'));
  }
  form.append(actions);
}

$('edit').onsubmit = event => {
  event.preventDefault();
  const data = new FormData(event.target);
  const id = data.get('code');
  if (!selected && Object.hasOwn(directory.policy[kind], id)) {
    $('notice').textContent = '编号已存在，请在左侧选择记录后编辑。';
    return;
  }
  const body = {revision: directory.revision, name: data.get('name').trim()};
  if (kind !== 'roles') {
    body.roles = data.getAll('roles');
    body.enabled = data.has('enabled');
    const key = kind === 'users' ? 'department' : 'parent';
    body[key] = data.get(key);
    if (!body.enabled && !confirm('停用后将撤销相关账号的临时令牌，确认保存？')) return;
  } else body.permissions = data.getAll('permissions');
  if (kind !== 'departments') body.spaces = data.getAll('spaces');
  run(async () => {
    await request(kind + '/' + id, 'PUT', body);
    await refresh(id);
    return '已保存 ' + id;
  });
};

function mutate(method, suffix = '') {
  const action = suffix ? (method === 'POST' ? '签发并替换令牌' : '撤销令牌') : '删除记录';
  if (!confirm('确认对 ' + selected + ' 执行“' + action + '”？')) return;
  run(async () => {
    const result = await request(kind + '/' + selected + suffix + '?revision=' + directory.revision, method);
    if (result.token) {
      $('once').value = result.token;
      $('expires').textContent = selected + ' · 有效期至 ' + new Date(result.expiresAt).toLocaleString();
      $('issued').showModal();
    }
    await refresh(suffix ? selected : null);
    return '已' + action;
  });
}
