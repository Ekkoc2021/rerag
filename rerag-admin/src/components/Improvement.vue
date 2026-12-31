<script setup lang="ts">
import { computed, onMounted, onScopeDispose, ref } from 'vue'
import { Download, FlaskConical, GitBranch, RotateCcw, Archive, RefreshCw, ArrowUpRight } from '@lucide/vue'
import { notify, useTask } from '../api'
import { time } from '../domain'
import { causes, canRelease, type Improvement } from '../feedback'
import { active, download, pct, statusNames, type Run, type Dataset } from '../quality'
import type { Published } from '../agents'
import RankModels from './RankModels.vue'
import Progress from './Progress.vue'
import Modal from './Modal.vue'
defineProps<{ mode: 'data' | 'deploy' }>()
defineEmits<{ inspect: [id: string] }>()
const { run, busy, request, error } = useTask()
const data = ref<Improvement>()
const agents = ref<Published[]>([])
const selected = ref<string[]>([])
const key = ref('review'),
  name = ref('反馈复核集')
const thresholds = ref({
  minPass: 90,
  minCitation: 90,
  maxP95: 15000,
  maxRegressions: 0,
  maxTokens: 100000,
})
const dataset = ref(''),
  baseline = ref(''),
  candidate = ref(''),
  semantic = ref(false)
const focus = ref(''),
  editing = ref<Run>(),
  percent = ref(10),
  reason = ref('')
