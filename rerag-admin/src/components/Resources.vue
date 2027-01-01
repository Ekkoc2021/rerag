<script setup lang="ts">
import { ref, onMounted } from 'vue'
import CapacityPlanner from './CapacityPlanner.vue'
import { Server, RefreshCw, Plus } from '@lucide/vue'
import { useTask, notify } from '../api'

interface Resource {
  id: string
  group: string
  model: string
  weight: number
  enabled: boolean
  slots: number
  rpm: number
  tpm: number
}
interface Report {
  calls: number
  errors: number
  missing: number
  input: number
  output: number
  p50: number
  p95: number
  p99: number
}
interface Snapshot {
  node: string
  reports: Record<string, Report>
  jvm: { usedMiB: number; maxMiB: number; platformThreads: number; gcMillis: number }
  revision: number
  resources: Resource[]
  health: Record<string, string>
  loads: Record<string, { active: number; requests: number; tokens: number }>
}
const status: Record<string, string> = {
  OFF: '已停用',
  CLOSED: '可调度',
  OPEN: '熔断',
  HALF_OPEN: '探测中',
  COOLING: '组冷却',
  AUTH: '凭证受限',
}
const state = ref<Snapshot>()
const price = ref<Record<string, number>>({})
function estimate(id: string, r: Report) {
  const a = price.value[id + ':in'],
    b = price.value[id + ':out']
  if (typeof a !== 'number' || typeof b !== 'number' || a < 0 || b < 0) return '请填入两项单价'
  return '完整回执约 ¥' + ((r.input * a + r.output * b) / 1000000).toFixed(5)
}
const { busy, request, run, error } = useTask()
const draft = ref<Resource>()
const fields = { weight: '调度权重', slots: '组并发上限', rpm: '组每分钟调用', tpm: '组每分钟 Token' }
const empty: Resource = {
  id: '',
  group: '',
  model: '',
  weight: 1,
  enabled: false,
  slots: 1,
  rpm: 30,
  tpm: 100000,
}
function refresh() {
  run(async () => {
    state.value = await request<Snapshot>('governance/resources')
    draft.value = undefined
  })
}
function save(item: Resource, remove = false) {
  if (!state.value || !confirm(remove ? '移除已停用的资源？' : '将同步更新整个配额组的上限，确认保存？'))
    return
  const { id, weight, slots, rpm, tpm, enabled } = item
  const revision = state.value.revision
  run(async () => {
    state.value = await request<Snapshot>('governance/resources', {
      body: { id, weight, slots, rpm, tpm, enabled, remove, revision },
    })
    draft.value = undefined
    notify('已更新模型资源')
  })
}
function probe(id: string) {
  if (!confirm('仅向该端点发送一条固定的连通性测试，可能产生少量费用。继续吗？')) return
  run(async () => {
    state.value = await request<Snapshot>('governance/resources/probe', { body: { id } })
    draft.value = undefined
    notify(id + ' · 已通过文本接口与模型标识检查')
  })
}
onMounted(refresh)
</script>
<template>
  <section class="panel resources">
    <div class="panel-title">
      <div>
        <h2><Server /> 模型资源池</h2>
        <small v-if="state && state.revision >= 0"
          >配置版本 {{ state.revision }} · 同组凭证共享调用额度，停用后在途请求可完成。</small
        >
        <small v-else-if="state">当前沿用固定主备。启用资源池前，请配置密钥目录和共享预算。</small>
      </div>
      <div class="actions">
        <button :disabled="busy" @click="refresh"><RefreshCw />刷新资源</button>
        <button
          v-if="state && state.revision >= 0"
          class="primary"
          :disabled="busy"
          @click="draft = { ...empty }"
        >
          <Plus />登记资源
        </button>
      </div>
    </div>
    <small v-if="state?.jvm"
      >本节点堆内存 {{ state.jvm.usedMiB }} / {{ state.jvm.maxMiB }} MiB　·　平台线程
      {{ state.jvm.platformThreads }}　·　累计 GC {{ state.jvm.gcMillis }} ms</small
    >
    <p v-if="error" role="alert">{{ error }}，请检查凭证别名或刷新版本。</p>
    <article v-for="r in state?.resources" :key="r.id">
      <div>
        <strong>{{ r.id }} · {{ r.model }}</strong
        ><small
          >{{ r.group }} 组 · 权重 {{ r.weight }} · 组内在途 {{ state?.loads[r.group]?.active ?? 0 }} ·
          近一分钟 {{ state?.loads[r.group]?.requests ?? 0 }} 次 /
          {{ state?.loads[r.group]?.tokens ?? 0 }} Token</small
        >
      </div>
      <span>{{ r.slots }} 并发 · {{ r.rpm }} RPM · {{ r.tpm.toLocaleString() }} TPM</span>
      <div class="actions">
        <b :class="{ on: state?.health[r.id] === 'CLOSED' }">{{
          status[state?.health[r.id] ?? ''] ?? '状态未知'
        }}</b>
        <button :disabled="busy" @click="probe(r.id)">测试连接</button>
        <button :disabled="busy" @click="draft = { ...r }">编辑</button
        ><button v-if="!r.enabled" :disabled="busy" @click="save(r, true)">移除</button>
      </div>
    </article>
    <details v-if="state && Object.keys(state.reports).length">
      <summary>{{ state.node }} · 模型外呼与费用估算 · 近 15 分钟最多 2,048 次</summary>
      <article v-for="(r, id) in state.reports" :key="id">
        <div>
          <strong>{{ id }} · {{ r.calls }} 次 · 失败 {{ r.errors }} · 缺回执 {{ r.missing }}</strong>
          <small>P50 / P95 / P99　{{ r.p50 }} / {{ r.p95 }} / {{ r.p99 }} ms</small>
          <small>完整回执输入 {{ r.input }} · 输出 {{ r.output }} Token</small>
        </div>
        <label
          >输入元 / 百万<input v-model.number="price[id + ':in']" type="number" min="0" step="any"
        /></label>
        <label
          >输出元 / 百万<input v-model.number="price[id + ':out']" type="number" min="0" step="any"
        /></label>
        <strong>{{ estimate(id, r) }}</strong>
      </article>
    </details>
    <form v-if="draft" @submit.prevent="save(draft)">
      <label
        >服务端凭证别名<input
          v-model.trim="draft.id"
          required
          :readonly="!!draft.group"
          pattern="[a-z][a-z0-9_\-]{0,31}"
          placeholder="如 care-a"
      /></label>
      <label v-for="(label, key) in fields" :key="key"
        >{{ label }}<input v-model.number="draft[key]" required type="number" min="1"
      /></label>
      <label><input type="checkbox" v-model="draft.enabled" /> 接收新调用</label>
      <div class="actions">
        <button type="button" @click="draft = undefined">取消</button
        ><button class="primary" :disabled="busy">保存资源</button>
      </div>
    </form>
    <CapacityPlanner />
  </section>
</template>
<style scoped>
summary {
  cursor: pointer;
  padding: 16px 0;
  font-size: 13px;
  color: #087668;
}
.resources {
  margin-bottom: 18px;
}
h2 {
  display: flex;
  align-items: center;
  gap: 9px;
}
small {
  display: block;
  margin-top: 6px;
}
article,
form {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 14px;
  border-top: 1px solid #8792aa32;
  padding: 16px 0;
  font-size: 13px;
}
article {
  overflow-wrap: anywhere;
}
b {
  font-weight: 500;
  color: #80899b;
}
.on {
  color: #098266;
}
label {
  display: grid;
  gap: 7px;
}
label:has([type='checkbox']) {
  display: flex;
  align-items: center;
}
input:not([type='checkbox']) {
  width: 146px;
}
</style>
