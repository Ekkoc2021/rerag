<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import Grid from '../components/Grid.vue'
import Progress from '../components/Progress.vue'
import Modal from '../components/Modal.vue'
import { useTask, notify } from '../api'
import { time } from '../domain'
import type { Feedback } from '../model'
const { request, run, error, busy } = useTask()
const rows = ref<Feedback[]>([])
const filter = ref('all')
const entry = ref<Feedback>()
const resolution = ref('')
const filtered = computed(() =>
  rows.value.filter((row) => {
    switch (filter.value) {
      case 'open':
        return !row.handler
      case 'done':
        return !!row.handler
      case 'bad':
        return !row.positive
      default:
        return true
    }
  }),
)
async function load() {
  rows.value = await request<Feedback[]>('admin/feedback')
}
const refresh = () => run(load)
onMounted(refresh)
function resolve() {
  const item = entry.value
  if (!item) return
  run(async () => {
    await request('admin/feedback/' + item.id, {
      method: 'PUT',
      body: { updated: item.updated, resolution: resolution.value.trim() },
    })
    entry.value = undefined
    notify('处理记录已保存')
    await load()
  })
}
</script>
<template>
  <section class="panel">
    <h2>回答反馈</h2>
    <small>仅显示原问答涉及的空间均已授权的反馈，待处理优先，最多 100 条。</small>
    <Progress v-bind="{ busy, error }" @retry="refresh" />
    <Grid
      :rows="filtered"
      :busy="busy"
      :columns="['问题与意见', '评价', '状态', '更新时间', '操作']"
      :row-id="(r) => r.id"
      :search="(r) => r.id + r.question + r.note"
      hint="搜索问题、意见或轨迹编号"
    >
      <template #tools
        ><select v-model="filter" aria-label="筛选反馈">
          <option value="all">全部反馈</option>
          <option value="open">待处理</option>
          <option value="done">已处理</option>
          <option value="bad">需改进</option>
        </select></template
      >
      <template #default="{ row }"
        ><td class="wide-cell">
          {{ row.question }}<small>{{ row.note || '未填写意见' }}</small>
        </td>
        <td>
          <span class="badge" :class="row.positive ? 'DONE' : 'PENDING'">{{
            row.positive ? '有帮助' : '需改进'
          }}</span>
        </td>
        <td>{{ row.handler ? '已处理' : '待处理' }}</td>
        <td>{{ time(row.updated) }}</td>
        <td>
          <button
            class="link"
            @click="
              () => {
                entry = row
                resolution = ''
                error = ''
              }
            "
          >
            {{ row.handler ? '查看详情' : '处理反馈' }}
          </button>
        </td></template
      >
    </Grid>
  </section>
  <Modal v-if="entry" :busy="busy" title="反馈详情" @close="entry = undefined">
    <h3>{{ entry.question }}</h3>
    <small>轨迹编号 · {{ entry.id }}</small>
    <p class="prose">{{ entry.note || '未填写意见' }}</p>
    <template v-if="entry.handler"
      ><p>处理人 {{ entry.handler }} · {{ time(entry.handled) }}</p>
      <pre>{{ entry.resolution }}</pre>
    </template>
    <form v-else @submit.prevent="resolve">
      <label
        >处理说明<textarea
          v-model="resolution"
          rows="5"
          maxlength="600"
          required
          placeholder="记录原因、核查结果和下一步措施"
        ></textarea>
      </label>
      <small>若用户修改原反馈，状态会重新变为待处理。</small>
      <p class="danger" v-if="error">{{ error }}</p>
      <footer><button class="primary" :disabled="!resolution.trim() || busy">标记已处理</button></footer>
    </form>
  </Modal>
</template>
