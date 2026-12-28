<script setup lang="ts">
import { ref, onMounted } from 'vue'
import Grid from '../components/Grid.vue'
import Modal from '../components/Modal.vue'
import Progress from '../components/Progress.vue'
import { notify, useTask } from '../api'
import { time } from '../domain'
import type { Thread, Run } from '../model'
const { request, busy, error, run } = useTask()
const threads = ref<Thread[]>([])
const runs = ref<Run[]>([])
const experiment = ref<Run>()
const tab = ref('threads')
async function load() {
  const [a, b] = await Promise.all([request<Thread[]>('admin/conversations'), request<Run[]>('lab/runs')])
  threads.value = a
  runs.value = b
}
const refresh = () => run(load)
onMounted(refresh)
function archive(row: Thread) {
  if (!confirm('归档后将无法继续访问这段会话，确定归档？')) return
  run(async () => {
    await request('conversations/' + row.id, { method: 'DELETE' })
    notify('会话已归档')
    await load()
  })
}
</script>
<template>
  <section class="panel">
    <div class="tabs">
      <button :class="{ chosen: tab === 'threads' }" @click="tab = 'threads'">我的会话 · 最近 100 条</button
      ><button :class="{ chosen: tab === 'runs' }" @click="tab = 'runs'">策略实验 · 最近 50 条</button>
    </div>
    <Progress v-bind="{ busy, error }" @retry="refresh" />
    <Grid
      v-if="tab === 'threads'"
      :rows="threads"
      :columns="['会话', '消息数', '最后更新', '操作']"
      :row-id="(r) => r.id"
      :search="(r) => (r.title || '') + r.id"
      :busy="busy"
    >
      <template #default="{ row }"
        ><td>
          {{ row.title || '未命名会话' }}<small>{{ row.id }}</small>
        </td>
        <td>{{ row.messages }}</td>
        <td>{{ time(row.updated) }}</td>
        <td>
          <a class="link" :href="'#studio?thread=' + row.id">继续会话</a
          ><button class="link danger" @click="archive(row)">归档</button>
        </td></template
      ></Grid
    >
    <Grid
      v-else
      :rows="runs"
      :columns="['实验类型', '耗时', '创建时间', '操作']"
      :row-id="(r) => r.id"
      :search="(r) => r.id + r.mode"
      :busy="busy"
    >
      <template #default="{ row }"
        ><td>
          {{ row.mode }}<small>{{ row.id }}</small>
        </td>
        <td>{{ row.elapsed_ms }} ms</td>
        <td>{{ time(row.created) }}</td>
        <td><button class="link" @click="experiment = row">查看摘要</button></td></template
      ></Grid
    >
  </section>
  <Modal v-if="experiment" title="实验摘要" @close="experiment = undefined"
    ><h3>{{ experiment.mode }}</h3>
    <pre>{{ JSON.stringify(JSON.parse(experiment.summary), null, 2) }}</pre>
  </Modal>
</template>
