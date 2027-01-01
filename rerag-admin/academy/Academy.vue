<script setup lang="ts">
import { computed, ref, onMounted, watch } from 'vue'
import {
  Compass,
  Map,
  BookOpen,
  FlaskConical,
  CodeXml,
  MessagesSquare,
  Activity,
  ArrowUpRight,
  Menu,
  ArrowRight,
  ChevronRight,
  Headphones,
  Router,
  RadioTower,
  Check,
  Download,
  X,
  Search,
} from '@lucide/vue'
import { phases, pad } from './plan'
import {
  tab,
  library,
  status,
  done,
  next,
  init,
  error,
  refresh,
  weak,
  passed,
  showCase,
  exportProgress,
  scores,
  storageWarning,
  lastDay,
} from './model'
import Art from './Art.vue'
import Route from './Route.vue'
import Shelf from './Shelf.vue'
import Experiment from './Experiment.vue'
import Training from './Training.vue'
import Interview from './Interview.vue'
import { workshops } from './workshops'
import Workshop from './Workshop.vue'
import Field from './Field.vue'
import './workshops.css'
const nav = [
  { id: 'home', name: '学习门户', icon: Compass },
  ...workshops,
  { id: 'route', name: '60 天路线', icon: Map },
  { id: 'field', name: '实战工作台', icon: FlaskConical },
  { id: 'books', name: '课程资料', icon: BookOpen },
  { id: 'lab', name: '调试实验室', icon: FlaskConical },
  { id: 'code', name: '编码训练营', icon: CodeXml },
  { id: 'interview', name: '模拟面试', icon: MessagesSquare },
  { id: 'health', name: '启动与环境', icon: Activity },
]
const selected = computed(() => nav.find((n) => n.id === tab.value) || nav[0])
const tracks = [
  { name: '客服与营业厅', icon: Headphones, topic: '渠道报价 · 生效时间', ids: 'BNH', num: '01' },
  { name: '宽带装维', icon: Router, topic: '预约边界 · 权限隔离', ids: 'F', num: '02' },
  { name: '网络运维协同', icon: RadioTower, topic: '图谱查证 · 缺边拒答', ids: 'G', num: '13' },
]
const track = ref(0)
const legs = ['lexical', 'dense', 'fused', 'ranked'] as const
const candidateRows = computed(() => {
  const rank = showCase.value?.rank
  if (!rank) return []
  const ids = new Set(legs.flatMap((key) => rank[key]))
  return Array.from(ids, (id) => ({
    id,
    positions: legs.map((key) => rank[key].indexOf(id) + 1 || '—'),
    cited: showCase.value?.citations.some((c) => c.chunkId === id),
  }))
})
const menu = ref(false)
const dialog = ref<HTMLDialogElement>()
const checking = ref(false)
const health = ref('')
const count = computed(() => done.value.length)
const online = computed(() => status.value && !status.value.offline)
watch(showCase, (c) => (c ? dialog.value?.showModal() : dialog.value?.close()), { flush: 'post' })
watch(tab, () => (menu.value = false))
async function probe() {
  checking.value = true
  await refresh()
  try {
    const res = await fetch('/api/v1/knowledge-bases/course/documents', {
      headers: { 'X-Rerag-UI': 'course' },
      signal: AbortSignal.timeout(12000),
    })
    if (!res.ok) throw Error()
    health.value =
      '课程接口可用 · ' +
      (await res.json()).documents.length +
      ' 份文档 · ' +
      new Date().toLocaleTimeString()
  } catch {
    health.value = '探测失败，请核对网络、应用状态和限流情况。'
  } finally {
    checking.value = false
  }
}
onMounted(init)
</script>
<template>
  <button class="veil" v-if="menu" aria-label="关闭导航" @click="menu = false"></button>
  <aside :class="{ open: menu }">
    <a href="#home" class="logo"><img :src="'/mark.svg'" alt="" />ReRAG <small>学院</small></a>
    <div class="group">我的学习</div>
    <nav @click="menu = false">
      <a
        v-for="n in nav"
        :key="n.id"
        :href="'#' + n.id"
        :class="{ current: n === selected, divide: n.id === 'route' || n.id === 'health' }"
      >
        <component :is="n.icon" />{{ n.name }}<span v-if="n.id === 'route'">{{ count }}/60</span>
      </a>
    </nav>
    <footer v-if="online">
      <a href="/"><MessagesSquare />问答工作台<ArrowUpRight /></a
      ><a href="/admin/index.html"><Activity />管理平台<ArrowUpRight /></a>
    </footer>
  </aside>
  <div class="shell">
    <header>
      <button class="mobile icon" aria-label="打开导航" @click="menu = true"><Menu /></button
      ><span class="dim">学习中心</span><ChevronRight class="dim" /><strong>{{ selected.name }}</strong>
      <div class="grow" />
      <a href="#books/search" aria-label="搜索课程" class="searchKey"><Search /><span>搜索课程</span></a>
      <a href="#health" class="state"
        ><i :class="{ offline: !online }" />{{
          online ? (status?.local ? '本地单实例' : '小主机试点') : '离线学习'
        }}</a
      >
    </header>
    <main>
      <p class="warning" v-if="error || storageWarning">
        {{ error || '浏览器无法保存本地进度，请及时导出。' }}
      </p>
      <template v-if="library && status">
        <template v-if="selected.id === 'home'">
          <div class="hero">
            <Art />
            <div class="heroText">
              <div class="eyebrow">
                <span>DAY {{ pad(next.day) }}</span> {{ phases[next.phase] }} · 运营商 RAG 后端
              </div>
              <h1>{{ next.title }}</h1>
              <p>{{ next.idea }}</p>
              <div class="actions">
                <a class="primary" :href="'#route/' + next.day"
                  >{{ count ? '继续学习' : '开始第一课' }}<ArrowRight
                /></a>
                <a class="text" href="#route">查看学习路线<ChevronRight /></a>
              </div>
            </div>
          </div>
          <div class="heading"><h2>从零开始 · 企业专线实训</h2><a class="text" href="#books/story54">新手指南<ArrowRight /></a></div>
          <div class="paths">
            <a href="#books/story54"><Compass /><b>01　第一小时</b><small>读懂报价与拒答，运行第一段 Java。</small></a>
            <a v-for="(w,i) in workshops" :key="w.id" :href="'#'+w.id"><component :is="w.icon" />
              <b>0{{ i+2 }}　{{ w.name }}</b><small>{{ w.skill }}</small></a>
          </div>
          <div class="heading">
            <h2>后端与中间件 · 18 讲</h2>
            <a href="#books/stack" class="text">课程目录<ArrowRight /></a>
          </div>
          <div class="paths">
            <a href="#field"><FlaskConical /><b>实战工作台</b><small>从一条 Kafka 消息读懂后端数据流。</small></a>
            <a href="#books/stack01"><Compass /><b>01　后端全景</b><small>跟着一次报价，分清在线和后台任务。</small></a>
            <a href="#books/stack05"><CodeXml /><b>05　Redis</b><small>同一个问题，换个渠道能用原答案吗？</small></a>
            <a href="#books/stack08"><Map /><b>08　从 RocketMQ 到 Kafka</b><small>动手取消息、提交位点，模拟断电重读。</small></a>
            <a href="#books/stack17"><Compass /><b>17　排障实训</b><small>跟踪任务号，定位积压和重试。</small></a>
          </div>
          <div class="stats">
            <a href="#route"
              ><Map /><span
                >学习进度<strong>{{ count }} <small>/ 60 天</small></strong></span
              ><progress :value="count" max="60"
            /></a>
            <a href="#code"
              ><CodeXml /><span
                >编码通过<strong>{{ passed }} <small>/ {{ library!.exercises.length }} 题</small></strong></span
              ><progress :value="passed" :max="library!.exercises.length"
            /></a>
            <a href="#interview"
              ><MessagesSquare /><span
                >面试练习<strong>{{ Object.keys(scores).length }} <small>/ 150 题</small></strong></span
              ><small>{{ weak.length }} 待复习</small></a
            >
          </div>
          <div class="heading">
            <h2>从业务问题出发</h2>
            <a class="text" href="#books">全部课程<ArrowRight /></a>
          </div>
          <div class="tracks">
            <button v-for="(t, i) in tracks" :class="{ active: track === i }" @click="track = i">
              <component :is="t.icon" /><span
                ><b>{{ t.name }}</b
                ><small>{{ t.topic }}</small></span
              ><ChevronRight />
            </button>
          </div>
          <section>
            <div class="row">
              <div>
                <h3>业务案例簿</h3>
                <small>合成业务题 · 第 27 阶段真机存档</small>
              </div>
              <a class="text" :href="'#books/source' + tracks[track].num">跟读源码<ArrowRight /></a>
            </div>
            <div class="cases">
              <button
                v-for="c in library.cases.filter((c) => tracks[track].ids.includes(c.id[0]))"
                @click="showCase = c"
              >
                <code>{{ c.id }}</code
                ><span>{{ c.request.question }}</span
                ><ChevronRight />
              </button>
            </div>
          </section>
          <div class="row foot">
            <small>进度与笔记仅保存在当前浏览器</small
            ><button class="text" @click="exportProgress"><Download />导出学习记录</button>
          </div>
        </template>
        <Workshop v-else-if="workshops.some(w => w.id === tab)" />
        <Route v-else-if="tab === 'route'" />
        <Field v-else-if="tab === 'field'" />
        <Shelf v-else-if="tab === 'books'" />
        <div v-show="tab === 'lab'"><Experiment /></div>
        <Training v-if="tab === 'code'" />
        <Interview v-if="tab === 'interview'" />
        <template v-if="tab === 'health'">
          <h1>启动与环境</h1>
          <p>
            本地仅监听 127.0.0.1。{{
              online
                ? status.local
                  ? 'Java 在本机 18080 运行，通过局域网直连 192.168.1.8 的开发服务。'
                  : 'SSH 连接小主机的 18092 试点。'
                : '离线模式不连接小主机。'
            }}
          </p>
          <section>
            <div class="row">
              <h2>本机工具</h2>
              <button class="text" @click="refresh">刷新作业状态</button>
            </div>
            <p>
              Node {{ status.node }} ·
              {{ status.java ? '已找到 JDK 21' : '未找到 JDK 21，请设置 RERAG_JAVA_HOME 后重启' }} ·
              学习中心 18180
            </p>
            <p v-if="online">
              {{ status.local ? '本地 Java 18080' : 'SSH 转发 18080' }} · {{ status.count }} 份课程文档 ·
              {{ status.admin ? '管理端本地预览 18181' : '管理端使用 Java 内置页面' }}
            </p>
            <div v-if="online" class="actions">
              <button class="primary" :disabled="checking" @click="probe">
                {{ checking ? '探测中…' : '探测真实课程接口' }}</button
              >{{ health }}
            </div>
          </section>
          <section v-if="online">
            <h2>{{ status.local ? '启动时的开发服务连通性' : '启动时的容器快照' }}</h2>
            <p>
              {{ new Date(status.checked).toLocaleString() }} ·
              {{
                status.local
                  ? '可达表示服务已响应探测，业务权限以实际请求为准。'
                  : '运行中仅表示进程存活，健康表示容器自检通过。'
              }}
            </p>
            <div class="grid2">
              <div v-for="s in status.services" class="row item">
                {{ s.name }}<b :class="{ warn: s.state === '待检查' }">{{ s.state }}</b>
              </div>
            </div>
          </section>
          <section>
            <h2>第一次启动</h2>
            <p>
              双击仓库根目录的 start.cmd。首次构建需要 Node 22.13+ 和 npm。 本机模式需要 JDK
              21，历史试点模式需要 OpenSSH。管理平台需要单独登录。
            </p>
            <p>
              端口冲突时先在旧窗口按 Ctrl+C。断网可从 PowerShell 运行 .\start.cmd
              --offline，首次构建需已安装依赖。离线支持看课、编码、面试和案例回放。
            </p>
            <a class="text" :href="'#route/' + lastDay">回到上次课程<ArrowRight /></a>
          </section>
        </template>
      </template>
      <p v-else-if="!error">正在准备课程…</p>
    </main>
  </div>
  <dialog ref="dialog" @close="showCase = undefined">
    <template v-if="showCase">
      <div class="row">
        <b class="tag">业务回放 · {{ showCase.id }}</b
        ><button class="icon" aria-label="关闭案例" @click="showCase = undefined"><X /></button>
      </div>
      <h2>{{ showCase.request.question }}</h2>
      <p>角色 {{ showCase.actor }} · {{ showCase.request.asOf }}<br />{{ showCase.request.dimensions }}</p>
      <p>先猜一猜，哪些条件决定能不能回答？需要哪些来源？</p>
      <details>
        <summary>展开第 27 阶段真机结果</summary>
        <p>
          <Check /> HTTP {{ showCase.status }} · {{ showCase.ms }} ms ·
          {{ showCase.cached ? '缓存命中' : '未命中缓存' }}
        </p>
        <strong>{{ showCase.answer || showCase.reason || '无正文，检查原始记录' }}</strong>
        <blockquote v-for="c in showCase.citations">
          <b>{{ c.sourceAnchor }}</b
          ><br />{{ c.text }}
        </blockquote>
        <p>预期要点 · {{ showCase.refuse || showCase.terms?.join('、') || '检查是否应拒答或转交' }}</p>
      </details>
      <details v-if="showCase.rank">
        <summary>对照第 28 阶段独立排名 · {{ showCase.rank.ms }} ms</summary>
        <p>
          这是同题的另一次检索，按片段编号关联。星号表示同一片段也出现在第 27
          阶段答案中，不能据此推断两次请求内部顺序一致。
        </p>
        <div class="scroll">
          <table>
            <tr>
              <th>片段简写</th>
              <th>关键词</th>
              <th>向量</th>
              <th>融合</th>
              <th>精排</th>
            </tr>
            <tr v-for="row in candidateRows">
              <td :title="row.id">{{ row.id.slice(0, 14) }}… {{ row.cited ? '★' : '' }}</td>
              <td v-for="n in row.positions">{{ n }}</td>
            </tr>
          </table>
        </div>
      </details>
      <small
        >合成业务资料，非实时订单。原始记录见 evaluation/telecom/reports/telecom27-formal.jsonl。</small
      >
    </template>
  </dialog>
</template>
