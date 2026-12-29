<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue'
import { ArrowRight, BookOpen, ClipboardCheck } from '@lucide/vue'
import { useTask, user } from '../api'
import type { Answer } from '../model'
import { time } from '../domain'
import AssetDesk from '../components/AssetDesk.vue'
import WorkOrders from '../components/WorkOrders.vue'

const decisions = {
  VERIFIED: '已核对制度',
  CHECK_DESK: '待前台确认',
  HANDOFF: '需报修交接',
  ESCALATE: '转人工复核',
}
interface Entry {
  trace: string
  decision: keyof typeof decisions
  recorded: string
}
const open = user.value!.access.spaces
const options = [
  {
    name: '选厅与报价',
    space: 'retail',
    question: '工作日十人会议，比较云帆厅和松影厅容量并给出各自每小时租金。',
    hint: '核对人数、工作日、含投影条件。实时空位需要前台另行确认。',
  },
  {
    name: '访客入场',
    space: 'care',
    question: '外部访客参加会议需要什么凭证，谁陪同？',
    hint: '区分参会人共同要求与访客的额外条件。',
  },
  {
    name: '故障上报',
    space: 'care',
    question: '投影故障如何报修，备用机去哪借？',
    hint: '核对会议室名称、故障现象。没有受理回执就不能承诺已派单。',
  },
  {
    name: '维修分工',
    space: 'staff',
    question: '云帆厅的投影仪由哪个维护团队负责？',
    hint: '受理方与实际维护方可能不同。逐个核对设备、型号与小组。',
  },
  {
    name: '查巡检单',
    space: 'staff',
    question: '云鹤型设备维护费用是多少元？',
    hint: '回到 OCR 页核实原文。内部维护费用不能用作客户报价。',
  },
].filter((i) => open.includes(i.space))
const current = ref(options[0])
const question = ref(current.value.question)
const backend = ref('GRAPH_LOCAL')
const asOf = ref('2033-03-01T02:00:00Z')
const result = ref<Answer>()
interface Trial {
  arm: string
  response: Answer
  candidates: string[]
  calls: number
  tokens: number | null
  verification: string
}
const trials = ref<Trial[]>([])
const arm = ref('A')
const arms = {
  A: '普通检索',
  B: '普通检索 + 精简',
  C: '局部图',
  D: '局部图 + 精简',
  VERIFIED: '核实设备关系 · 无法确认时回到 D',
  RANK_ONLY: '图排序，无关系提示',
  RETRY: '局部图 + 精简 + 重写一次',
  GLOBAL: '全局图 + 精简',
  ROUTED: '按问题选路',
}
function compare() {
  run(async () => {
    const dimensions = await request<Record<string, string>>('meeting/journal/scope')
    const value = await request<Trial>('meeting/trials/' + arm.value, {
      body: { question: question.value.trim(), dimensions, asOf: asOf.value },
    })
    trials.value = [value, ...trials.value].slice(0, 8)
  })
}
const history = ref<Entry[]>([])
const saved = computed(() => history.value.find((x) => x.trace === result.value?.traceId))
const decision = ref<keyof typeof decisions>('CHECK_DESK')
const { busy, error, run, request } = useTask()
async function refresh() {
  history.value = await request('meeting/journal')
}
onMounted(() => run(refresh))
watch([question, backend, asOf], () => {
  trials.value = []
  result.value = undefined
})
function select(o: (typeof options)[number]) {
  current.value = o
  question.value = o.question
  result.value = undefined
}
function submit() {
  run(async () => {
    result.value = undefined
    const dimensions = await request<Record<string, string>>('meeting/journal/scope')
    result.value = await request<Answer>('answers', {
      body: { question: question.value.trim(), dimensions, asOf: asOf.value },
      headers: { 'X-Rerag-Backend': backend.value, 'X-Rerag-Strategy': 'RERAG' },
    })
    decision.value = result.value.answer ? 'CHECK_DESK' : 'ESCALATE'
  })
}
function save() {
  run(async () => {
    const trace = result.value?.traceId
    if (!trace || saved.value) return
    await request('meeting/journal', { body: { trace, decision: decision.value } })
    await refresh()
  })
}
</script>

