<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowLeft, Download } from '@lucide/vue'
import { time, number } from '../domain'
import {
  active,
  joint,
  blockers,
  datasetName,
  download,
  pct,
  resultRows,
  verdict,
  type Report,
  type Example,
  type Metrics,
} from '../quality'
import Modal from '../components/Modal.vue'
import Grid from '../components/Grid.vue'
import ResultDetail from './ResultDetail.vue'
const props = defineProps<{ report: Report; busy: boolean; error: string }>()
const emit = defineEmits<{
  back: []
  review: [id: string, body: object]
  derive: [cases: Example[]]
  rerun: []
  cancel: []
}>()
const run = computed(() => props.report.run)
const summary = computed(() => run.value.summary)
const rows = computed(() => resultRows(props.report))
const filter = ref('')
const selected = ref('')
const detail = computed(() => rows.value.find((row) => row.item.id === selected.value))
const pending = computed(() =>
  rows.value
    .filter((row) => !row.current || !joint(row.current) || row.review?.verdict === 'ISSUE')
    .map((r) => r.item),
)
const categories = computed(() => {
  const groups = new Map<string, number>()
  for (const row of rows.value)
    if (row.category) groups.set(row.category, (groups.get(row.category) || 0) + 1)
  return [...groups.entries()]
})
function delta(value: number) {
  return (value > 0 ? '+' : '') + value.toLocaleString('zh-CN', { maximumFractionDigits: 2 })
}
const visible = computed(() =>
  rows.value.filter((r) => {
    switch (filter.value) {
      case '退步':
        return r.delta === '退步'
      case '改善':
        return r.delta === '改善'
      case '未通过':
        return r.current && !joint(r.current)
      case '有问题':
        return r.review?.verdict === 'ISSUE'
      default:
        return !filter.value || r.category === filter.value
    }
  }),
)
const note = ref('')
const decision = ref('ISSUE')
function inspect(id: string) {
  selected.value = id
  note.value = ''
  decision.value = 'ISSUE'
}
function review() {
  if (!detail.value) return
  emit('review', detail.value.item.id, {
    previous: detail.value.review?.version || 0,
    verdict: decision.value,
    note: note.value,
  })
}
const metrics = computed(() => {
  const s = summary.value
  if (!s) return []
  return [
    { name: run.value.candidate, score: s.candidate },
    ...(s.baseline ? [{ name: run.value.baseline!, score: s.baseline }] : []),
  ]
})
const amount = (s: Metrics) => (s.cost == null ? '未计价' : '¥' + s.cost.toFixed(6))
const reportName = computed(() => props.report.suite.dataset.key + '-' + run.value.id + '.json')
function saveFile() {
  download(reportName.value, JSON.stringify(props.report, null, 2))
}
</script>
<template>
  <div class="panel-title">
    <div>
      <button class="link" @click="emit('back')"><ArrowLeft />返回评测列表</button>
      <h2>{{ datasetName(report.suite.dataset) }}</h2>
      <small
        >{{ time(run.created) }} · {{ run.actor }} · 知识代次 {{ run.epoch }} · {{ run.pipeline }} ·
        {{ run.id }}</small
      >
    </div>
    <div class="actions">
      <button @click="saveFile"><Download />导出报告</button>
      <button v-if="active(run)" :disabled="busy" @click="emit('cancel')">取消任务</button>
      <button v-else class="primary" :disabled="busy" @click="emit('rerun')">重新评测</button>
    </div>
  </div>
  <div v-if="active(run)" class="tags">
    <progress :value="run.done" :max="run.total"></progress>已完成 {{ run.done }} / {{ run.total }} 次问答 ·
    自动刷新
  </div>
  <div class="tags">
    <span
      class="badge"
      :class="run.summary && !blockers(run).length ? 'DONE' : active(run) ? 'PENDING' : 'FAILED'"
      >{{ verdict(run) }}</span
    >
    <span v-for="issue in blockers(run)" :key="issue">{{ issue }}</span>
    <span v-if="run.failure">{{ run.failure }}</span>
    <template v-if="summary && run.baseline"
      ><span class="chip">退步 {{ summary.regressions.length }} 题</span
      ><span class="chip">改善 {{ summary.gains.length }} 题</span></template
    >
  </div>
  <div class="comparison" v-if="summary?.baseline">
    <span>相对对照版本</span>
    <b
      >通过率
      {{ delta(((summary.candidate.passed - summary.baseline.passed) * 100) / summary.candidate.count) }}
      个百分点</b
    >
    <b>P95 {{ delta(summary.candidate.p95 - summary.baseline.p95) }} ms</b>
    <b>Token {{ delta(summary.candidate.tokens - summary.baseline.tokens) }}</b>
  </div>
  <template v-for="{ name, score } in metrics" :key="name">
    <div v-if="score.semantic" class="tags">
      <b>{{ name }} · 联合通过 {{ score.semantic.joint }} / {{ score.count }}</b>
      <span>语义通过 {{ score.semantic.passed }} · 缺失 {{ score.semantic.unavailable }}</span>
      <span>裁判 P95 {{ score.semantic.p95 }} ms · {{ number(score.semantic.tokens) }} Token（单列）</span>
    </div>
  </template>
  <div v-if="summary" class="scroll">
    <table>
      <thead>
        <tr>
          <th>版本</th>
          <th>规则通过率</th>
          <th>完整引用率</th>
          <th>拒答匹配</th>
          <th>Hit@5</th>
          <th>MRR@5</th>
          <th>Recall@5</th>
          <th>P50 / P95</th>
          <th>Token / 估算</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="({ name, score: s }, i) in metrics" :key="name">
          <td>
            <b>{{ i ? '对照' : '候选' }}</b
            ><small>{{ name }}</small>
          </td>
          <td>
            <b>{{ pct(s.passed, s.count) }}</b
            ><small>{{ s.passed }} / {{ s.count }}</small>
          </td>
          <td>
            {{ pct(s.covered, s.positives) }}<small>{{ s.covered }} / {{ s.positives }}</small>
          </td>
          <td>
            {{ pct(s.refused, s.negatives) }}<small>{{ s.refused }} / {{ s.negatives }}</small>
          </td>
          <td>{{ pct(s.hit, s.positives) }}</td>
          <td>{{ s.positives ? s.mrr.toFixed(3) : '—' }}</td>
          <td>{{ s.positives ? pct(s.recall, 1) : '—' }}</td>
          <td>{{ s.p50 }} / {{ s.p95 }} ms</td>
          <td>
            {{ number(s.tokens) }}<small>{{ amount(s) }}</small>
          </td>
        </tr>
      </tbody>
    </table>
  </div>
  <details v-if="summary">
    <summary>成本、规则与评分口径</summary>
    <article v-for="{ name, score } in metrics" :key="name">
      <p>{{ name }} · 错误 {{ score.errors }} · 降级 {{ score.degraded }} · {{ amount(score) }}</p>
      <small v-for="(u, m) in score.usage" :key="m"
        >{{ m }} · {{ u.calls }} 次 · 输入 {{ number(u.input) }} · 输出 {{ number(u.output) }} · 缺失
        {{ u.unknown }} 次 ·
        {{
          report.rates[m]
            ? '每百万输入 / 输出 ¥' + report.rates[m].input + ' / ¥' + report.rates[m].output
            : '未配置单价'
        }}</small
      >
    </article>
    <p class="hint">
      检索指标取第一次返回的前五个片段，仅统计应回答的题。规则核对引文、版本、必含短语或拒答原因。启用语义裁判时，裁判会读取参考答案和实际引文，三项满分且规则通过才计入联合通过。费用仅计有回执和单价的问答模型，不含裁判，缺数据时留空。
    </p>
    <small
      >最低通过率 {{ report.suite.dataset.rules.minPass }}% · 最低完整引用率
      {{ report.suite.dataset.rules.minCitation }}% · P95 ≤ {{ report.suite.dataset.rules.maxP95 }} ms ·
      候选 Token ≤ {{ report.suite.dataset.rules.maxTokens }} · 最多退步
      {{ report.suite.dataset.rules.maxRegressions }} 题</small
    >
  </details>
  <div class="actions failure-groups" v-if="summary && categories.length">
    <small>候选失败分布</small>
    <button
      v-for="[label, count] in categories"
      :key="label"
      :aria-pressed="filter === label"
      @click="filter = filter === label ? '' : label"
    >
      {{ label }} · {{ count }}
    </button>
  </div>
  <Grid
    :rows="visible"
    :columns="['题目', '候选', '对照', '变化', '复核', '操作']"
    :row-id="(r) => r.item.id"
    :search="(r) => r.item.id + r.item.question"
    hint="搜索题目"
  >
    <template #tools
      ><select aria-label="筛选结果" v-model="filter">
        <option value="">全部题目</option>
        <option v-for="f in ['未通过', '退步', '改善', '有问题']" :key="f">{{ f }}</option>
        <option v-for="[label] in categories" :key="label">{{ label }}</option>
      </select>
      <button v-if="summary && pending.length" :disabled="busy" @click="emit('derive', pending)">
        提取问题题目（{{ pending.length }}）
      </button></template
    >
    <template #default="{ row }">
      <td class="wide-cell">
        {{ row.item.question
        }}<small>{{ row.item.id }} · {{ row.category || row.item.refuse || '应回答' }}</small>
      </td>
      <td v-for="(trial, i) in [row.current, row.old]" :key="i">
        <span v-if="trial" class="badge" :class="joint(trial) ? 'DONE' : 'FAILED'">{{
          joint(trial) ? '通过' : '未通过'
        }}</span
        ><span v-else>—</span>
      </td>
      <td>{{ row.delta || '—' }}</td>
      <td>{{ row.review ? (row.review.verdict === 'ISSUE' ? '有问题' : '已确认') : '未复核' }}</td>
      <td><button class="link" @click="inspect(row.item.id)">查看明细</button></td>
    </template></Grid
  >
  <Modal v-if="detail" :title="'逐题复核 · ' + detail.item.id" wide :busy="busy" @close="selected = ''">
    <h3>{{ detail.item.question }}</h3>
    <p>
      {{
        detail.item.refuse
          ? '预期拒答 · ' + detail.item.refuse
          : '参考答案 · ' + (detail.item.answer || '按证据核对')
      }}
    </p>
    <details>
      <summary>原始标注与适用范围</summary>
      <pre>{{ JSON.stringify(detail.item, null, 2) }}</pre>
    </details>
    <div class="trials">
      <ResultDetail label="候选" :result="detail.current" /><ResultDetail
        v-if="run.baseline"
        label="对照"
        :result="detail.old"
      />
    </div>
    <form v-if="summary" @submit.prevent="review">
      <fieldset :disabled="busy">
        <label
          >人工结论<select v-model="decision">
            <option value="ISSUE">有问题，阻止发布</option>
            <option value="CONFIRMED">已确认，解除人工阻止</option>
          </select></label
        >
        <label
          >复核说明<textarea
            v-model.trim="note"
            required
            maxlength="800"
            rows="2"
            placeholder="写明依据，人工确认不能覆盖自动失败"
          />
        </label>
        <div v-if="error" class="warning" role="alert">{{ error }}</div>
        <button class="primary" :disabled="!note">保存复核</button>
      </fieldset>
    </form>
    <article v-for="r in report.reviews.filter((r) => r.example === selected)" :key="r.version">
      <b>{{ r.verdict === 'ISSUE' ? '有问题' : '已确认' }} · {{ r.actor }}</b
      ><small>{{ time(r.created) }} · {{ r.note }}</small>
    </article>
  </Modal>
</template>
<style scoped>
.comparison {
  background: var(--light);
  color: var(--brand);
  display: flex;
  gap: 12px 25px;
  flex-wrap: wrap;
  border-radius: 10px;
  padding: 12px 16px;
  margin-top: 14px;
  font-size: 13px;
}
.failure-groups {
  margin-top: 18px;
}
.failure-groups [aria-pressed='true'] {
  background: var(--light);
  color: var(--brand);
}
.panel-title {
  overflow-wrap: anywhere;
}
.trials {
  display: grid;
  gap: 14px;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 300px), 1fr));
  margin: 16px 0;
}
.scroll {
  margin-top: 16px;
}
h2 {
  margin: 12px 0 4px;
}
article {
  margin-top: 12px;
}
progress {
  accent-color: var(--brand);
}
</style>
