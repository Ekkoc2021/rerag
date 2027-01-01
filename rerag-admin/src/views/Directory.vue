<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Plus, KeyRound, LockKeyhole, Copy, CornerDownRight } from '@lucide/vue'
import Grid from '../components/Grid.vue'
import Modal from '../components/Modal.vue'
import Progress from '../components/Progress.vue'
import { permissions, spaceName, time, type Permission } from '../domain'
import { useTask, notify } from '../api'

type Kind = 'users' | 'departments' | 'roles'
interface Resource {
  name: string
  roles?: string[]
  spaces?: string[]
  enabled?: boolean
  bootstrap?: boolean
  department?: string
  parent?: string
  permissions?: Permission[]
}
interface Directory {
  revision: number
  builtIns: string[]
  administrators: string[]
  localTokens: boolean
  spaces: string[]
  policy: Record<Kind, Record<string, Resource>>
}
interface Draft extends Resource {
  id: string
  roles: string[]
  spaces: string[]
  permissions: Permission[]
}
interface Issued {
  token: string
  expiresAt: string
}
const { kind } = defineProps<{ kind: Kind }>()
const { busy, error, request, run } = useTask()
const directory = ref<Directory>()
const draft = ref<Draft>()
const creating = ref(false)
const issued = ref<Issued>()
const invitation = ref('')
function resetPassword(id: string) {
  if (!confirm('为 ' + id + ' 生成一次性设置码？原密码、恢复码、临时 API 令牌及全部网页登录将立即失效。'))
    return
  run(async () => {
    const data = await request<{ code: string }>('auth/invite/' + id, { method: 'POST' })
    invitation.value = data.code
  })
}
const department = ref('')
const noun = { users: '用户', roles: '角色', departments: '部门' }[kind]
const resource = computed(() => directory.value!.policy)
function protectedId(id: string) {
  if (kind === 'roles') return directory.value!.builtIns.includes(id)
  if (kind === 'users') return directory.value!.administrators.includes(id)
  return id === 'root'
}
function lineage(id?: string) {
  const ids: string[] = []
  while (id && resource.value.departments[id] && !ids.includes(id)) {
    ids.unshift(id)
    id = resource.value.departments[id].parent
  }
  return ids
}
const departmentList = computed(() =>
  Object.keys(resource.value.departments)
    .map((id) => ({ id, ids: lineage(id) }))
    .sort((a, b) => a.ids.join('/').localeCompare(b.ids.join('/'))),
)
const parents = computed(() =>
  departmentList.value.filter(
    (d) => kind !== 'departments' || creating.value || !d.ids.includes(draft.value!.id),
  ),
)
const rows = computed(() => {
  const source = resource.value[kind]
  const ids = kind === 'departments' ? departmentList.value.map((d) => d.id) : Object.keys(source).sort()
  return ids
    .filter((id) => !department.value || lineage(source[id].department).includes(department.value))
    .map((id) => {
      const row = source[id]
      const parents = lineage(kind === 'users' ? row.department : row.parent)
      const roles = new Set(row.roles)
      for (const code of parents)
        for (const role of resource.value.departments[code].roles ?? []) roles.add(role)
      return {
        ...row,
        id,
        depth: parents.length,
        roles: [...roles],
        blocked: parents.some((key) => !resource.value.departments[key].enabled),
      }
    })
})
const columns =
  kind === 'users'
    ? ['账号与名称', '所属部门', '关联角色（含继承）', '状态', '操作']
    : kind === 'departments'
      ? ['部门', '上级部门', '关联角色（含继承）', '状态', '操作']
      : ['角色', '业务权限', '角色空间', '类型', '操作']
