<script setup lang="ts">
import { computed, ref, onMounted, onUnmounted, defineAsyncComponent, watch, type Component } from 'vue'
import {
  LayoutDashboard,
  Waypoints,
  Files,
  Layers,
  Send,
  ClipboardCheck,
  MessagesSquare,
  History,
  MessageSquareText,
  Bot,
  ChartNoAxesCombined,
  Users,
  Network,
  ShieldCheck,
  Activity,
  ScrollText,
  UserRound,
  LogOut,
  Menu,
  PanelLeftClose,
  PanelLeftOpen,
  CornerDownLeft,
  Search,
  RefreshCw,
  ChevronRight,
  ArrowUpRight,
  X,
  TriangleAlert,
  Check,
  Building2,
  CalendarDays,
} from '@lucide/vue'
import { pages, visiblePages, type Page } from './domain'
import { telecomEnabled, user, notice, signOut, checking, restore, offline, verifySession } from './api'
import Login from './views/Login.vue'
import Overview from './views/Overview.vue'
import Modal from './components/Modal.vue'
const Graph = defineAsyncComponent(() => import('./views/Graph.vue'))
const Telecom = defineAsyncComponent(() => import('./views/Telecom.vue'))
const Meeting = defineAsyncComponent(() => import('./views/Meeting.vue'))
const Documents = defineAsyncComponent(() => import('./views/Documents.vue'))
const Workflow = defineAsyncComponent(() => import('./views/Workflow.vue'))
const Studio = defineAsyncComponent(() => import('./views/Studio.vue'))
const Threads = defineAsyncComponent(() => import('./views/History.vue'))
const Quality = defineAsyncComponent(() => import('./views/Quality.vue'))
const Governance = defineAsyncComponent(() => import('./views/Governance.vue'))
const Feedback = defineAsyncComponent(() => import('./views/Feedback.vue'))
const Directory = defineAsyncComponent(() => import('./views/Directory.vue'))
const Operations = defineAsyncComponent(() => import('./views/Operations.vue'))
const Audit = defineAsyncComponent(() => import('./views/Audit.vue'))
const Profile = defineAsyncComponent(() => import('./views/Profile.vue'))

