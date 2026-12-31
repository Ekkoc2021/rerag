<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import corpus from '../../evaluation/academy59/lines.json'
import recordings from './lineReplay.json'
import { assess, exactSet, readEvents, type Answer } from './circuit'
import { status, download } from './model'

interface Manual {
  scene: string
  id: string
  doc: string
  name: string
  facts: string[][]
  questions: [string, number[]][]
}
const manuals = corpus as Manual[]
const sessions: Record<string, typeof recordings.before> = recordings
const versions = Object.keys(sessions)
const versionNames: Record<string, string> = {
  before: '首次验证',
  after: '首轮修正',
  final: '复跑波动',
  release: '账务隔离后',
}
const version = ref(versions.at(-1)!)
const scene = ref(0)
const number = ref(0)
const chosen = ref<number[]>([])
const checked = ref(false)
const advanced = ref(false)
const stream = ref(false)
const manual = computed(() => manuals[scene.value])
const item = computed(() => manual.value.questions[number.value])
const wanted = computed(() => item.value[1])
const key = computed(() => manual.value.id + (number.value + 1))
const strategy = computed(() => (advanced.value ? 'ADVANCED' : 'RERAG'))
const record = computed(
  () =>
    sessions[version.value].find(
      (r) => r.id === key.value && r.sse === stream.value && r.strategy === strategy.value,
    )!,
)
const result = ref('')
const pending = ref(false)
const remaining = ref(0)
let timer: ReturnType<typeof setInterval> | undefined
function throttle(header: string | null) {
  const seconds = /^\d{1,5}$/.test(header || '') ? Math.max(1, Number(header)) : 2
  const until = Date.now() + seconds * 1000
  remaining.value = seconds
  clearInterval(timer)
  timer = setInterval(() => {
    remaining.value = Math.max(0, Math.ceil((until - Date.now()) / 1000))
    if (!remaining.value) clearInterval(timer)
  }, 500)
}
onUnmounted(() => clearInterval(timer))
let active: AbortController | undefined
function selectScene(index: number) {
  scene.value = index
  number.value = 0
}
function clear() {
  active?.abort()
  active = undefined
  result.value = ''
  pending.value = false
}
watch([scene, number], () => {
  checked.value = false
  chosen.value = []
})
watch([scene, number, advanced, stream, version], clear)
onUnmounted(clear)

async function run() {
  if (pending.value || remaining.value) return
  const controller = (active = new AbortController())
  pending.value = true
  result.value = ''
  const start = performance.now()
  try {
    const res = await fetch('/api/v1/answers' + (stream.value ? '/stream' : ''), {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-Rerag-UI': 'course',
        'X-Rerag-Strategy': strategy.value,
      },
      body: JSON.stringify({ question: item.value[0], dimensions: {} }),
      signal: AbortSignal.any([controller.signal, AbortSignal.timeout(90000)]),
    })
    if (active !== controller) return
    if (res.status === 429) throttle(res.headers.get('Retry-After'))
    if (!res.ok)
      throw Error(
        'HTTP ' + res.status + (res.status === 429 ? '，请按限流窗口稍后再试' : '，请检查课程服务'),
      )
    const r: Answer = stream.value ? readEvents(await res.text()) : await res.json()
    if (active !== controller) return
    const ok = assess(
      r,
      manual.value.doc,
      wanted.value.map((i) => manual.value.facts[i][1]),
    )
    result.value = [
      ok ? '现场通过' : '现场未通过',
      Math.round(performance.now() - start) + ' ms',
      r.answer || r.refusalReason,
      ...r.citations.map((c) => c.chunkId + '@' + c.documentVersion),
    ].join('\n')
  } catch (e) {
    if (active === controller) result.value = e instanceof Error ? e.message : '请求中断'
  } finally {
    if (active === controller) pending.value = false
  }
}
</script>
<template>
  <div class="tabs">
    <button
      v-for="(m, i) in manuals"
      :key="m.id"
      :aria-pressed="i === scene"
      @click="selectScene(i)"
    >
      {{ m.scene }}
    </button>
  </div>
  <section>
    <div class="tabs">
      <span class="kicker">{{ manual.name }} · 第 1 版</span>
      <button v-for="(_, i) in manual.questions" :key="i" :aria-pressed="i === number" @click="number = i">
        {{ manual.id }}{{ i + 1 }}
      </button>
    </div>
    <h2>{{ item[0] }}</h2>
    <p>勾选能支撑完整答案的条款。只要缺一项就全部留空，表示需要拒答。</p>
    <div class="columns">
      <label
        class="tile"
        v-for="([title, value], i) in manual.facts"
        :key="i"
        :class="{ selected: chosen.includes(i) }"
      >
        <input type="checkbox" v-model="chosen" :value="i" @change="checked = false" />{{ title }}
        <b>{{ value }}</b>
      </label>
    </div>
    <button class="primary" @click="checked = true">核对依据</button>
    <div v-if="checked" class="hint" :class="{ caution: !exactSet(chosen, wanted) }">
      {{ exactSet(chosen, wanted) ? '判断正确' : '再核对提问的对象与范围' }} ·
      {{
        wanted.map((i) => manual.facts[i][0]).join(' ＋ ') ||
        '手册没有完整依据，应拒答并转有权限的业务系统核实。'
      }}
    </div>
  </section>
  <section v-if="checked">
    <h3>小主机回放 · {{ key }}</h3>
    <div class="tabs">
      <button v-for="v in versions" :key="v" :aria-pressed="v === version" @click="version = v">
        {{ versionNames[v] }} {{ sessions[v].filter((r) => r.ok).length }}/72
      </button>
      <button :aria-pressed="advanced" @click="advanced = !advanced">{{ strategy }} · 切换策略</button>
      <button :aria-pressed="stream" @click="stream = !stream">
        {{ stream ? '流式' : '普通' }} · 切换通道
      </button>
    </div>
    <div class="hint" :class="{ caution: !record.ok }">
      <b>{{ record.ok ? '通过' : '未通过' }} · {{ record.ms }} ms</b>
      <p>{{ record.text || record.reason }}</p>
      {{ record.steps.join(' → ') }}
      <details v-if="record.refs.length">
        <summary>证据编号</summary>
        <div v-for="r in record.refs" :key="r">{{ r }}</div>
      </details>
    </div>
    <button
      class="outline"
      @click="
        download(key + '.json', { question: item[0], selected: chosen, expected: wanted, version, record })
      "
    >
      保存实验记录
    </button>
    <p v-if="status?.offline">当前为离线回放。联机验证需要在课程库发布三份专线手册。</p>
    <template v-else>
      <p>先按本课讲义核对手册版本。现场按原文严格比对，缺少手册时不能据此判定拒答正确。</p>
      <button class="primary" :disabled="remaining > 0" @click="pending ? clear() : run()">
        {{ remaining ? remaining + ' 秒后可重试' : pending ? '停止请求' : '发送真实请求' }}
      </button>
      <pre v-if="result" aria-live="polite">{{ result }}</pre>
    </template>
  </section>
</template>
