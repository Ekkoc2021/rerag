<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import {
  MessagesSquare,
  Clock3,
  ServerCrash,
  Files,
  ArrowUpRight,
  BookOpen,
  Database,
  Layers,
  Activity,
  ChevronRight,
  Lightbulb,
  ShieldCheck,
} from '@lucide/vue'
import { user, useTask } from '../api'
import { number, pages, permissions, spaceName, time, visiblePages } from '../domain'
import type { Activity as Bucket, Platform, Job, Doc, Submission, Feedback, Log } from '../model'
import Progress from '../components/Progress.vue'
import Status from '../components/Status.vue'
import SpaceBreakdown from '../components/SpaceBreakdown.vue'
import Traffic from '../components/Traffic.vue'
const session = user.value!
const allowed = visiblePages(session)
const { busy, error, request, run } = useTask()
const platform = ref<Platform>()
const activity = ref<Bucket[]>([])
const jobs = ref<Job[]>([])
const submissions = ref<Submission[]>([])
const feedback = ref<Feedback[]>([])
const audit = ref<Log[]>([])
const docs = ref<{ id: string; count: number; chunks: number }[]>([])
const total = computed(() => docs.value.reduce((n, s) => n + s.count, 0))
const shortcuts = allowed.filter((p) => !['overview', 'profile'].includes(p))
const latest = computed(() => [...docs.value].sort((a, b) => b.count - a.count || a.id.localeCompare(b.id)))
const allChunks = computed(() => docs.value.reduce((n, s) => n + s.chunks, 0))
const failures = ref<string[]>([])
function load() {
  run(async () => {
    failures.value = []
    docs.value = []
    const tasks: Promise<void>[] = []
    function read<T>(label: string, url: string, save: (data: T) => void) {
      tasks.push(
        request<T>(url)
          .then(save)
          .catch(() => {
            failures.value.push(label)
          }),
      )
    }
    if (allowed.includes('operations')) {
      read<Platform>('运行监控', 'platform/status', (r) => (platform.value = r))
      read<Bucket[]>('问答趋势', 'admin/activity', (r) => (activity.value = r))
    }
    if (allowed.includes('documents')) {
      for (const space of session.access.spaces) {
        read<{ documents: Doc[] }>(spaceName(space), 'knowledge-bases/' + space + '/documents', (r) => {
          docs.value.push({
            id: space,
            count: r.documents.length,
            chunks: r.documents.reduce((n, d) => n + d.chunkCount, 0),
          })
        })
        // Keep within the deployment's request capacity when the directory has many spaces.
        if (tasks.length === 3) await Promise.all(tasks.splice(0))
      }
    }
    if (allowed.includes('jobs')) read<Job[]>('入库任务', 'platform/jobs', (r) => (jobs.value = r))
    if (allowed.includes('reviews') || allowed.includes('submissions'))
      read<Submission[]>(
        '稿件',
        allowed.includes('reviews') ? 'lab/submissions' : 'admin/submissions',
        (r) => (submissions.value = r),
      )
    if (allowed.includes('feedback'))
      read<Feedback[]>('反馈', 'admin/feedback', (r) => (feedback.value = r))
    if (session.access.permissions.includes('AUDIT'))
      read<Log[]>('请求审计', 'lab/audit', (r) => (audit.value = r))
    await Promise.all(tasks)
  })
}
onMounted(load)
const cards = computed(() => {
  const p = platform.value
  const stats = p
    ? [
        { name: '问答请求', value: number(p.traffic.requests), sub: '近 24 小时', icon: MessagesSquare },
        {
          name: 'P95 响应时间',
          value: p.traffic.requests ? number(p.traffic.p95) : '—',
          sub: '近 24 小时 · ms',
          icon: Clock3,
        },
        { name: '服务错误', value: number(p.traffic.errors), sub: '近 24 小时 · 5xx', icon: ServerCrash },
      ]
    : []
  if (allowed.includes('documents')) {
    stats.push({
      name: '知识文档',
      value: docs.value.length === session.access.spaces.length ? number(total.value) : '—',
      sub: docs.value.length + ' 个可见空间',
      icon: Files,
    })
    if (!p)
      stats.push({
        name: '知识片段',
        value: docs.value.length === session.access.spaces.length ? number(allChunks.value) : '—',
        sub: '文档最新版本',
        icon: Layers,
      })
  }
  if (!p)
    stats.push({
      name: '当前角色',
      value: String(session.access.roles.length),
      sub: '含部门继承',
      icon: ShieldCheck,
    })
  return stats
})
</script>
<template>
  <Progress v-if="!busy" v-bind="{ busy, error }" @retry="load" />
  <div v-if="failures.length" class="warning">以下数据未能读取，请刷新重试 · {{ failures.join('、') }}</div>
  <div class="loading-grid" v-if="busy" role="status" aria-label="加载概览">
    <article v-for="n in 4" :key="n" class="skeleton"></article>
  </div>
  <template v-else>
    <div class="metrics">
      <article v-for="item in cards" :key="item.name">
        <i><component :is="item.icon" /></i>
        <div>
          <span>{{ item.name }}</span>
          <strong>{{ item.value }}</strong>
          <small>{{ item.sub }}</small>
        </div>
      </article>
    </div>
    <div class="dashboard overview-charts">
      <section v-if="platform" class="panel trend-panel">
        <div class="panel-title">
          <h2>问答趋势</h2>
          <small>近 24 小时 · 按小时统计</small>
        </div>
        <Traffic v-if="activity.length" :buckets="activity" />
        <div class="empty" v-else>暂无趋势数据</div>
      </section>
      <section v-if="!platform" class="panel">
        <h2>常用功能</h2>
        <div class="shortcut-list">
          <a v-for="p in shortcuts" :key="p" :href="'#' + p">{{ pages[p] }}<ArrowUpRight /></a>
          <a href="#profile">我的权限<ArrowUpRight /></a>
        </div>
        <div class="hint">
          <Lightbulb />当前账号 · {{ session.actor }}
          <div class="tags">
            <span v-for="id in session.access.permissions" :key="id" class="chip">{{
              permissions[id]
            }}</span>
          </div>
        </div>
      </section>
      <SpaceBreakdown v-if="allowed.includes('documents')" :spaces="latest" />
      <section v-else class="panel">
        <h2>账号信息</h2>
        <p>{{ session.tenant }} · {{ session.actor }}</p>
        <p class="hint">
          已授予
          {{ session.access.permissions.map((r) => permissions[r]).join('、') || '暂未配置业务权限' }}
        </p>
        <a class="link" href="#profile">查看范围<ChevronRight /></a>
      </section>
    </div>
    <div class="dashboard" v-if="allowed.includes('jobs') || allowed.includes('feedback') || platform">
      <section v-if="allowed.includes('jobs')" class="panel">
        <div class="panel-title">
          <h2>最近入库</h2>
          <a href="#jobs" class="link">全部任务<ChevronRight /></a>
        </div>
        <div v-for="job in jobs.slice(0, 5)" :key="job.id" class="list-line job-row">
          <strong :title="job.doc"><BookOpen />{{ job.doc }}</strong
          ><small>{{ spaceName(job.space) }} · {{ time(job.updated) }}</small
          ><Status :value="job.state" />
        </div>
        <p v-if="!jobs.length" class="hint">暂无任务</p>
      </section>
      <section class="panel attention">
        <h2>待关注</h2>
        <a v-if="platform" class="list-line" href="#operations"
          ><span><Activity />活动告警</span><b>{{ platform.alerts.length }} <ChevronRight /></b
        ></a>
        <a v-if="platform" class="list-line" href="#operations"
          ><span><Database />向量版本</span
          ><b>{{ platform.vectors[0]?.epoch === platform.epoch ? '已同步' : '待同步' }} <ChevronRight /></b
        ></a>
        <a v-if="allowed.includes('feedback')" class="list-line" href="#feedback"
          ><span><MessagesSquare />待处理反馈</span
          ><b>{{ feedback.filter((f) => !f.handler).length }} <ChevronRight /></b
        ></a>
        <p v-if="allowed.includes('feedback')" class="hint">反馈取可见范围内的前 100 条</p>
      </section>
    </div>
    <section v-if="submissions.length" class="panel">
      <h2>最近稿件</h2>
      <div v-for="s in submissions.slice(0, 5)" :key="s.id" class="list-line">
        <b>{{ s.doc }}</b
        ><small>{{ s.author }} · {{ time(s.updated) }}</small
        ><Status :value="s.state" />
      </div>
    </section>
    <section v-if="audit.length" class="panel">
      <h2>最近请求</h2>
      <div v-for="log in audit.slice(0, 5)" :key="log.id" class="list-line">
        <b>{{ log.actor }}</b
        ><span>{{ log.operation }}</span
        ><small>{{ log.status }} · {{ time(log.created) }}</small>
      </div>
    </section>
  </template>
</template>