const icons: Record<Page, Component> = {
  overview: LayoutDashboard,
  documents: Files,
  graph: Waypoints,
  meeting: CalendarDays,
  telecom: Network,
  jobs: Layers,
  submissions: Send,
  reviews: ClipboardCheck,
  studio: MessagesSquare,
  history: History,
  feedback: MessageSquareText,
  governance: Bot,
  quality: ChartNoAxesCombined,
  users: Users,
  departments: Network,
  roles: ShieldCheck,
  operations: Activity,
  audit: ScrollText,
  profile: UserRound,
}
const groups: { title: string; items: Page[] }[] = [
  { title: '', items: ['overview'] },
  { title: '知识管理', items: ['documents', 'graph', 'jobs', 'submissions', 'reviews'] },
  {
    title: '问答运营',
    items: ['meeting', 'telecom', 'studio', 'history', 'feedback', 'governance', 'quality'],
  },
  { title: '组织管理', items: ['users', 'departments', 'roles'] },
  { title: '平台治理', items: ['operations', 'audit'] },
]
const allowed = computed(() =>
  user.value ? visiblePages(user.value).filter((k) => k !== 'telecom' || telecomEnabled.value) : [],
)
const nav = computed(() =>
  groups
    .map((g) => ({ ...g, items: g.items.filter((k) => allowed.value.includes(k)) }))
    .filter((g) => g.items.length),
)
const route = ref(location.hash)
const page = computed<Page>(() => {
  const key = route.value.slice(1).split('?')[0] as Page
  return allowed.value.includes(key) ? key : 'overview'
})
const sidebar = ref(false)
const compact = ref(false)
const refreshing = ref(false)
const selected = ref(0)
const searching = ref(false)
const query = ref('')
const refreshKey = ref(0)
const results = computed(() =>
  allowed.value.filter(
    (k) => pages[k].includes(query.value.trim()) || k.includes(query.value.trim().toLowerCase()),
  ),
)
watch(query, () => (selected.value = 0))
function stepResult(change: number) {
  const count = results.value.length
  if (!count) return
  selected.value = (selected.value + change + count) % count
  document.getElementById('jump-' + results.value[selected.value])?.scrollIntoView({ block: 'nearest' })
}
function openSearch() {
  sidebar.value = false
  selected.value = 0
  query.value = ''
  searching.value = true
}
function firstResult() {
  if (results.value[selected.value]) {
    location.hash = results.value[selected.value]
    searching.value = false
  }
}
function navigate() {
  route.value = location.hash
  sidebar.value = false
  searching.value = false
  window.scrollTo(0, 0)
  if (user.value) void verifySession()
}
async function refresh() {
  if (refreshing.value) return
  refreshing.value = true
  try {
    await verifySession()
    if (user.value && !offline.value) refreshKey.value++
  } finally {
    refreshing.value = false
  }
}
function keys(event: KeyboardEvent) {
  if (
    (event.metaKey || event.ctrlKey) &&
    event.key.toLowerCase() === 'k' &&
    user.value &&
    !document.querySelector('dialog[open]')
  ) {
    event.preventDefault()
    openSearch()
  }
  if (event.key === 'Escape') sidebar.value = false
}
function verify() {
  if (!document.hidden) void verifySession()
}
function restorePage(event: PageTransitionEvent) {
  if (event.persisted) location.reload()
}
let timer: number
onMounted(() => {
  void restore()
  window.addEventListener('hashchange', navigate)
  document.addEventListener('keydown', keys)
  document.addEventListener('visibilitychange', verify)
  window.addEventListener('pageshow', restorePage)
  timer = window.setInterval(verify, 30000)
})
onUnmounted(() => {
  window.clearInterval(timer)
  window.removeEventListener('hashchange', navigate)
  window.removeEventListener('pageshow', restorePage)
  document.removeEventListener('keydown', keys)
  document.removeEventListener('visibilitychange', verify)
})
watch(user, (current, previous) => {
  if (!current) {
    sidebar.value = false
    searching.value = false
    route.value = ''
    offline.value = false
  } else if (!previous) route.value = location.hash
})
watch(
  [page, user],
  () => (document.title = (user.value ? pages[page.value] : '登录') + ' · ReRAG 管理平台'),
  { immediate: true },
)
</script>
<template>
  <div v-if="checking" class="session-wait" role="status">正在确认登录状态…</div>
  <Login v-else-if="!user" />
  <div v-else class="shell" :class="{ expanded: sidebar, compact }">
    <button v-if="sidebar" aria-label="关闭导航" class="shade" @click="sidebar = false"></button>
    <aside id="primary-menu" aria-label="平台导航">
      <a href="#overview" class="brand"
        ><img :src="'../mark.svg'" width="32" alt="" /><b>ReRAG</b> <span>管理平台</span></a
      >
      <nav @click="sidebar = false">
        <div v-for="group in nav" :key="group.title">
          <h5 v-if="group.title">{{ group.title }}</h5>
          <a
            v-for="item in group.items"
            :key="item"
            :href="'#' + item"
            :title="pages[item]"
            :aria-current="item === page ? 'page' : undefined"
            ><component :is="icons[item]" /><span>{{ pages[item] }}</span></a
          >
        </div>
      </nav>
      <a class="return" title="问答工作台" href="../"
        ><MessagesSquare /><span>问答工作台</span><ArrowUpRight
      /></a>
      <div class="account">
        <a href="#profile" @click="sidebar = false" title="我的权限"
          ><span class="avatar">{{ user.actor[0].toUpperCase() }}</span>
          <div>
            <b>{{ user.actor }}</b
            ><small>{{ user.administrator ? '目录管理员' : '我的权限' }}</small>
          </div></a
        >
        <button class="icon" title="退出登录" aria-label="退出登录" @click="signOut()"><LogOut /></button>
      </div>
    </aside>
    <main>
      <header class="topbar">
        <button
          class="icon desktop"
          :aria-label="compact ? '展开侧栏' : '收起侧栏'"
          aria-controls="primary-menu"
          :aria-expanded="!compact"
          @click="compact = !compact"
        >
          <PanelLeftOpen v-if="compact" /><PanelLeftClose v-else />
        </button>
        <button
          class="icon mobile"
          aria-label="展开导航"
          aria-controls="primary-menu"
          :aria-expanded="sidebar"
          @click="sidebar = true"
        >
          <Menu />
        </button>
        <div class="crumb">
          <Building2 />{{ user.tenant }} <ChevronRight /><strong>{{ pages[page] }}</strong>
        </div>
        <button class="quick" aria-label="查找功能" @click="openSearch">
          <Search /><span>查找功能</span><kbd>Ctrl K</kbd>
        </button>
        <button class="icon" aria-label="刷新页面数据" title="刷新页面数据" @click="refresh">
          <RefreshCw :class="{ spin: refreshing }" />
        </button>
        <a class="avatar mobile" href="#profile">{{ user.actor[0].toUpperCase() }}</a>
      </header>
      <div class="content">
        <div class="page-title">
          <h1>{{ pages[page] }}</h1>
          <div class="page-actions" v-if="page === 'overview'">
            <a v-if="allowed.includes('documents')" href="#documents"><Files />知识文档</a>
            <a v-if="allowed.includes('studio')" class="launch" href="#studio"
              ><MessagesSquare />发起问答</a
            >
          </div>
        </div>
        <div class="warning" role="alert" v-if="offline">暂时无法验证身份，请检查连接后刷新。</div>
        <div class="view" :key="route + '-' + refreshKey">
          <Overview v-if="page === 'overview'" />
          <Documents v-else-if="page === 'documents'" />
          <Graph v-else-if="page === 'graph'" />
          <Telecom v-else-if="page === 'telecom'" />
          <Meeting v-else-if="page === 'meeting'" />
          <Workflow
            v-else-if="page === 'jobs' || page === 'reviews' || page === 'submissions'"
            :page="page"
          />
          <Studio v-else-if="page === 'studio'" />
          <Threads v-else-if="page === 'history'" />
          <Feedback v-else-if="page === 'feedback'" />
          <Governance v-else-if="page === 'governance'" />
          <Quality v-else-if="page === 'quality'" />
          <Directory
            v-else-if="page === 'users' || page === 'departments' || page === 'roles'"
            :kind="page"
          />
          <Operations v-else-if="page === 'operations'" />
          <Audit v-else-if="page === 'audit'" />
          <Profile v-else />
        </div>
      </div>
    </main>
    <Modal v-if="searching" title="查找功能" @close="searching = false">
      <input
        v-model="query"
        aria-label="查找功能"
        role="combobox"
        aria-expanded="true"
        aria-controls="jump-list"
        :aria-activedescendant="results.length ? 'jump-' + results[selected] : undefined"
        @keydown.down.prevent="stepResult(1)"
        @keydown.up.prevent="stepResult(-1)"
        type="search"
        placeholder="输入页面名称"
        autofocus
        @keydown.enter="!$event.isComposing && firstResult()"
      />
      <div class="jump-list" role="listbox" id="jump-list" aria-label="匹配的页面">
        <a
          v-for="(item, index) in results"
          :key="item"
          :id="'jump-' + item"
          role="option"
          :aria-selected="selected === index"
          class="list-line"
          :href="'#' + item"
          @click="searching = false"
          ><strong><component :is="icons[item]" />{{ pages[item] }}</strong
          ><CornerDownLeft v-if="selected === index" /><ChevronRight v-else
        /></a>
      </div>
      <p v-if="!results.length" class="empty">没有符合条件的功能</p>
      <small class="key-guide">↑ ↓ 选择　 Enter 打开　 Esc 关闭</small>
    </Modal>
    <div class="toast" role="status" v-if="notice" :class="{ failed: notice.error }">
      <TriangleAlert v-if="notice.error" /><Check v-else />{{ notice.text
      }}<button aria-label="关闭提示" class="icon" @click="notice = undefined"><X /></button>
    </div>
  </div>
</template>
