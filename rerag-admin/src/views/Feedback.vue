<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import Grid from '../components/Grid.vue'
import Progress from '../components/Progress.vue'
import Modal from '../components/Modal.vue'
import { useTask, notify, improvementEnabled } from '../api'
import { time } from '../domain'
import type { Feedback } from '../model'
import {
  MessagesSquare,
  CircleDashed,
  BookOpenCheck,
  Boxes,
  GitCompareArrows,
  ListChecks,
} from '@lucide/vue'
import { reasons } from '../feedback'
import ReviewCase from '../components/ReviewCase.vue'
import Improvement from '../components/Improvement.vue'
const tab = ref<'inbox' | 'data' | 'deploy'>('inbox')
const inspecting = ref('')
const tabs = [
  { id: 'inbox', title: '反馈收件箱', icon: ListChecks },
  { id: 'data', title: '标注与数据集', icon: Boxes },
  { id: 'deploy', title: '评测与灰度', icon: GitCompareArrows },
] as const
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
function afterLabel() {
  inspecting.value = ''
  tab.value = 'inbox'
  refresh()
}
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
  <section class="panel feedback-header">
    <div class="feedback-total">
      <span><MessagesSquare /></span>
      <div>
        <small>近期反馈</small><strong>{{ rows.length }}</strong>
      </div>
    </div>
    <div class="feedback-total">
      <span><CircleDashed /></span>
      <div>
        <small>待处理</small><strong>{{ rows.filter((r) => !r.handler).length }}</strong>
      </div>
    </div>
    <div class="feedback-total">
      <span><BookOpenCheck /></span>
      <div>
        <small>允许复用</small><strong>{{ rows.filter((r) => r.reuse).length }}</strong>
      </div>
    </div>
    <div class="opinion">
      <small
        >有帮助 {{ rows.filter((r) => r.positive).length }} · 需改进
        {{ rows.filter((r) => !r.positive).length }}</small
      >
      <div>
        <i :style="{ width: (100 * rows.filter((r) => r.positive).length) / (rows.length || 1) + '%' }"></i>
      </div>
    </div>
  </section>
  <div v-if="improvementEnabled" class="tabs" aria-label="反馈处理视图">
    <button
      v-for="t of tabs"
      :key="t.id"
      :aria-pressed="t.id === tab"
      :class="{ chosen: t.id === tab }"
      @click="tab = t.id"
    >
      <component :is="t.icon" />{{ t.title }}
    </button>
  </div>
  <section class="panel" v-if="tab === 'inbox'">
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
          {{ row.question
          }}<small>{{ row.reason ? reasons[row.reason] + ' · ' : '' }}{{ row.note || '未填写意见' }}</small>
        </td>
        <td>
          <span class="badge" :class="row.positive ? 'DONE' : 'PENDING'">{{
            row.positive ? '有帮助' : '需改进'
          }}</span>
        </td>
        <td>{{ row.handler ? '已处理' : '待处理' }}<small v-if="row.reuse">允许复用</small></td>
        <td>{{ time(row.updated) }}</td>
        <td>
          <button v-if="improvementEnabled" class="link" @click="inspecting = row.id">复盘与标注</button>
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
  <Improvement v-else :mode="tab" @inspect="inspecting = $event" :key="tab" />
  <ReviewCase v-if="inspecting" :id="inspecting" @close="inspecting = ''" @saved="afterLabel" />
  <Modal v-if="entry" :busy="busy" title="反馈详情" @close="entry = undefined">
    <h3>{{ entry.question }}</h3>
    <small>轨迹编号 · {{ entry.id }}</small>
    <p class="prose">{{ entry.note || '未填写意见' }}</p>
    <p v-if="entry.suggestion" class="hint">建议答案 · {{ entry.suggestion }}</p>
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
<style scoped>
.feedback-header {
  display: grid;
  grid-template-columns: repeat(3, 1fr) 1.35fr;
  align-items: center;
  gap: 22px;
  background: linear-gradient(115deg, #fff 68%, #f5f8ff);
}
.feedback-total {
  display: flex;
  align-items: center;
  gap: 14px;
  border-right: 1px solid var(--line);
}
.feedback-total span {
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  background: #edf0ff;
  border-radius: 14px;
  color: var(--brand);
}
.feedback-total:nth-child(2) span {
  color: #bf6b26;
  background: #fff2e7;
}
.feedback-total:nth-child(3) span {
  color: #098d77;
  background: #def8f1;
}
.feedback-total strong {
  display: block;
  font-size: 24px;
  line-height: 1.2;
}
.opinion > div {
  height: 8px;
  background: #ffbd83;
  margin-top: 10px;
  border-radius: 10px;
  overflow: hidden;
}
.opinion i {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #3dc3b0, #23b097);
  border-right: 2px solid white;
}
@media (max-width: 790px) {
  .feedback-header {
    grid-template-columns: 1fr 1fr;
    gap: 16px 8px;
  }
  .feedback-total {
    border: 0;
    gap: 8px;
  }
  .feedback-total span {
    width: 32px;
    height: 32px;
  }
  .tabs button {
    font-size: 12px;
    padding: 7px;
  }
  .tabs svg {
    display: none;
  }
}
</style>
