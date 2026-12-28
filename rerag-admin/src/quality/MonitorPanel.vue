<script setup lang="ts">
import { computed, ref } from 'vue'
import { time } from '../domain'
import { datasetName, type Monitor, type Overview } from '../quality'

const props = defineProps<{ data: Overview; monitor: Monitor; busy: boolean }>()
const emit = defineEmits<{ change: [body: object]; inspect: [id: string] }>()
const watch = computed(() => props.monitor.watch)
const minutes = ref(1440)
const template = ref('')
const states: Record<string, string> = {
  OFF: '已停用',
  ARMED: '等待调度',
  RUNNING: '巡检中',
  PASS: '通过',
  ALERT: '质量告警',
  OVERDUE: '执行超期',
  BLOCKED: '权限或模型不可用',
}
const options = computed(() => props.data.runs.filter((r) => r.status === 'COMPLETE'))
const selected = computed(() => options.value.find((r) => r.id === template.value))
function save() {
  const stop = !!watch.value.template
  const notice = stop
    ? '停止后续调度？执行中的任务将保留。'
    : '保存后立即重跑，随后按间隔持续调用真实模型并计费。匹配的发布门禁也会使用新报告。确认启用？'
  if (confirm(notice))
    emit('change', {
      previous: watch.value.revision,
      template: stop ? null : template.value,
      minutes: stop ? watch.value.minutes : minutes.value,
    })
}
</script>
<template>
  <div class="tags">
    <b>持续巡检 · {{ states[watch.state] }}</b>
    <span>配置 #{{ watch.revision }} {{ watch.actor }}</span>
    <span>{{ monitor.judgeReady ? '语义裁判可用' : '未配置裁判' }}</span>
    <template v-if="watch.template">
      <span>每 {{ watch.minutes }} 分钟 · 下次 {{ time(watch.due!) }}</span>
      <button v-if="watch.last" class="link" @click="emit('inspect', watch.last)">查看最近报告</button>
      <button :disabled="busy" @click="save">停用巡检</button>
    </template>
  </div>
  <small
    >同一部署同时保留一个计划。沿用报告的题集、版本、单价和裁判开关，按当前知识库重跑。失败、过期或复核有争议会触发告警。</small
  >
  <form v-if="!watch.template" class="tags" @submit.prevent="save">
    <label
      >已完成报告
      <select required v-model="template">
        <option value="">请选择</option>
        <option v-for="r in options" :key="r.id" :value="r.id">
          {{ r.candidate }} · {{ datasetName(data.datasets.find((d) => d.id === r.dataset)) }} ·
          {{ time(r.created) }} · {{ r.id.slice(0, 8) }}
        </option>
      </select>
    </label>
    <label
      >间隔（分钟）<input type="number" min="15" max="10080" required v-model.number="minutes"
    /></label>
    <button class="primary" :disabled="busy || !selected">启用巡检</button>
  </form>
  <small v-if="selected && !watch.template"
    >每轮 {{ selected.total }} 次问答 ·
    {{ selected.summary?.candidate.semantic ? '含独立语义裁判' : '仅规则评分' }}</small
  >
  <h3>最近巡检记录</h3>
  <p v-if="!monitor.history.length">还没有巡检记录</p>
  <div v-for="e in monitor.history" :key="e.created + e.state" class="tags">
    <span>{{ time(e.created) }} · #{{ e.revision }}</span>
    <b>{{ states[e.state] }}</b>
    <button v-if="e.run" class="link" @click="emit('inspect', e.run)">
      {{ e.run.slice(0, 8) }} · 查看报告
    </button>
  </div>
</template>
<style scoped>
label,
select {
  max-width: 100%;
  min-width: 0;
}
</style>
