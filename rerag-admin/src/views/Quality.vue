<script setup lang="ts">
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { Plus, RefreshCw, FlaskConical, ShieldCheck, BookOpenCheck, ChartNoAxesCombined } from '@lucide/vue'
import { notify, useTask } from '../api'
import { time, number } from '../domain'
import type { Governance } from '../agents'
import {
  active,
  pct,
  verdict,
  blockers,
  datasetName,
  download,
  jsonLines,
  gateReports,
  type Example,
  type Dataset,
  type Run,
  type Report,
  type Suite,
  type Overview,
  type Monitor,
} from '../quality'
import SetEditor from '../quality/SetEditor.vue'
import RunEditor from '../quality/RunEditor.vue'
import RunReport from '../quality/RunReport.vue'
import MonitorPanel from '../quality/MonitorPanel.vue'
import Grid from '../components/Grid.vue'
import Progress from '../components/Progress.vue'

const { busy, error, request, run } = useTask()
const data = ref<Overview>()
const governance = ref<Governance>()
const tabs = { runs: '评测任务', datasets: '评测题集', gates: '发布门禁', monitor: '持续巡检' }
const monitor = ref<Monitor>()
function changeMonitor(body: object) {
  run(async () => {
    monitor.value = await request<Monitor>('quality/monitor', { method: 'PUT', body })
    notify('巡检配置已记录')
  })
}
const tab = ref<keyof typeof tabs>('runs')
const editor = ref<'sets' | 'gate' | 'run'>()
const source = ref<Suite>()
const derived = ref(false)
const seed = ref<Run>()
const initial = ref('')
const report = ref<Report>()
const latest = computed(() => data.value?.runs.find((r) => r.summary))
const gateIds = computed(() =>
  data.value ? gateReports(data.value.gates, data.value.runs) : new Set<string>(),
)
const kpis = computed(() => {
  const current = latest.value?.summary?.candidate
  return [
    {
      label: '题集版本',
      value: data.value?.datasets.length ?? 0,
      note: '按版本保存题目和标准',
      icon: BookOpenCheck,
    },
    {
      label: '进行中的任务',
      value: data.value?.runs.filter(active).length ?? 0,
      note: '每个版本独立生成答案',
      icon: FlaskConical,
    },
    {
      label: '最近通过率',
      value: current ? pct(current.passed, current.count) : '—',
      note: latest.value?.candidate || '暂无完整报告',
      icon: ChartNoAxesCombined,
    },
    {
      label: '已启用门禁',
      value: data.value?.gates.filter((g) => g.dataset).length ?? 0,
      note: '按智能体控制发布',
      icon: ShieldCheck,
    },
  ]
})
const name = (id: string | null) => datasetName(data.value?.datasets.find((d) => d.id === id))
async function load() {
  data.value = await request<Overview>('quality')
  if (!report.value) monitor.value = await request<Monitor>('quality/monitor')
  const id = report.value?.run.id
  if (id) {
    const value = await request<Report>('quality/runs/' + id)
    if (report.value?.run.id === id) report.value = value
  }
}
const refresh = () => run(load)
let timer: number
onMounted(() => {
  const target = new URLSearchParams(location.hash.split('?')[1] || '').get('run')
  if (target && /^[a-f0-9-]{36}$/.test(target)) {
    run(async () => {
      await load()
      report.value = await request<Report>('quality/runs/' + target)
    })
  } else refresh()
  timer = window.setInterval(() => {
    // A reviewer must keep the revision they actually inspected, even while other jobs finish.
    const watching = report.value
      ? active(report.value.run)
      : data.value?.runs.some(active) || tab.value === 'monitor'
    if (!editor.value && !busy.value && !error.value && !document.hidden && watching) refresh()
  }, 4000)
})
onBeforeUnmount(() => clearInterval(timer))
function close() {
  editor.value = undefined
  error.value = ''
}
function edit(dataset?: Dataset, problems?: Example[]) {
  run(async () => {
    source.value =
      problems && report.value
        ? { dataset: report.value.suite.dataset, cases: problems }
        : dataset
          ? await request<Suite>('quality/datasets/' + dataset.id)
          : undefined
    derived.value = !!problems
    editor.value = 'sets'
  })
}
function configure(mode: 'gate' | 'run', dataset?: string, previous?: Run) {
  run(async () => {
    governance.value = await request<Governance>('governance')
    seed.value = previous
    initial.value = dataset || ''
    editor.value = mode
  })
}
function save(body: object) {
  run(async () => {
    if (editor.value === 'sets') {
      const saved = await request<Dataset>('quality/datasets', { body })
      notify('已保存 ' + datasetName(saved))
      tab.value = 'datasets'
    } else if (editor.value === 'gate') {
      await request('quality/gates', { method: 'PUT', body })
      notify('门禁策略已记录')
      tab.value = 'gates'
    } else {
      const job = await request<Run>('quality/runs', { body })
      notify('评测任务已创建 · ' + job.id.slice(0, 8))
      tab.value = 'runs'
    }
    report.value = undefined
    close()
    await load()
  })
}
function open(row: Pick<Run, 'id'>) {
  run(async () => {
    report.value = await request<Report>('quality/runs/' + row.id)
  })
}
function cancel(row: Run) {
  if (!confirm('取消任务？已执行的模型调用仍可能计费，未完成报告不能放行。')) return
  run(async () => {
    await request('quality/runs/' + row.id + '/cancel', { method: 'POST' })
    await load()
  })
}
function review(id: string, body: object) {
  run(async () => {
    await request('quality/runs/' + report.value!.run.id + '/reviews/' + id, { method: 'PUT', body })
    await load()
    notify('复核意见已记录')
  })
}
function exportCases(row: Dataset) {
  run(async () => {
    const suite = await request<Suite>('quality/datasets/' + row.id)
    download(row.key + '-v' + row.version + '.jsonl', jsonLines(suite.cases))
  })
}
function back() {
  report.value = undefined
  refresh()
}
function newItem() {
  if (tab.value === 'datasets' || (tab.value === 'runs' && !data.value?.datasets.length)) edit()
  else configure(tab.value === 'gates' ? 'gate' : 'run')
}
</script>
<template>
  <div class="quality">
    <div v-if="!report && data" class="quality-stats">
      <article v-for="k in kpis" :key="k.label" class="panel">
        <div class="spread">{{ k.label }}<component :is="k.icon" /></div>
        <strong>{{ k.value }}</strong
        ><small>{{ k.note }}</small>
      </article>
    </div>
    <section class="panel">
      <Progress v-if="!editor && (!data || !!error)" v-bind="{ busy, error }" @retry="refresh" />
      <RunReport
        v-if="report"
        v-bind="{ report, busy, error }"
        @back="back"
        @review="review"
        @derive="(cases) => edit(undefined, cases)"
        @rerun="configure('run', undefined, report.run)"
        @cancel="cancel(report.run)"
      />
      <template v-else-if="data">
        <div class="panel-title">
          <div class="tabs">
            <button v-for="(label, id) in tabs" :key="id" :class="{ chosen: tab === id }" @click="tab = id">
              {{ label }}
            </button>
          </div>
          <div class="actions">
            <button :disabled="busy" @click="refresh"><RefreshCw />刷新</button>
            <button v-if="tab !== 'monitor'" class="primary" :disabled="busy" @click="newItem">
              <Plus />{{
                tab === 'gates'
                  ? '设置发布门禁'
                  : tab === 'datasets' || !data.datasets.length
                    ? '新建题集'
                    : '新建评测'
              }}
            </button>
          </div>
        </div>
        <template v-if="tab === 'runs'">
          <small
            >最近 100 个任务 · 知识代次 {{ data.epoch }} · {{ data.pipeline }} · 运行时每 4
            秒自动更新</small
          >
          <Grid
            :rows="data.runs"
            :row-id="(r) => r.id"
            :columns="['候选 / 对照', '验收题集', '进度', '通过率', '候选用量', '结论', '操作']"
            :search="(r) => r.candidate + r.id + name(r.dataset) + (r.baseline || '')"
            hint="搜索版本、题集或任务编号"
            empty="还没有评测。先创建题集，再选择要比较的智能体版本。"
          >
            <template #default="{ row: r }">
              <td>
                <b>{{ r.candidate }}</b
                ><small>{{ r.baseline ? '对照 ' + r.baseline : '单版评测' }}</small>
              </td>
              <td>
                {{ name(r.dataset) }}<small>{{ time(r.created) }} · {{ r.actor }}</small>
              </td>
              <td>
                {{ r.done }} / {{ r.total }}<small>{{ r.id.slice(0, 8) }}</small>
              </td>
              <td>
                {{ r.summary ? pct(r.summary.candidate.passed, r.summary.candidate.count) : '—'
                }}<small v-if="r.summary && r.baseline">退步 {{ r.summary.regressions.length }} 题</small>
              </td>
              <td>
                {{ number(r.summary?.candidate.tokens)
                }}<small v-if="r.summary">{{
                  r.summary.candidate.cost == null ? '未计价' : '¥' + r.summary.candidate.cost.toFixed(6)
                }}</small>
              </td>
              <td>
                <span
                  class="badge"
                  :class="active(r) ? 'PENDING' : r.summary && !blockers(r).length ? 'DONE' : 'FAILED'"
                  >{{ verdict(r) }}</span
                >
                <small v-if="r.summary?.candidate.semantic"
                  >联合 {{ pct(r.summary.candidate.semantic.joint, r.summary.candidate.count) }}</small
                >
                <small v-if="gateIds.has(r.id)"
                  >门禁依据{{
                    data.gates.some((g) => g.agent === r.candidate.split('@')[0] && g.semantic) &&
                    !r.summary?.candidate.semantic
                      ? ' · 缺少必需裁判'
                      : ''
                  }}</small
                >
              </td>
              <td>
                <div class="actions">
                  <button class="link" :disabled="busy" @click="open(r)">查看报告</button
                  ><button v-if="active(r)" class="link" :disabled="busy" @click="cancel(r)">
                    取消任务
                  </button>
                  <button class="link" v-else :disabled="busy" @click="configure('run', undefined, r)">
                    重跑
                  </button>
                </div>
              </td>
            </template>
          </Grid>
        </template>
        <template v-else-if="tab === 'datasets'">
          <small>每个版本最多 100 题，保存后保留原始标注和通过条件。可导入现有 JSONL 开发题。</small>
          <Grid
            :rows="data.datasets"
            :row-id="(r) => r.id"
            :columns="['名称 / 版本', '题量', '授权范围', '通过条件', '保存时间', '操作']"
            :search="(r) => datasetName(r)"
            empty="从营业厅示例开始，或导入自己的 JSONL 题目。"
          >
            <template #default="{ row: d }"
              ><td>
                <b>{{ d.name }}</b
                ><small>{{ d.key }}@{{ d.version }}</small>
              </td>
              <td>{{ d.size }}</td>
              <td>{{ d.spaces.join(' · ') }}</td>
              <td>
                通过率 ≥ {{ d.rules.minPass }}%<small>完整引用 ≥ {{ d.rules.minCitation }}%</small>
              </td>
              <td>
                {{ time(d.created) }}<small>{{ d.actor }}</small>
              </td>
              <td>
                <div class="actions">
                  <button class="link" :disabled="busy" @click="configure('run', d.id)">发起评测</button>
                  <button class="link" :disabled="busy" @click="edit(d)">查看与修订</button
                  ><button class="link" :disabled="busy" @click="exportCases(d)">导出</button>
                </div>
              </td></template
            >
          </Grid>
        </template>
        <template v-else-if="tab === 'monitor'">
          <MonitorPanel
            v-if="monitor"
            v-bind="{ monitor, data, busy }"
            @change="changeMonitor"
            @inspect="open({ id: $event })"
          />
        </template>
        <template v-else>
          <small
            >启用后，发布与回退必须通过指定题集、对照版本对应的最近一次评测。已在线的版本不会自动下线。</small
          >
          <Grid
            :rows="data.gates"
            :columns="['智能体', '验收题集', '对照版本', '策略修订', '变更原因']"
            :row-id="(r) => r.agent"
            empty="尚未设置门禁。启用前仍可按原有流程发布。"
          >
            <template #default="{ row: g }"
              ><td>
                <b>{{ g.agent }}</b>
              </td>
              <td>
                {{ g.dataset ? name(g.dataset) : '已停用' }}<small v-if="g.semantic">须语义裁判</small>
              </td>
              <td>{{ g.baseline || '单版' }}</td>
              <td>
                #{{ g.revision }} · {{ g.actor }}<small>{{ time(g.created) }}</small>
              </td>
              <td>{{ g.reason }}</td></template
            >
          </Grid>
          <details v-if="data.history.length">
            <summary>最近 50 次策略变更</summary>
            <p v-for="g in data.history" :key="g.agent + ':' + g.revision">
              {{ g.agent }} #{{ g.revision }} · {{ g.dataset ? name(g.dataset) : '已停用' }} ·
              {{ g.baseline || '单版' }} · {{ g.actor }} · {{ time(g.created) }} · {{ g.reason }}
            </p>
          </details>
        </template>
      </template>
    </section>
    <SetEditor
      v-if="editor === 'sets'"
      v-bind="{ source, derived, busy, error }"
      @close="close"
      @save="save"
    />
    <RunEditor
      v-else-if="editor && governance && data"
      v-bind="{ data, governance, initial, seed, busy, error }"
      :gate-mode="editor === 'gate'"
      :judge-ready="!!monitor?.judgeReady"
      @close="close"
      @save="save"
    />
  </div>
</template>
<style scoped>
.quality,
.quality-stats {
  display: grid;
  gap: 16px;
  min-width: 0;
  grid-template-columns: minmax(0, 1fr);
}
.quality-stats {
  grid-template-columns: repeat(4, minmax(0, 1fr));
}
.quality-stats article {
  padding: 18px 20px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.quality-stats strong {
  display: block;
  font-size: 26px;
  line-height: 1.6;
  font-variant-numeric: tabular-nums;
}
.quality-stats .spread {
  color: var(--muted);
  font-size: 13px;
}
.quality-stats svg {
  color: var(--brand);
}
@media (max-width: 960px) {
  .quality-stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }
  .quality-stats article {
    padding: 12px;
  }
}
</style>
