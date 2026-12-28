<script setup lang="ts">
import { computed, ref, onMounted } from 'vue'
import { Download } from '@lucide/vue'
import { user, useTask } from '../api'
import type { Log, Event } from '../model'
import { time, csvCell } from '../domain'
import Progress from '../components/Progress.vue'
import Grid from '../components/Grid.vue'
const { busy, error, request, run } = useTask()
const events = ref<Event[]>([])
const logs = ref<Log[]>([])
const showRequests = user.value!.access.permissions.includes('AUDIT')
const requests = ref(showRequests)
const filter = ref('')
const category = ref('')
const columns = computed(() =>
  requests.value
    ? ['时间', '账号', '操作', '状态码', '耗时 (ms)']
    : ['时间', '账号', '变更', '目标', '版本'],
)
const rows = computed(() => {
  const records = requests.value
    ? logs.value
        .filter((r) => !category.value || String(r.status).startsWith(category.value))
        .map((r) => [time(r.created), r.actor, r.operation, String(r.status), String(r.ms)])
    : events.value.map((r) => [time(r.created), r.actor, r.operation, r.target, String(r.revision)])
  return records.filter((row) => row.join(' ').toLowerCase().includes(filter.value.trim().toLowerCase()))
})
function refresh() {
  run(async () => {
    events.value = await request<Event[]>('iam/events')
    if (showRequests) logs.value = await request<Log[]>('lab/audit')
  })
}
onMounted(refresh)
function download() {
  const csv = [columns.value, ...rows.value].map((row) => row.map(csvCell).join(',')).join('\r\n')
  const url = URL.createObjectURL(new Blob(['\ufeff' + csv], { type: 'text/csv;charset=utf-8' }))
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = 'rerag-' + (requests.value ? 'requests' : 'directory') + '-' + Date.now() + '.csv'
  anchor.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
</script>
<template>
  <section class="panel">
    <div class="panel-title">
      <div class="tabs">
        <button
          v-if="showRequests"
          :class="{ chosen: requests }"
          @click="
            () => {
              requests = true
              filter = ''
            }
          "
        >
          请求审计
        </button>
        <button
          :class="{ chosen: !requests }"
          @click="
            () => {
              requests = false
              filter = ''
            }
          "
        >
          目录变更
        </button>
      </div>
      <button @click="download" :disabled="!rows.length || busy"><Download />导出筛选结果</button>
    </div>
    <small>各取最近 100 条。导出包含当前筛选结果的所有页，请按内部数据管理要求保存。</small>
    <Progress v-bind="{ busy, error }" @retry="refresh" />
    <Grid
      :key="String(requests)"
      :columns="columns"
      :rows="rows"
      :busy="busy"
      :row-id="(r) => rows.indexOf(r)"
    >
      <template #tools
        ><input
          v-model="filter"
          class="audit-search"
          aria-label="搜索日志"
          placeholder="搜索账号、操作或目标"
          type="search"
        />
        <select v-if="requests" v-model="category" aria-label="请求状态">
          <option value="">全部状态</option>
          <option value="2">2xx 成功</option>
          <option value="4">4xx 请求错误</option>
          <option value="5">5xx 服务异常</option>
        </select></template
      >
      <template #default="{ row }"
        ><td v-for="(cell, index) in row" :key="index">
          <span
            v-if="requests && index === 3"
            class="badge"
            :class="cell.startsWith('2') ? 'DONE' : 'FAILED'"
            >{{ cell }}</span
          ><template v-else>{{ cell }}</template>
        </td></template
      >
    </Grid>
  </section>
</template>