const previous = computed(() =>
  Math.max(
    0,
    ...(data.value?.versions.filter((d) => d.key === 'feedback_' + key.value).map((d) => d.version) ?? []),
  ),
)
const current = computed(() => data.value?.history.find((h) => h.revision === data.value?.revision))
const formats = ['SFT', 'DPO', 'EMBEDDING', 'RERANKER', 'REGRESSION']
const report = computed(() => data.value?.runs.find((r) => r.id === focus.value) ?? data.value?.runs[0])
const format = ref('SFT')
const available = computed(
  () => data.value?.versions.filter((d) => !data.value?.retired.includes(d.id)) ?? [],
)
async function load() {
  data.value = await request<Improvement>('improvement')
  if (!available.value.some((v) => v.id === dataset.value)) dataset.value = available.value[0]?.id || ''
  agents.value = await request<Published[]>('agents')
}
const refresh = () => run(load)
onMounted(refresh)
const timer = window.setInterval(() => {
  if (!editing.value && !error.value && !document.hidden && data.value?.runs.some(active)) refresh()
}, 5000)
onScopeDispose(() => clearInterval(timer))
function freeze() {
  run(async () => {
    const members = data
      .value!.approved.filter((c) => selected.value.includes(c.id))
      .map(({ id, revision }) => ({ id, revision }))
    const version = await request<Dataset>('improvement/versions', {
      body: {
        key: key.value,
        name: name.value,
        previous: previous.value,
        rules: thresholds.value,
        members,
      },
    })
    selected.value = []
    notify('已生成 ' + version.name + ' v' + version.version + '，同步至质量评测')
    await load()
  })
}
function exportData(d: Dataset) {
  run(async () => {
    const text = await request<string>('improvement/export?dataset=' + d.id + '&format=' + format.value)
    download(d.key + '-v' + d.version + '-' + format.value + '.jsonl', text)
    notify('已导出 ' + text.trim().split('\n').length + ' 条，请按内部数据要求保管')
  })
}
function start() {
  run(async () => {
    const task = await request<Run>('quality/runs', {
      body: {
        dataset: dataset.value,
        baseline: baseline.value,
        candidate: candidate.value,
        semantic: semantic.value,
        requestId: crypto.randomUUID(),
      },
    })
    focus.value = task.id
    notify('双版本任务已提交，完成后自动更新')
    await load()
  })
}
function openRelease(task: Run, rollback = false) {
  editing.value = task
  percent.value = rollback ? 0 : 10
  reason.value = ''
  error.value = ''
}
function publish() {
  run(async () => {
    await request('improvement/rollout', {
      body: {
        run: editing.value!.id,
        previous: data.value!.revision,
        percent: percent.value,
        reason: reason.value,
      },
    })
    editing.value = undefined
    notify(percent.value ? '反馈优化通道已更新' : '通道已回滚至基线')
    await load()
  })
}
const versionName = (id: string) => {
  const d = data.value?.versions.find((v) => v.id === id)
  return d ? d.name + ' v' + d.version : id
}
const rollbackTask = computed(() => data.value?.runs.find((r) => r.id === current.value?.run))
</script>
<template>
  <section class="panel improvement">
    <div class="panel-title">
      <h2>{{ mode === 'data' ? '复核样本池' : '双版本评测' }}</h2>
      <button class="link" @click="refresh"><RefreshCw />刷新</button>
    </div>
    <Progress v-bind="{ busy, error }" @retry="refresh" />
    <template v-if="data && mode === 'data'">
      <div class="split">
        <div>
          <small>只显示用户同意复用且复核有效的最近 500 条。每版最多 100 条，问题不能重复。</small>
          <div class="sample-rows">
            <div v-for="item in data.approved" :key="item.id" class="sample">
              <label
                ><input type="checkbox" v-model="selected" :value="item.id" /><span
                  >{{ item.question
                  }}<small
                    >{{ causes[item.cause] }} · 标注 v{{ item.revision }} · {{ item.actor }}</small
                  ></span
                ></label
              >
              <button class="link" @click="$emit('inspect', item.id)">复查</button>
            </div>
            <p v-if="!data.approved.length" class="hint">
              从收件箱进入「复盘与标注」，核实出处后再回来选样本。
            </p>
          </div>
        </div>
        <form class="freeze" @submit.prevent="freeze">
          <h3><Archive />创建数据版本</h3>
          <label
            >版本系列<input required v-model.trim="key" pattern="[a-z][a-z0-9_\-]{0,30}" maxlength="31"
          /></label>
          <label>显示名称<input required v-model.trim="name" maxlength="80" /></label>
          <div class="pair">
            <label
              >最低通过率 %<input
                type="number"
                min="1"
                max="100"
                required
                v-model.number="thresholds.minPass"
            /></label>
            <label
              >最低引用率 %<input
                type="number"
                min="0"
                max="100"
                required
                v-model.number="thresholds.minCitation"
            /></label>
            <label
              >P95 上限 ms<input
                type="number"
                min="1"
                max="600000"
                required
                v-model.number="thresholds.maxP95"
            /></label>
            <label
              >Token 上限<input
                type="number"
                min="1"
                max="50000000"
                required
                v-model.number="thresholds.maxTokens"
            /></label>
          </div>
          <small>自动生成同版回归题，禁止已通过题退步。</small>
          <button class="primary" :disabled="busy || !selected.length || selected.length > 100">
            生成 v{{ previous + 1 }} · 已选 {{ selected.length }} 条
          </button>
        </form>
      </div>
    </template>
    <template v-if="data && mode === 'deploy'">
      <form class="compare" @submit.prevent="start">
        <label
          >回归题集<select required v-model="dataset">
            <option value="">选择版本</option>
            <option v-for="d in available" :key="d.id" :value="d.id">
              {{ versionName(d.id) }} · {{ d.size }} 道
            </option>
          </select></label
        >
        <label
          >基线<select v-model="baseline" required>
            <option value="">选择基线</option>
            <option v-for="a in agents" :key="a.ref" :value="a.ref">{{ a.ref }}</option>
          </select></label
        >
        <label
          >候选<select v-model="candidate" required>
            <option value="">选择候选</option>
            <option v-for="a in agents" :key="a.ref" :value="a.ref">{{ a.ref }}</option>
          </select></label
        >
        <button class="primary" :disabled="busy || baseline === candidate || !dataset">
          <FlaskConical />运行对比
        </button>
      </form>
      <div class="spread" style="flex-wrap: wrap; gap: 12px">
        <label class="inline"
          ><input type="checkbox" v-model="semantic" />加用语义裁判（额外模型用量）</label
        ><a class="link" href="#governance">配置已发布助手 <ArrowUpRight /></a>
      </div>
      <template v-if="report">
        <hr />
        <select
          aria-label="选择对比记录"
          :value="report.id"
          @change="focus = ($event.target as HTMLSelectElement).value"
        >
          <option v-for="task in data.runs" :key="task.id" :value="task.id">
            {{ time(task.created) }} · {{ versionName(task.dataset) }} · {{ statusNames[task.status] }}
          </option>
        </select>
        <div class="spread report-title">
          <b>{{ report.baseline }} → {{ report.candidate }}</b
          ><a class="link" :href="'#quality?run=' + report.id">逐题报告 <ArrowUpRight /></a>
        </div>
        <div v-if="report.summary?.baseline" class="pair">
          <div
            v-for="(metric, i) in [report.summary.baseline, report.summary.candidate]"
            :key="i"
            class="measure"
          >
            <small>{{ i ? '候选' : '基线' }} · 通过 {{ metric.passed }} / {{ metric.count }}</small>
            <strong>{{ pct(metric.passed, metric.count) }}</strong>
            <div class="bar"><i :style="{ width: (100 * metric.passed) / metric.count + '%' }"></i></div>
            <span>引用完整 {{ metric.covered }} / {{ metric.positives }} · P95 {{ metric.p95 }} ms</span>
            <small
              >P50 {{ metric.p50 }} ms · {{ metric.tokens.toLocaleString() }} tokens · 错误
              {{ metric.errors }}</small
            >
          </div>
        </div>
        <p v-if="report.summary" class="hint">
          提升 {{ report.summary.gains.length }} 题 · 回退 {{ report.summary.regressions.length }} 题 ·
          复核问题 {{ report.issues }} 项<br />{{
            report.stale
              ? '知识版本或流水线已变化，请重新评测'
              : report.summary.blockers.join(' · ') ||
                (canRelease(report) ? '报告达标，发布前服务端会复核授权、版本和门禁' : '暂不满足灰度条件')
          }}
        </p>
        <p v-else>
          {{ statusNames[report.status] }} · {{ report.done }} / {{ report.total }} {{ report.failure }}
        </p>
        <button
          class="primary"
          :disabled="busy || data.retired.includes(report.dataset) || !canRelease(report)"
          @click="openRelease(report)"
        >
          <GitBranch />配置灰度
        </button>
      </template>
      <p v-else class="hint">先生成数据版本，再选择两个不同的已发布助手进行对比。</p>
    </template>
  </section>
  <section class="panel improvement" v-if="data && mode === 'data'">
    <div class="panel-title">
      <h2>数据版本</h2>
      <select v-model="format" aria-label="导出格式" style="width: auto">
        <option v-for="f of formats" :key="f">{{ f }}</option>
      </select>
    </div>
    <small
      >SFT 需要标准答案，DPO 需要核对过的同题偏好对。向量和重排训练需要正负证据。REGRESSION
      包含所有回归题。</small
    >
    <div class="version" v-for="d in data.versions" :key="d.id">
      <div>
        <b>{{ d.name }} · v{{ d.version }}</b
        ><small>{{ d.key }} · {{ d.size }} 题 · {{ time(d.created) }}</small>
      </div>
      <small v-if="data.retired.includes(d.id)">标注或授权已变更 · 停止复用</small>
      <button v-else @click="exportData(d)" :disabled="busy"><Download />下载 JSONL</button>
    </div>
  </section>
  <section class="panel improvement" v-if="data && mode === 'deploy'">
    <div class="panel-title">
      <h2>反馈优化通道</h2>
      <button v-if="current?.percent && rollbackTask" @click="openRelease(rollbackTask, true)">
        <RotateCcw />回滚基线
      </button>
    </div>
    <small
      >仅影响主动选择此通道的问答。按租户和账号固定分组，百分比是分桶范围。默认问答及其他智能体不变。</small
    >
    <div class="version" v-for="r in data.history" :key="r.revision">
      <div>
        <b
          >v{{ r.revision }} ·
          {{ r.percent ? r.candidate + ' · ' + r.percent + '%' : '回滚至 ' + r.baseline }}</b
        ><small>{{ time(r.created) }} · {{ r.actor }} · {{ r.reason }}</small>
      </div>
      <span v-if="r.revision === data.revision" class="chip">当前配置</span>
    </div>
  </section>
  <Modal
    v-if="editing"
    :title="percent === 0 ? '确认回滚' : '配置反馈通道'"
    :busy="busy"
    @close="editing = undefined"
  >
    <form class="freeze" @submit.prevent="publish">
      <p>{{ editing.baseline }} → {{ editing.candidate }}</p>
      <label v-if="percent > 0"
        >候选分流比例<select v-model.number="percent">
          <option
            v-for="v of [5, 10, 25, 50, 75, 100]"
            :key="v"
            :value="v"
            :disabled="
              v === 100 && (!current?.percent || current.percent === 100 || current.run !== editing.id)
            "
          >
            {{ v }}%
          </option>
        </select></label
      >
      <p class="hint">
        {{
          percent
            ? '首次发布需先灰度观察，通过后再切换通道全量。'
            : '所有通道请求将恢复到已发布的基线助手。'
        }}
      </p>
      <label>变更说明<textarea required maxlength="240" v-model.trim="reason" rows="3"></textarea></label>
      <p v-if="error" role="alert" class="danger">{{ error }}</p>
      <button :disabled="busy || !reason" class="primary">确认变更</button>
    </form>
  </Modal>
  <RankModels v-if="data && mode === 'deploy'" :datasets="available" />
