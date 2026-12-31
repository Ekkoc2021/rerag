<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { Activity, RefreshCw, RotateCcw } from '@lucide/vue'
import { notify, useTask } from '../api'
import type { Dataset } from '../quality'

type Entry = {
  id: string
  dataset: string
  ceiling: number
  current: boolean
  report: { groups: number; baseline: number; random: number; hard: number; regressions: number }
}
interface Board {
  release: { revision: number; id?: string; percent: number }
  models: Entry[]
  shadows: number
  served: number
  changed: number
  unavailable: number
}
const props = defineProps<{ datasets: Dataset[] }>()
const { request, run, busy, error } = useTask()
const route = 'improvement/ranker'
const board = ref<Board>()
const dataset = ref('')
const eligible = computed(() =>
  props.datasets.filter((d) => d.spaces.length === 1 && d.spaces.includes('course')),
)
watch(
  eligible,
  (rows) => {
    if (!rows.some((d) => d.id === dataset.value)) dataset.value = rows[0]?.id ?? ''
  },
  { immediate: true },
)
const selected = computed(() => board.value?.models.find((m) => m.dataset === dataset.value))
const active = computed(() => board.value?.models.find((m) => m.id === board.value?.release.id))
const status = computed(() => {
  const state = board.value?.release
  if (!state?.id) return '原排序'
  if (!active.value?.current) return '不可用 · 核查版本'
  return state.percent ? '灰度 ' + state.percent + '%' : '影子对照'
})
async function load() {
  board.value = await request<Board>(route)
}
const refresh = () => run(load)
onMounted(refresh)
function train() {
  run(async () => {
    await request(route + '/train', { body: { dataset: dataset.value } })
    await load()
    notify('排序训练完成，查看留一验证结果')
  })
}
function publish(id: string | null, percent = 0) {
  run(async () => {
    await request(route + '/rollout', { body: { id, percent, previous: board.value?.release.revision } })
    await load()
    notify(id ? '排序对照已更新' : '已恢复原排序')
  })
}
</script>
<template>
  <section class="panel ranking">
    <div class="line">
      <h2><Activity />反馈排序器</h2>
      <span v-if="board" class="pill">{{ status }} · r{{ board.release.revision }}</span>
      <button class="link refresh" :disabled="busy" @click="refresh"><RefreshCw />刷新对照</button>
    </div>
    <p>仅使用课程空间里已授权、经复核的正反例。影子对照会计算新排名，用户仍看到原排序。</p>
    <p role="alert" v-if="error">{{ error }}</p>
    <template v-if="board">
      <div class="readings">
        <span
          >影子比较<b>{{ board.shadows }}</b></span
        ><span
          >预览与灰度<b>{{ board.served }}</b></span
        >
        <span
          >排名有变化<b>{{ board.changed }}</b></span
        ><span
          >读取降级<b>{{ board.unavailable }}</b></span
        >
      </div>
      <div class="line">
        <small
          >当前实例启动以来的累计次数 ·
          {{ active ? '使用模型 ' + active.id.slice(0, 8) : '暂无活动模型' }}</small
        >
        <button class="link" :disabled="busy" v-if="board.release.id" @click="publish(null)">
          <RotateCcw />恢复原排序
        </button>
      </div>
      <div class="line" v-if="eligible.length">
        <select aria-label="训练数据集" v-model="dataset" :disabled="busy">
          <option v-for="d in eligible" :key="d.id" :value="d.id">
            {{ d.name }} · v{{ d.version }} · {{ d.size }} 条
          </option>
        </select>
        <button class="primary" :disabled="busy || !dataset" v-if="!selected" @click="train">
          训练并交叉验证
        </button>
      </div>
      <p v-else>
        还没有可用版本。请先在“标注与数据集”冻结一个包含至少四组不同问题、每组都有正负证据的课程版本。
      </p>
      <article v-if="selected">
        <strong>模型 {{ selected.id.slice(0, 8) }} · 逐题留出 {{ selected.report.groups }} 组</strong>
        <p>
          正例排在负例之前的组数　词面 {{ selected.report.baseline }}　随机负例
          {{ selected.report.random }}　审核负例 {{ selected.report.hard }}　退步
          {{ selected.report.regressions }}
        </p>
        <p>
          {{
            selected.ceiling
              ? '通过小流量门槛，最多开放 10%'
              : '仅限影子对照。灰度需要至少 40 组，胜过两种基准且没有退步。'
          }}
        </p>
        <div class="line" v-if="selected.current">
          <button class="primary" :disabled="busy || !!board.release.id" @click="publish(selected.id)">
            启用影子对照
          </button>
          <button
            class="link"
            v-if="selected.ceiling && board.release.id === selected.id && !board.release.percent"
            :disabled="busy"
            @click="publish(selected.id, selected.ceiling)"
          >
            开放 {{ selected.ceiling }}% 灰度
          </button>
        </div>
      </article>
    </template>
  </section>
</template>
<style scoped>
.ranking {
  display: grid;
  gap: 14px;
  min-width: 0;
}
.line,
h2 {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
}
h2,
p {
  margin: 0;
}
h2 svg {
  color: var(--primary, #156e6d);
}
.refresh {
  margin-left: auto;
}
small,
p {
  color: #566479;
  line-height: 1.75;
  font-size: 13px;
}
.pill {
  color: #116859;
  background: #e1f5ef;
  border-radius: 20px;
  font-size: 12px;
  padding: 5px 10px;
}
.readings {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(120px, 1fr));
  gap: 10px;
}
.readings span,
article {
  padding: 16px;
  border-radius: 12px;
  background: #f3f7fb;
  color: #465970;
  font-size: 13px;
}
.readings b {
  display: block;
  font-size: 23px;
  margin-top: 6px;
  color: #162f46;
}
article {
  display: grid;
  gap: 10px;
}
select {
  max-width: 100%;
}
</style>
