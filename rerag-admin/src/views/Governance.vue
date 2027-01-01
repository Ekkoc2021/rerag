<script setup lang="ts">
import { onMounted, ref, computed } from 'vue'
import { Plus, RefreshCw } from '@lucide/vue'
import { notify, useTask } from '../api'
import { time } from '../domain'
import { publicationLabel, tabs, versions, preview, type Governance, type Kind } from '../agents'
import Grid from '../components/Grid.vue'
import Resources from '../components/Resources.vue'
import Progress from '../components/Progress.vue'
import AgentEditor from '../components/AgentEditor.vue'

const { busy, error, request, run } = useTask()
const data = ref<Governance>()
const catalog = computed(() => data.value?.catalog)
const tab = ref<keyof typeof tabs>('models')
const edit = ref<{ kind: Kind; source: string }>()
const actions: Record<string, string> = {
  MODEL: '保存模型',
  PROMPT: '保存提示词',
  AGENT: '保存智能体',
  PROBE_OK: '连接成功',
  PROBE_FAILED: '连接失败',
  PUBLISH: '发布版本',
  WITHDRAW: '下线版本',
}
const ready = computed(
  () =>
    catalog.value && Object.keys(catalog.value.models).length && Object.keys(catalog.value.prompts).length,
)
async function load() {
  data.value = await request<Governance>('governance')
}
const refresh = () => run(load)
onMounted(refresh)
function open(source = '') {
  if (tab.value === 'events') return
  error.value = ''
  edit.value = { kind: tab.value, source }
}
function change(path: Kind | 'probe' | 'publish' | 'withdraw', body: object) {
  run(async () => {
    const receipt = await request<{ target: string }>('governance/' + path, {
      body: { ...body, revision: data.value!.revision },
    })
    edit.value = undefined
    await load()
    if (path === 'probe') {
      const ok = catalog.value?.checks[receipt.target]?.ok
      notify(ok ? '连接成功，模型标识匹配' : '连接失败或返回模型不匹配，请检查网关', !ok)
    } else
      notify(
        receipt.target +
          ' · ' +
          (path === 'publish' ? '已发布' : path === 'withdraw' ? '已下线' : '已保存'),
      )
  })
}
function save(id: string, item: object) {
  const { kind, source } = edit.value!
  if (!source && Object.keys(data.value!.catalog[kind]).some((key) => key.startsWith(id + '@'))) {
    error.value = '标识已存在，请在列表选择对应记录创建新版本'
    return
  }
  change(kind, { id, item })
}
function isLive(ref: string) {
  return data.value!.catalog.active[ref.split('@')[0]!] === ref
}
function isAllowed(modelRef: string) {
  return data.value!.allowedModels.includes(data.value!.catalog.models[modelRef]!.model)
}
function canRelease(ref: string, modelRef: string) {
  return isLive(ref) || (isAllowed(modelRef) && !!data.value!.catalog.checks[modelRef]?.ok)
}
function release(ref: string) {
  const active = catalog.value!.active
  const action = publicationLabel(ref, active)
  const current = active[ref.split('@')[0]!]
  const note =
    action === '下线'
      ? '下线后，新请求将无法使用该版本。'
      : (current ? '将替换 ' + current + '。' : '') +
        '本租户有问答权限的用户均可选用，知识范围仍由个人授权决定。'
  if (confirm('确认' + action + ' ' + ref + '？' + note))
    change(action === '下线' ? 'withdraw' : 'publish', { ref })
}
</script>
<template>
  <Resources />
  <section class="panel">
    <div class="panel-title">
      <div>
        <h2>模型与智能体</h2>
        <small
          >发布前可在<a href="#quality">质量评测</a>中对比版本。设置门禁后，发布与回退均需通过检查。</small
        >
      </div>
      <div class="actions">
        <button :disabled="busy" @click="refresh"><RefreshCw />刷新</button>
        <button
          v-if="tab !== 'events'"
          class="primary"
          :disabled="busy || !data || (tab === 'agents' && !ready)"
          @click="open()"
        >
          <Plus />新建{{ tabs[tab] }}
        </button>
      </div>
    </div>
    <div class="tabs">
      <button v-for="(label, key) in tabs" :key="key" :class="{ chosen: tab === key }" @click="tab = key">
        {{ label }}
      </button>
    </div>
    <Progress v-if="!edit" v-bind="{ busy, error }" @retry="refresh" />
    <template v-if="catalog && data">
      <Grid
        v-if="tab === 'models'"
        :rows="versions(catalog.models)"
        :search="(r) => r.ref + ' ' + r.name"
        hint="搜索名称或版本"
        :columns="['配置 / 版本', '对话模型', '温度 / 上限', '连接验证', '操作']"
        :busy="busy"
        :row-id="(r) => r.ref"
        empty="还没有模型配置，请先新建并测试连接"
      >
        <template #default="{ row }">
          <td>
            {{ row.name }}<small>{{ row.ref }}</small>
          </td>
          <td>{{ row.model }}</td>
          <td>{{ row.temperature }} / {{ row.maxTokens }}</td>
          <td>
            <template v-if="catalog.checks[row.ref]"
              ><span class="badge" :class="catalog.checks[row.ref]!.ok ? 'DONE' : 'FAILED'">{{
                catalog.checks[row.ref]!.ok ? '已通过' : '未通过'
              }}</span>
              {{ catalog.checks[row.ref]!.elapsedMs }} ms
              <small
                >{{ time(catalog.checks[row.ref]!.checkedAt) }} ·
                {{ catalog.checks[row.ref]!.reportedModel || '无模型回执' }}</small
              ></template
            ><span v-else>未测试</span>
          </td>
          <td>
            <div class="actions">
              <button
                class="link"
                :disabled="busy || !data.allowedModels.includes(row.model)"
                @click="change('probe', { ref: row.ref })"
              >
                测试连接</button
              ><button class="link" :disabled="busy" @click="open(row.ref)">新版本</button>
            </div>
          </td>
        </template></Grid
      >
      <Grid
        v-else-if="tab === 'prompts'"
        :rows="versions(catalog.prompts)"
        :search="(r) => r.ref + ' ' + r.name"
        hint="搜索名称或版本"
        :columns="['名称 / 版本', '表达要求', '操作']"
        :busy="busy"
        :row-id="(r) => r.ref"
        empty="新建提示词，定义最终回答的表达方式"
      >
        <template #default="{ row }">
          <td>
            {{ row.name }}<small>{{ row.ref }}</small>
          </td>
          <td class="wide-cell">
            <div class="prose">{{ row.text }}</div>
          </td>
          <td><button class="link" :disabled="busy" @click="open(row.ref)">新版本</button></td>
        </template></Grid
      >
      <Grid
        v-else-if="tab === 'agents'"
        :rows="versions(catalog.agents)"
        :search="(r) => r.ref + ' ' + r.name"
        hint="搜索名称或版本"
        :columns="['智能体 / 版本', '模型与提示词', '检索配置', '状态', '操作']"
        :busy="busy"
        :row-id="(r) => r.ref"
        :empty="ready ? '选择已保存的模型与提示词，创建第一个智能体' : '请先创建模型配置与提示词'"
      >
        <template #default="{ row }">
          <td>
            {{ row.name }}<small>{{ row.ref }} · {{ row.audience }}</small>
          </td>
          <td>
            {{ row.modelRef }}
            <details>
              <summary>{{ row.promptRef }}</summary>
              <pre>{{ preview(catalog.prompts[row.promptRef]!.text, row) }}</pre>
            </details>
          </td>
          <td>
            {{ row.strategy }} · {{ row.expansion }}<small>{{ row.backend }}</small>
          </td>
          <td>
            <span v-if="!isAllowed(row.modelRef)" class="badge FAILED">模型已移除</span>
            <span v-else-if="isLive(row.ref)" class="badge DONE">已发布</span>
            <span v-else-if="!catalog.checks[row.modelRef]?.ok">待验证模型</span><span v-else>未发布</span>
          </td>
          <td>
            <div class="actions">
              <button class="link" :disabled="busy" @click="open(row.ref)">新版本</button
              ><button
                class="link"
                :disabled="busy || !canRelease(row.ref, row.modelRef)"
                @click="release(row.ref)"
              >
                {{ publicationLabel(row.ref, catalog.active) }}
              </button>
            </div>
          </td>
        </template></Grid
      >
      <template v-else
        ><p class="hint">当前修订 {{ data.revision }} · 最近 50 条记录</p>
        <Grid
          :rows="data.events"
          :columns="['修订号', '操作', '目标版本', '操作人', '时间']"
          :row-id="(r) => r.revision"
        >
          <template #default="{ row }"
            ><td>{{ row.revision }}</td>
            <td>{{ actions[row.operation] || row.operation }}</td>
            <td>{{ row.target }}</td>
            <td>{{ row.actor }}</td>
            <td>{{ time(row.created) }}</td></template
          ></Grid
        ></template
      >
      <AgentEditor
        v-if="edit"
        v-bind="{ ...edit, data, busy, error }"
        @close="edit = undefined"
        @save="save"
      />
    </template>
  </section>
</template>
