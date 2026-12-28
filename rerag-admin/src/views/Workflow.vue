<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { Plus, RotateCcw, RefreshCw } from '@lucide/vue'
import { user, useTask, notify } from '../api'
import { time, spaceName, states } from '../domain'
import type { Submission, Job } from '../model'
import Grid from '../components/Grid.vue'
import Modal from '../components/Modal.vue'
import Upload from '../components/Upload.vue'
import Status from '../components/Status.vue'
import Progress from '../components/Progress.vue'
const { page } = defineProps<{ page: 'jobs' | 'reviews' | 'submissions' }>()
const session = user.value!
const queue = page === 'jobs'
const review = page === 'reviews'
const url = queue ? 'platform/jobs' : review ? 'lab/submissions' : 'admin/submissions'
const { busy, error, request, run } = useTask()
const upload = ref<'direct' | 'job' | 'submit'>()
const selected = ref<Submission>()
const proposed = ref('')
const previous = ref('')
const rows = ref<(Job | Submission)[]>([])
const filter = ref('')
const labels = queue
  ? ['QUEUED', 'RUNNING', 'DONE', 'FAILED']
  : ['PENDING', 'PUBLISHING', 'PUBLISHED', 'REJECTED', 'FAILED']
const filtered = computed(() => rows.value.filter((r) => !filter.value || filter.value === r.state))
const columns = queue
  ? ['文档', '知识空间', '分块方式', '状态', '尝试 / 片段', '更新时间', '操作']
  : ['稿件', '投稿人', '状态', '更新时间', '操作']
async function load() {
  rows.value = await request<(Job | Submission)[]>(url)
}
const refresh = () => run(load)
let timer: number
onMounted(() => {
  refresh()
  if (queue)
    timer = window.setInterval(() => {
      if (
        !document.hidden &&
        !upload.value &&
        !error.value &&
        rows.value.some((r) => ['QUEUED', 'RUNNING'].includes(r.state))
      )
        refresh()
    }, 5000)
})
onUnmounted(() => clearInterval(timer))
function retry(job: Job) {
  run(async () => {
    await request('platform/jobs/' + job.id + '/retry', { body: {} })
    notify('任务已重新入队')
    await load()
  })
}
function inspect(row: Submission) {
  if (!review) {
    selected.value = row
    return
  }
  run(async () => {
    const data = await request<{ proposed: string; previous?: string }>('lab/submissions/' + row.id)
    proposed.value = JSON.parse(data.proposed).content
    previous.value = data.previous ? JSON.parse(data.previous).content : ''
    selected.value = row
  })
}
function decide(action: 'approve' | 'reject') {
  const item = selected.value
  if (!item || !confirm(action === 'approve' ? '确认发布到沙箱？' : '确认驳回这份稿件？')) return
  run(async () => {
    await request('lab/submissions/' + item.id + '/' + action, { body: {} })
    selected.value = undefined
    notify(action === 'approve' ? '已发布到沙箱' : '已驳回')
    await load()
  })
}
</script>
<template>
  <section class="panel">
    <div class="panel-title">
      <div>
        <h2>{{ queue ? '文档入库' : review ? '沙箱审批' : '投稿进度' }}</h2>
        <small>{{
          queue
            ? '最近 100 条任务，队列有活动时每 5 秒更新'
            : review
              ? '最近 50 条稿件，投稿人不能审批自己的稿件'
              : '最近 100 条本人提交的沙箱稿件'
        }}</small>
      </div>
      <button
        v-if="queue && session.access.publicationSpaces.length"
        :disabled="busy"
        @click="upload = 'direct'"
      >
        直接发布
      </button>
      <button
        v-if="!review"
        class="primary"
        :disabled="busy || (queue && !session.access.publicationSpaces.length)"
        @click="upload = queue ? 'job' : 'submit'"
      >
        <Plus />{{ queue ? '新建入库任务' : '新建投稿' }}
      </button>
    </div>
    <Progress v-bind="{ busy, error }" @retry="refresh" />
    <Grid
      :rows="filtered"
      :busy="busy"
      :columns="columns"
      :row-id="(r) => r.id"
      :search="(r) => [r.doc, r.id, 'author' in r ? r.author : r.space].join(' ')"
      hint="搜索文档编号或记录 ID"
    >
      <template #tools
        ><select v-model="filter" aria-label="筛选状态">
          <option value="">全部状态</option>
          <option v-for="s in labels" :key="s" :value="s">{{ states[s] }}</option>
        </select>
        <button :disabled="busy" @click="refresh"><RefreshCw />更新列表</button></template
      >
      <template #default="{ row }">
        <td>
          <b>{{ row.doc }}</b> · v{{ row.version
          }}<small v-if="'error' in row && row.error" class="danger">{{ row.error }}</small>
        </td>
        <template v-if="'strategy' in row">
          <td>{{ spaceName(row.space) }}</td>
          <td>{{ row.strategy }}</td>
          <td><Status :value="row.state" /></td>
          <td>{{ row.attempts }} / {{ row.chunks ?? '—' }}</td>
          <td>{{ time(row.updated) }}</td>
          <td>
            <button v-if="row.state === 'FAILED'" class="link" :disabled="busy" @click="retry(row)">
              <RotateCcw />重试</button
            ><span v-else>—</span>
          </td></template
        >
        <template v-else
          ><td>{{ row.author }}</td>
          <td><Status :value="row.state" /></td>
          <td>{{ time(row.updated) }}</td>
          <td>
            <button class="link" :disabled="busy" @click="inspect(row)">
              {{ review ? '核对稿件' : '查看进度' }}
            </button>
          </td></template
        >
      </template></Grid
    >
  </section>
  <Upload
    v-if="upload"
    :mode="upload"
    @close="upload = undefined"
    @saved="
      () => {
        upload = undefined
        filter = ''
        refresh()
      }
    "
  />
  <Modal v-if="selected" title="稿件详情" :busy="busy" :wide="review" @close="selected = undefined">
    <h3>{{ selected.doc }} · v{{ selected.version }} <Status :value="selected.state" /></h3>
    <p>
      投稿人 {{ selected.author }} · {{ time(selected.updated) }}
      <span v-if="selected.reviewer"> · 审批人 {{ selected.reviewer }}</span>
    </p>
    <div v-if="review" class="fields">
      <div>
        <h4>上一发布版本</h4>
        <pre>{{ previous || '没有历史发布稿' }}</pre>
      </div>
      <div>
        <h4>本次提交</h4>
        <pre>{{ proposed }}</pre>
      </div>
    </div>
    <template v-else
      ><h4>正文预览 · 前 300 字</h4>
      <pre>{{ selected.preview }}</pre>
    </template>
    <p v-if="error" class="danger">{{ error }}</p>
    <template v-if="review && ['PENDING', 'FAILED'].includes(selected.state)">
      <p v-if="selected.author === session.actor">本人稿件，请交由其他审批人处理。</p>
      <footer v-else>
        <button class="danger" :disabled="busy" @click="decide('reject')">驳回</button
        ><button class="primary" :disabled="busy" @click="decide('approve')">审批通过并发布</button>
      </footer></template
    >
  </Modal>
</template>