async function load() {
  directory.value = await request<Directory>('iam/directory')
}
const refresh = () => run(load)
onMounted(refresh)
function edit(id?: string) {
  creating.value = !id
  error.value = ''
  const record = id ? resource.value[kind][id] : { name: '' }
  draft.value = {
    id: id || '',
    ...record,
    department: record.department || department.value || 'root',
    parent: record.parent || 'root',
    enabled: record.enabled ?? true,
    roles: [...(record.roles ?? [])],
    spaces: [...(record.spaces ?? [])],
    permissions: [...(record.permissions ?? [])],
  }
}
function save() {
  const entry = draft.value
  if (!entry) return
  run(async () => {
    if (creating.value && Object.hasOwn(resource.value[kind], entry.id))
      throw Error('编号已存在，请编辑原记录')
    if (kind !== 'roles' && !entry.enabled && !confirm('停用后会阻断相关账号并撤销临时令牌，确认保存？'))
      return
    const changes =
      kind === 'users'
        ? { roles: entry.roles, department: entry.department, enabled: entry.enabled, spaces: entry.spaces }
        : kind === 'departments'
          ? { roles: entry.roles, parent: entry.parent, enabled: entry.enabled }
          : { permissions: entry.permissions, spaces: entry.spaces }
    await request('iam/' + kind + '/' + entry.id, {
      method: 'PUT',
      body: { revision: directory.value!.revision, name: entry.name.trim(), ...changes },
    })
    draft.value = undefined
    notify('已保存' + noun + ' ' + entry.id)
    await load()
  })
}
function mutate(id: string, action: 'remove' | 'token' | 'revoke') {
  const prompt = {
    remove: '删除未被引用的' + noun,
    token: '签发 24 小时令牌并替换旧令牌',
    revoke: '立即撤销临时令牌',
  }[action]
  if (!confirm('确定为 ' + id + ' 执行以下操作？\n' + prompt)) return
  run(async () => {
    const url =
      'iam/' +
      kind +
      '/' +
      id +
      (action === 'remove' ? '' : '/token') +
      '?revision=' +
      directory.value!.revision
    const result = await request<Issued>(url, { method: action === 'token' ? 'POST' : 'DELETE' })
    if (action === 'token') issued.value = result
    else notify(action === 'remove' ? '已删除' : '令牌已撤销')
    await load()
  })
}
async function copy() {
  try {
    await navigator.clipboard.writeText(issued.value!.token)
    notify('已复制，请安全交付并及时清空剪贴板')
  } catch {
    notify('无法访问剪贴板，请手动复制', true)
  }
}
</script>
<template>
  <section class="panel">
    <div class="panel-title">
      <div>
        <h2>{{ noun }}目录</h2>
        <small v-if="directory"
          >目录版本 {{ directory.revision }} ·
          {{
            kind === 'roles' ? '自定义角色可分配给用户或整个部门' : '停用上级部门会阻断所有下级账号'
          }}</small
        >
      </div>
      <button class="primary" :disabled="busy || !directory" @click="edit()"><Plus />新增{{ noun }}</button>
    </div>
    <Progress v-bind="{ busy, error }" @retry="refresh" />
    <Grid
      v-if="directory"
      :rows="rows"
      :columns="columns"
      :row-id="(r) => r.id"
      :search="(r) => r.id + ' ' + r.name + ' ' + r.roles.join(' ')"
      hint="搜索编号、名称或角色"
      :size="kind === 'departments' ? 256 : 10"
    >
      <template #tools
        ><select v-if="kind === 'users'" v-model="department" aria-label="部门筛选">
          <option value="">全部部门</option>
          <option v-for="item in departmentList" :key="item.id" :value="item.id">
            {{ resource.departments[item.id].name }}及下级
          </option>
        </select></template
      >
      <template #default="{ row }">
        <td>
          <div
            class="identity"
            :style="kind === 'departments' ? { paddingLeft: row.depth * 16 + 'px' } : {}"
          >
            <CornerDownRight v-if="kind === 'departments' && row.depth" /><span
              v-if="kind === 'users'"
              class="avatar"
              >{{ row.name[0].toUpperCase() }}</span
            >
            <div>
              <b>{{ row.name }}</b
              ><small>{{ row.id }}</small>
            </div>
          </div>
        </td>
        <template v-if="kind === 'roles'"
          ><td>{{ row.permissions?.map((p) => permissions[p]).join('、') || '无' }}</td>
          <td>{{ row.spaces?.map(spaceName).join('、') || '未指定' }}</td>
          <td>{{ protectedId(row.id) ? '内置' : '自定义' }}</td></template
        >
        <template v-else
          ><td>
            {{ resource.departments[(kind === 'users' ? row.department : row.parent) || '']?.name || '—' }}
          </td>
          <td>
            <div class="tags">
              <span v-for="id in row.roles" :key="id" class="chip">{{ resource.roles[id].name }}</span
              ><span v-if="!row.roles.length">无</span>
            </div>
          </td>
          <td>
            <span class="badge" :class="row.enabled && !row.blocked ? 'DONE' : 'FAILED'">{{
              !row.enabled ? '已停用' : row.blocked ? '上级停用' : '已启用'
            }}</span>
          </td></template
        >
        <td>
          <span v-if="protectedId(row.id)" class="muted"
            ><LockKeyhole />{{ kind === 'users' ? '目录管理员' : '受保护' }}</span
          >
          <template v-else
            ><button class="link" :disabled="busy" @click="edit(row.id)">编辑</button>
            <button
              v-if="kind === 'users' && directory.localTokens && row.enabled && !row.blocked"
              class="link"
              :disabled="busy"
              @click="resetPassword(row.id)"
            >
              设置 / 重置密码
            </button>
            <button
              v-if="kind !== 'users'"
              class="link danger"
              :disabled="busy"
              @click="mutate(row.id, 'remove')"
            >
              删除
            </button>
            <template v-else-if="directory.localTokens && !row.bootstrap && row.enabled && !row.blocked">
              <button class="link" :disabled="busy" @click="mutate(row.id, 'token')">签发令牌</button>
              <button class="link danger" :disabled="busy" @click="mutate(row.id, 'revoke')">
                撤销令牌
              </button></template
            ></template
          >
        </td>
      </template></Grid
    >
  </section>
  <Modal
    v-if="draft && directory"
    :title="(creating ? '新增' : '编辑') + noun"
    :busy="busy"
    @close="draft = undefined"
  >
    <form @submit.prevent="save">
      <div class="fields">
        <label
          >{{ noun }}编号<input
            v-model="draft.id"
            maxlength="64"
            :readonly="!creating"
            required
            pattern="[A-Za-z0-9_\-]+"
            placeholder="英文、数字、下划线或短横线"
        /></label>
        <label>{{ noun }}名称<input v-model="draft.name" required maxlength="80" /></label>
      </div>
      <template v-if="kind !== 'roles'">
        <label v-if="kind === 'users'"
          >所属部门<select v-model="draft.department">
            <option v-for="item in parents" :key="item.id" :value="item.id">
              {{ item.ids.map((id) => resource.departments[id].name).join(' / ') }}
            </option>
          </select></label
        >
        <label v-else
          >上级部门<select v-model="draft.parent">
            <option v-for="item in parents" :key="item.id" :value="item.id">
              {{ item.ids.map((id) => resource.departments[id].name).join(' / ') }}
            </option>
          </select></label
        >
        <fieldset>
          <legend>直接分配的角色</legend>
          <div class="checks">
            <label v-for="(role, id) in resource.roles" :key="id" class="check"
              ><input type="checkbox" :value="id" v-model="draft.roles" />{{ role.name }} · {{ id }}</label
            >
          </div>
        </fieldset>
        <label class="check"><input type="checkbox" v-model="draft.enabled" />启用{{ noun }}</label>
      </template>
      <fieldset v-else>
        <legend>业务权限</legend>
        <div class="checks">
          <label v-for="(label, id) in permissions" :key="id" class="check"
            ><input type="checkbox" :value="id" v-model="draft.permissions" />{{ label }}</label
          >
        </div>
      </fieldset>
      <fieldset v-if="kind !== 'departments'">
        <legend>直接授予的知识空间</legend>
        <div class="checks">
          <label v-for="space in directory.spaces" :key="space" class="check"
            ><input v-model="draft.spaces" type="checkbox" :value="space" />{{ spaceName(space) }} ·
            {{ space }}</label
          >
        </div>
      </fieldset>
      <p class="hint">
        用户继承上级部门的角色。发布权限只作用于发布角色指定的空间，未指定时取用户直接获授的空间。
      </p>
      <p v-if="error" class="danger">{{ error }}</p>
      <footer>
        <button type="button" @click="draft = undefined">取消</button
        ><button class="primary" :disabled="busy">保存{{ noun }}</button>
      </footer>
    </form>
  </Modal>
  <Modal v-if="invitation" title="一次性密码设置码" @close="invitation = ''">
    <p>请通过安全渠道交给本人，在登录页选择「首次设置密码」或「忘记密码」。30 分钟内有效，仅显示一次。</p>
    <input
      aria-label="一次性密码设置码"
      readonly
      :value="invitation"
      @focus="($event.target as HTMLInputElement).select()"
    />
    <footer><button class="primary" @click="invitation = ''">已保存，关闭</button></footer>
  </Modal>
  <Modal v-if="issued" title="临时访问令牌" @close="issued = undefined">
    <h3><KeyRound />仅显示一次</h3>
    <p>有效期至 {{ time(issued.expiresAt) }}。通过安全渠道交给本人，原令牌已失效。</p>
    <input
      aria-label="临时访问令牌"
      :value="issued.token"
      readonly
      @focus="($event.target as HTMLInputElement).select()"
    />
    <footer>
      <button @click="copy"><Copy />复制</button
      ><button class="primary" @click="issued = undefined">已保存，关闭</button>
    </footer>
  </Modal>
</template>