<template>
  <div class="desk">
    <section class="panel">
      <div class="spread">
        <h2>青石园区 · 当班工作台</h2>
        <span class="chip">隔离演练</span>
      </div>
      <p class="hint">
        10 人会议，含两位访客，需要投影。先核对制度，再处理突发故障。这里不连接真实预订日历。
      </p>
      <div class="actions">
        <button
          v-for="o in options"
          :key="o.name"
          :aria-pressed="o.name === current.name"
          :disabled="busy"
          @click="select(o)"
        >
          {{ o.name }}
        </button>
      </div>
    </section>
    <div class="work">
      <section class="panel">
        <h3><BookOpen /> {{ current.name }}</h3>
        <p class="hint">{{ current.hint }}</p>
        <form @submit.prevent="submit">
          <label
            >咨询内容<textarea v-model="question" maxlength="2000" rows="3" required :disabled="busy" />
          </label>
          <div class="actions">
            <label
              >检索策略<select v-model="backend" :disabled="busy">
                <option value="ELASTICSEARCH">普通检索</option>
                <option value="GRAPH_LOCAL">局部多跳</option>
                <option value="GRAPH_GLOBAL">全局社群</option>
              </select></label
            >
            <label
              >资料时点<select v-model="asOf" :disabled="busy">
                <option value="2033-03-01T02:00:00Z">生效中 · 2033-03-01</option>
                <option value="2033-07-01T00:00:00Z">已到期 · 2033-07-01</option>
              </select></label
            >
            <button class="primary" :disabled="busy || !question.trim()">核对依据 <ArrowRight /></button>
          </div>
        </form>
        <p v-if="busy" role="status">正在处理…</p>
        <p v-if="error" role="alert">{{ error }}</p>
        <section v-if="result" class="response">
          <strong>{{ result.answer || '无法确认，请转人工核实' }}</strong>
          <p v-if="result.refusalReason">{{ result.refusalReason }}</p>
          <details v-for="(c, i) in result.citations" :key="c.chunkId" class="record">
            <summary>
              [{{ i + 1 }}] {{ c.chunkId.split(':')[0] }} · v{{ c.documentVersion }} · {{ c.sourceAnchor }}
            </summary>
            <p>{{ c.text }}</p>
          </details>
          <small
            >追踪编号 {{ result.traceId }} · {{ result.cached ? '缓存' : '本次推理' }}
            {{ result.degraded ? '· 已降级' : '' }}</small
          >
          <div v-if="!saved" class="actions">
            <label
              >人工判断<select v-model="decision" :disabled="busy">
                <option
                  v-for="(title, id) in decisions"
                  :key="id"
                  :value="id"
                  :disabled="!result.answer && id === 'VERIFIED'"
                >
                  {{ title }}
                </option>
              </select></label
            >
            <button :disabled="busy" @click="save">记录判断</button>
          </div>
          <p v-else role="status">已记录 · {{ decisions[saved.decision] }}</p>
        </section>
      </section>
      <section class="panel">
        <h3><ClipboardCheck /> 我的核对记录</h3>
        <p class="hint">每次咨询仅记录一次判断。记录不会创建订单或派单。</p>
        <p v-if="!history.length" class="empty">核对证据后，在这里回看最近的判断。</p>
        <article v-for="h in history" :key="h.trace" class="record">
          <b>{{ decisions[h.decision] }}</b>
          <p>{{ time(h.recorded) }}</p>
          <small>{{ h.trace }}</small>
        </article>
      </section>
    </div>
    <WorkOrders :trace="saved?.decision === 'HANDOFF' ? saved.trace : undefined" />
    <AssetDesk v-if="open.includes('staff')" />
    <details class="panel">
      <summary>同题对照实验</summary>
      <p class="hint">
        使用上方咨询内容和时点，固定前五条候选，不读取答案缓存。每次实验可能产生模型费用，不登记人工判断。
      </p>
      <div class="actions">
        <label
          >实验组合<select v-model="arm" :disabled="busy">
            <option v-for="(label, id) in arms" :key="id" :value="id">{{ id }} · {{ label }}</option>
          </select></label
        >
        <button :disabled="busy || !question.trim()" @click="compare">运行一次</button>
      </div>
      <article v-for="(v, i) in trials" :key="i" class="record">
        <b>{{ v.arm }} · {{ v.response.answer || v.response.refusalReason }}</b>
        <p>调用 {{ v.calls }} 次 · {{ v.tokens ?? '未知' }} Token · 核验 {{ v.verification }}</p>
        <small>候选 {{ v.candidates.map((x) => x.split(':')[0]).join('、') || '无' }}</small>
        <p v-for="c in v.response.citations" :key="c.chunkId">{{ c.sourceAnchor }} · {{ c.text }}</p>
      </article>
    </details>
  </div>
</template>
<style scoped>
.desk,
.work,
form,
label {
  display: grid;
  gap: 16px;
  min-width: 0;
}
.desk .panel {
  padding: 20px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.work {
  grid-template-columns: minmax(0, 2.2fr) minmax(0, 1fr);
  align-items: start;
}
.actions,
h3 {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
}
.actions {
  align-items: end;
  margin: 16px 0 0;
}
label {
  gap: 6px;
}
button[aria-pressed='true'] {
  background: #145f59;
  color: white;
}
textarea,
select {
  width: 100%;
  min-width: 0;
}
.response {
  background: #f3f8f9;
  padding: 15px;
  margin-top: 18px;
  border-radius: 12px;
  white-space: pre-wrap;
}
.response summary {
  cursor: pointer;
}
@media (max-width: 900px) {
  .work {
    grid-template-columns: minmax(0, 1fr);
  }
  .desk .panel {
    padding: 13px;
  }
}
</style>