</template>
<style scoped>
.improvement .hint {
  margin: 14px 0;
}
.split {
  display: grid;
  grid-template-columns: 1.6fr 1fr;
  align-items: start;
  gap: 24px;
}
.split > *,
.compare > *,
.pair > * {
  min-width: 0;
}
.sample-rows {
  margin-top: 12px;
  max-height: 465px;
  overflow: auto;
  padding-right: 6px;
}
.sample,
.version {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  border-bottom: 1px solid var(--line);
  padding: 14px 0;
  overflow-wrap: anywhere;
}
.sample label,
.inline {
  display: flex;
  align-items: center;
  gap: 12px;
  cursor: pointer;
  font-size: 14px;
}
.sample small,
.version small,
.measure small {
  display: block;
  margin-top: 6px;
}
.sample:hover {
  background: #f8faff;
}
.sample button,
.version button {
  flex: none;
}
input[type='checkbox'] {
  width: 16px;
  flex: none;
  margin: 0;
  accent-color: var(--brand);
}
.freeze,
.measure {
  display: grid;
  gap: 14px;
  background: #f6f8fe;
  border-radius: 14px;
  padding: 18px;
}
.freeze h3,
.report-title {
  display: flex;
  align-items: center;
  gap: 9px;
  flex-wrap: wrap;
}
.pair {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}
.compare {
  display: grid;
  grid-template-columns: 1.35fr 1fr 1fr auto;
  gap: 12px;
  align-items: end;
  margin-bottom: 15px;
}
.measure {
  gap: 8px;
  font-size: 14px;
}
.measure strong {
  font-size: 29px;
}
.measure + .measure {
  background: linear-gradient(125deg, #eeefff, #f2f8ff);
  color: #3049c0;
}
.bar {
  height: 7px;
  background: #e0e5f1;
  border-radius: 5px;
  overflow: hidden;
}
.bar i {
  display: block;
  height: 100%;
  background: #89a3c4;
}
.measure + .measure i {
  background: var(--accent);
}
.report-title {
  margin: 18px 0;
}
hr {
  border: 0;
  border-top: 1px solid var(--line);
  margin: 20px 0;
}
@media (max-width: 1050px) {
  .split {
    grid-template-columns: 1fr;
  }
  .compare {
    grid-template-columns: 1fr 1fr;
  }
}
@media (max-width: 640px) {
  .pair,
  .compare {
    grid-template-columns: 1fr;
  }
  .version {
    flex-wrap: wrap;
  }
  .freeze {
    padding: 14px;
  }
  .sample {
    gap: 4px;
  }
}
</style>
