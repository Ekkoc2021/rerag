<script setup lang="ts">
import { ref, onBeforeUnmount } from 'vue'
import { Network, ArrowRight, Search, BookOpen } from '@lucide/vue'
import { api } from '../api'
const scenes = [
  { id: 'SHOP', label: '客服与营业厅', example: '银杏卡营业厅续费月租多少？' },
  { id: 'FIELD', label: '宽带装维', example: '星河宽带移机需要什么材料？' },
  { id: 'NETWORK', label: '网络运维', example: '青石汇聚环主路由抖动报谁，多久销障？' },
]
const examples: Record<string, { ticket: string; question: string }> = {
  SHOP: { ticket: 'S100', question: '银杏卡营业厅续费月租多少，当前订单状态如何？' },
  FIELD: { ticket: 'F100', question: '海棠宽带城区报修多久回电，当前工单进度如何？' },
  NETWORK: { ticket: 'N100', question: '青石汇聚环主路由抖动报谁，当前工单状态如何？' },
}
type Count = { scene: string; lifecycle: string; total: number }
type Progress = {
  outcome: string
  message: string
  sqlRevision?: number
  dispatchRevision?: number
  observedAt?: number
}
type Hit = { id: string; title: string; quote: string; score: number }
type Claim = { field: string; source: string; quote: string }
type Decision = {
  outcome: string
  subject: string
  required: string[]
  claims: Claim[]
  supplemental: string[]
  review: string
}
type Report = {
  status?: Progress
  answer: Decision
  version: string
  model: string
  ranker: string
  ms: number
  rankings: { method: string; hits: Hit[] }[]
}
const names: Record<string, string> = {
  RAW: '原文检索',
  CONTEXT: '背景增强',
  LATE: '整页后池化',
  MMR: '多样性重排',
  RANDOM: '随机负例排序',
  HARD: '困难负例排序',
}
const scene = ref(scenes[0]!)
const question = ref(scene.value.example)
const ticket = ref('')
const counts = ref<Count[]>([])
const statsError = ref('')
function sample() {
  const next = examples[scene.value.id]!
  ticket.value = next.ticket
  question.value = next.question
  report.value = undefined
}
async function refreshCounts() {
  if (busy.value) return
  const controller = (active = new AbortController())
  busy.value = true
  counts.value = []
  statsError.value = ''
  try {
    counts.value = await api<Count[]>('telecom/stats', { body: {}, signal: controller.signal })
  } catch (e) {
    statsError.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
const report = ref<Report>()
const failure = ref('')
const busy = ref(false)
const review = ref(false)
const draft = ref<Claim[]>([])
const validation = ref('')
async function checkDraft() {
  if (!report.value || busy.value) return
  const controller = (active = new AbortController())
  busy.value = true
  validation.value = ''
  try {
    const res = await api<Decision>('telecom/check', {
      body: { scene: scene.value.id, question: question.value.trim(), claims: draft.value },
      signal: controller.signal,
    })
    validation.value = res.outcome
  } catch (e) {
    failure.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
let active: AbortController | undefined
onBeforeUnmount(() => active?.abort())
function choose(next: (typeof scenes)[number]) {
  scene.value = next
  question.value = next.example
  ticket.value = ''
  report.value = undefined
  failure.value = ''
}
async function compare() {
  if (!question.value.trim() || busy.value) return
  const controller = (active = new AbortController())
  busy.value = true
  report.value = undefined
  failure.value = ''
  try {
    report.value = await api<Report>('telecom/compare', {
      body: {
        scene: scene.value.id,
        question: question.value.trim(),
        review: review.value,
        ticket: ticket.value.trim().toUpperCase() || undefined,
      },
      signal: controller.signal,
    })
    draft.value = report.value.answer.claims.map((item) => ({ ...item }))
    validation.value = ''
  } catch (e) {
    failure.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="tel">
    <div class="hero">
      <div class="eyebrow"><Network :size="18" /> TELECOM · 运营商业务实验</div>
      <h2>同一个问题，证据如何变化？</h2>
      <p>使用合成业务手册。固定问题和知识版本，对照各策略的前三条原文。</p>
    </div>
    <form @submit.prevent="compare">
      <div class="choices">
        <button
          type="button"
          v-for="s in scenes"
          :key="s.id"
          :disabled="busy"
          :aria-pressed="scene.id === s.id"
          @click="choose(s)"
        >
          {{ s.label }}
        </button>
      </div>
      <div class="query">
        <Search :size="18" /><input
          v-model="question"
          :disabled="busy"
          aria-label="业务问题"
          @input="report = undefined"
          maxlength="320"
          required
        /><button class="primary" :disabled="busy || !question.trim()">
          {{ busy ? '检索中…' : '对照检索' }}<ArrowRight :size="16" />
        </button>
      </div>
      <div class="tickets">
        <input
          v-model="ticket"
          :disabled="busy"
          aria-label="合成单号"
          placeholder="可选合成单号"
          maxlength="4"
          pattern="[SFNsfn][0-9]{3}"
          @input="report = undefined"
        />
        <button type="button" :disabled="busy" @click="sample">
          联查示例 · {{ examples[scene.id]?.ticket }}
        </button>
        <small>装维可换 F102 看撤单，F104 看超时。请勿输入真实资料。</small>
      </div>
      <label class="review"
        ><input type="checkbox" v-model="review" :disabled="busy" @change="report = undefined" />
        使用受控模型复核合成条款（会产生调用费用）</label
      >
      <p v-if="failure" role="alert">{{ failure }}</p>
    </form>
    <section class="rank counts">
      <header>
        <b>业务库 · 工单快照</b>
        <button :disabled="busy" @click="refreshCounts">刷新统计</button>
      </header>
      <small>按当前租户的业务单去重，仅统计业务库登记状态。调度进度按单另查。</small>
      <p v-if="statsError" role="alert">{{ statsError }}</p>
      <div class="tickets" v-if="counts.length">
        <span v-for="item of counts" :key="item.scene + item.lifecycle"
          >{{ scenes.find((s) => s.id === item.scene)?.label }} ·
          {{ item.lifecycle === 'OPEN' ? '登记中' : '已撤单' }} <b>{{ item.total }}</b></span
        >
      </div>
    </section>
    <template v-if="report">
      <div class="meta">
        <BookOpen :size="16" />手册 {{ report.version.slice(0, 8) }} · 模型 {{ report.model.slice(0, 8) }} ·
        {{ report.ranker }} · {{ report.ms }} ms · 分数仅用于当前策略内对照
      </div>
      <section
        v-if="report.status"
        class="rank progress"
        :class="{ caution: !report.status.sqlRevision || report.status.outcome === 'CANCELLED' }"
      >
        <header>
          <b>业务进度 · {{ ticket.toUpperCase() || '待补充单号' }}</b
          ><small>{{ report.status.outcome }}</small>
        </header>
        <p>{{ report.status.message }}</p>
        <small v-if="report.status.sqlRevision"
          >业务库 v{{ report.status.sqlRevision }}
          <template v-if="report.status.observedAt">
            · 调度接口 v{{ report.status.dispatchRevision }} · 查询于
            {{ new Date(report.status.observedAt * 1000).toLocaleString() }}</template
          >
        </small>
      </section>
      <section class="rank proof">
        <header>
          <b>逐项核验 · {{ report.answer.subject || '待明确对象' }}</b
          ><small>{{ report.answer.outcome }} · {{ report.answer.review }}</small>
        </header>
        <p>
          必答项 {{ report.answer.required.join(' / ') || '未确定' }} · MMR 候选外补查
          {{ report.answer.supplemental.join('、') || '无' }}
        </p>
        <article v-for="fact in report.answer.claims" :key="fact.field">
          <b>{{ fact.field }}</b
          >{{ fact.quote }}<code>{{ fact.source }}</code>
        </article>
        <details v-if="draft.length">
          <summary>修改草稿，试验错误引用和数值拦截</summary>
          <p>仅回放校验，不保存草稿。可以把 39 元改成 39 元起，或更换出处。</p>
          <div v-for="fact in draft" :key="fact.field" class="draft">
            <span>{{ fact.field }}</span>
            <input
              :aria-label="fact.field + '原句'"
              v-model="fact.quote"
              :disabled="busy"
              @input="validation = ''"
            />
            <input
              :aria-label="fact.field + '出处'"
              v-model="fact.source"
              :disabled="busy"
              @input="validation = ''"
            />
          </div>
          <button :disabled="busy" @click="checkDraft">核验草稿</button>
          <strong role="status">{{ validation }}</strong>
        </details>
      </section>
      <div class="results">
        <section v-for="arm in report.rankings" :key="arm.method" class="rank">
          <header>
            <b>{{ names[arm.method] }}</b
            ><small>{{ arm.method }}</small>
          </header>
          <article v-for="(h, i) in arm.hits" :key="h.id">
            <span>{{ i + 1 }}</span>
            <div>
              <small>{{ h.id }} · {{ h.title }}</small>
              <p>{{ h.quote }}</p>
            </div>
            <code>{{ h.score.toFixed(3) }}</code>
          </article>
        </section>
      </div>
    </template>
    <p class="hint" v-else>
      检索背景仅参与排序。排名变化不代表事实正确，请逐条核对原文的业务对象与适用范围。
    </p>
  </section>
</template>
<style scoped>
.tickets {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
  margin-top: 14px;
}
.tickets span,
.tickets input,
.tickets button,
.counts button {
  border-radius: 10px;
  padding: 9px 12px;
  font-size: 13px;
  background: #f0f6fc;
  color: #1f4d7e;
  border: 1px solid #d6e6f5;
}
.tickets input {
  background: #fff;
  width: 10em;
}
.tickets span b {
  margin-left: 6px;
  font-size: 16px;
}
.rank.progress {
  background: #f0f6ff;
  border-left: 4px solid #3474bf;
}
.rank.progress.caution {
  background: #fff7e9;
  border-left-color: #be7322;
}
.progress p {
  margin: 0 0 10px;
}

.review,
.proof p,
.proof details {
  display: block;
  margin-top: 14px;
  font-size: 13px;
  color: #475b77;
  line-height: 1.7;
}
.proof {
  border-left: 4px solid #158374;
}
.proof summary {
  cursor: pointer;
  color: #136c67;
  font-weight: 600;
}
.draft {
  display: grid;
  grid-template-columns: 6em minmax(0, 1fr) 5em;
  gap: 8px;
  align-items: center;
  margin: 12px 0;
}
.draft input {
  min-width: 0;
  padding: 8px;
  border: 1px solid #cfdbe5;
  border-radius: 7px;
}
.proof strong {
  margin-left: 10px;
  overflow-wrap: anywhere;
}
.tel {
  max-width: 1150px;
  margin: auto;
  display: grid;
  gap: 18px;
  min-width: 0;
  color: #203b50;
}
.hero {
  padding: 28px;
  border-radius: 18px;
  background: radial-gradient(circle at 85% 15%, #216f74, transparent 55%), #122f4d;
  color: white;
}
.eyebrow,
.meta,
.query,
.choices,
.rank header {
  display: flex;
  align-items: center;
  gap: 10px;
}
.eyebrow {
  font-size: 12px;
  letter-spacing: 0.1em;
  color: #86e4db;
}
.hero h2 {
  color: white;
  margin: 14px 0 6px;
  font-size: clamp(20px, 3vw, 28px);
}
.hero p {
  color: #dbe8ef;
  margin: 0;
}
form,
.rank {
  background: white;
  border: 1px solid #dfe7ee;
  border-radius: 16px;
  padding: 19px;
  min-width: 0;
}
.choices,
.meta {
  flex-wrap: wrap;
}
.choices button {
  border-radius: 20px;
  padding: 8px 14px;
}
.choices [aria-pressed='true'] {
  background: #e3f4f3;
  color: #006558;
  border: 1px solid #86cfc2;
}
.query {
  margin-top: 16px;
}
.query input {
  flex: 1;
  min-width: 0;
  padding: 12px;
  border-radius: 10px;
  border: 1px solid #c7d6e1;
}
.meta,
.hint,
small,
code {
  color: #516a81;
  font-size: 13px;
}
.hint {
  text-align: center;
  padding: 24px;
  line-height: 1.9;
}
.results {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(405px, 100%), 1fr));
  gap: 16px;
  min-width: 0;
}
.rank header {
  justify-content: space-between;
  padding-bottom: 12px;
}
.rank header b {
  font-size: 16px;
}
.rank header small {
  color: #106a62;
  background: #e9f8f3;
  border-radius: 7px;
  padding: 4px 8px;
}
article {
  display: flex;
  gap: 12px;
  border-top: 1px solid #edf1f4;
  padding: 15px 0;
}
article span {
  font: 600 13px monospace;
  color: #267068;
}
article p {
  margin: 4px 0 0;
  line-height: 1.65;
}
code {
  margin-left: auto;
}
[role='alert'] {
  color: #a7322a;
}
@media (max-width: 620px) {
  .tel {
    grid-template-columns: minmax(0, 1fr);
  }
  .hero,
  form,
  .rank {
    padding: 15px;
  }
  .choices {
    gap: 6px;
  }
  .query {
    flex-wrap: wrap;
  }
  .query button {
    width: 100%;
    justify-content: center;
  }
  .choices button {
    font-size: 12px;
    padding: 7px 9px;
  }
}
</style>
