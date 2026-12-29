<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useTask, user } from '../api'
import { time } from '../domain'
interface Place {
  code: string
  site: string
  room: string
}
interface Ticket {
  id: string
  code: string
  assetVersion: number
  basis?: string
  site: string
  room: string
  state: string
  symptom: keyof typeof symptoms
  revision: number
  team?: string
  mine: boolean
  created: string
  fix?: keyof typeof fixes
}
const props = defineProps<{ trace?: string }>()
const { busy, error, request, run } = useTask()
const rights = user.value!.access
const desk = ['care', 'retail'].every((s) => rights.spaces.includes(s))
const staff = rights.spaces.includes('staff')
const canReview =
  rights.permissions.includes('OPERATE') &&
  rights.publicationSpaces.includes('staff') &&
  rights.permissions.includes('PUBLISH')
const symptoms = { NO_SIGNAL: '无信号', DARK: '黑屏', FLICKER: '闪烁' }
const fixes = { CABLE: '复核线缆连接', SWITCH: '切换输入源', SPARE: '借用备用机' }
const states: Record<string, string> = {
  DRAFT: '草稿 · 未提交',
  SUBMITTED: '已提交 · 等待受理',
  ACCEPTED: '已受理',
  RESOLVED: '待报修人复核',
  REVIEWED: '已复核结案',
}
const places = ref<Place[]>([])
const tickets = ref<Ticket[]>([])
const code = ref('')
const symptom = ref('NO_SIGNAL')
const methods = ref<Record<string, string>>({})
const message = ref('')
const reference = ref('')
const selected = computed(() => places.value.find((p) => p.code === code.value))
const attempts = new Map<string, string>()
async function refresh() {
  tickets.value = await request<Ticket[]>('meeting/orders')
  if (desk) places.value = await request<Place[]>('meeting/orders/locations')
}
onMounted(() => run(refresh))
function draft() {
  run(async () => {
    if (!props.trace || !selected.value) return
    const saved = await request<Ticket>('meeting/orders', {
      body: { trace: props.trace, code: code.value, symptom: symptom.value },
    })
    reference.value = saved.id
    message.value = '已取得工单编号，请核对场地和现象。'
    await refresh()
  })
}
// Intranet HTTP does not expose crypto.randomUUID in all browsers.
function requestId() {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  return Array.from(
    bytes,
    (v, i) => ([4, 6, 8, 10].includes(i) ? '-' : '') + v.toString(16).padStart(2, '0'),
  ).join('')
}
function change(t: Ticket, action: string) {
  run(async () => {
    const method = action === 'RESOLVE' ? methods.value[t.id] : null
    const key = [t.id, t.revision, action, method].join('/')
    if (!attempts.has(key)) attempts.set(key, requestId())
    reference.value = t.id
    message.value = '如回执丢失，请先刷新。重复同一动作会复用请求编号。'
    const result = await request<Ticket>('meeting/orders/change', {
      body: { ticket: t.id, revision: t.revision, action, request: attempts.get(key), fix: method },
    })
    message.value = states[result.state]
    await refresh()
  })
}
function exportCase(t: Ticket) {
  run(async () => {
    const d = await request<{ documentId: string }>('meeting/orders/experience?id=' + t.id, { body: {} })
    message.value = '已发布内部经验 ' + d.documentId + '，请同步向量'
  })
}
</script>
<template>
  <section v-if="desk || staff" class="panel orders">
    <div class="spread">
      <h3>投影报修 · 试点工单</h3>
      <button @click="run(refresh)" :disabled="busy">刷新工单</button>
    </div>
    <p class="hint">仅写入小主机隔离工单表。草稿需报修人确认，受理需维修人员另行操作。</p>
    <p v-if="desk && !trace" class="hint">先核对故障上报依据，并将人工判断记录为“需报修交接”。</p>
    <div v-if="desk && trace" class="line">
      <label
        >确认资产<select v-model="code" :disabled="busy">
          <option value="">选择场地</option>
          <option v-for="p in places" :key="p.code" :value="p.code">
            {{ p.site }} · {{ p.room }} · {{ p.code }}
          </option>
        </select></label
      >
      <label
        >故障现象<select v-model="symptom" :disabled="busy">
          <option v-for="(name, id) in symptoms" :value="id" :key="id">{{ name }}</option>
        </select></label
      >
      <button :disabled="busy || !code" @click="draft">生成报修草稿</button>
    </div>
    <p v-if="message" role="status">{{ message }} {{ reference }}</p>
    <p v-if="error" role="alert">{{ error }} 请刷新工单，并确认台账仍为核对通过的同一版本。</p>
    <article class="record" v-for="t in tickets" :key="t.id">
      <div class="spread">
        <strong>{{ t.room }} · {{ symptoms[t.symptom] }}</strong
        ><span class="chip">{{ states[t.state] }}</span>
      </div>
      <p>{{ t.site }} {{ t.team }} · {{ time(t.created) }} · 第 {{ t.revision }} 版</p>
      <small>单号 {{ t.id }} · {{ t.code }} v{{ t.assetVersion }}</small>
      <p v-if="t.basis">人工交接依据 {{ t.basis }}</p>
      <p v-if="t.fix">处理结果 · {{ fixes[t.fix] }}</p>
      <fieldset class="line" :disabled="busy">
        <button v-if="t.mine && desk && t.state === 'DRAFT'" @click="change(t, 'CONFIRM')">
          确认提交报修
        </button>
        <button v-if="!t.mine && staff && t.state === 'SUBMITTED'" @click="change(t, 'ACCEPT')">
          确认受理
        </button>
        <template v-if="!t.mine && staff && t.state === 'ACCEPTED'">
          <label
            >处理方式<select v-model="methods[t.id]">
              <option disabled value="">选择处理结果</option>
              <option v-for="(name, id) in fixes" :value="id" :key="id">{{ name }}</option>
            </select></label
          >
          <button :disabled="!methods[t.id]" @click="change(t, 'RESOLVE')">登记处理结果</button>
        </template>
        <template v-if="t.mine && desk && t.state === 'RESOLVED'">
          <button @click="change(t, 'REOPEN')">仍未恢复，重开</button>
          <button @click="change(t, 'REVIEW')">复核并结案</button>
        </template>
        <button v-if="canReview && t.state === 'REVIEWED'" @click="exportCase(t)">审核并发布为经验</button>
      </fieldset>
    </article>
  </section>
</template>
<style scoped>
.orders {
  min-width: 0;
  padding: 18px;
  overflow-wrap: anywhere;
}
.spread,
.line {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: end;
}
fieldset {
  padding: 0;
  margin: 12px 0 0;
  border: none;
  min-width: 0;
}
label {
  display: grid;
  gap: 6px;
  min-width: 0;
}
select {
  max-width: 100%;
}
</style>
