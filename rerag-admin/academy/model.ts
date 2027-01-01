import { computed, ref, watch } from 'vue'
import { days } from './plan.ts'
export interface Status {
  java: boolean
  node: string
  offline: boolean
  local: boolean
  count: number
  admin: boolean
  checked: string
  services: { name: string; state: string }[]
  practice: Record<string, string>
}
export type Book = {
  id: string
  title: string
  body: string
  kind: string
  num: string
  file: string
  resources?: {label:string; href?:string; file?:string; text?:string}[]
  anchors: {
    label: string
    at: number
    from: number
    lines: string[]
    file: string
    note: string
  }[]
}
export type Question = {
  id: string
  title: string
  answer: string
  follow: string
  reference: string
  group: string
  source: string
  incident: string
}
export type Case = {
  id: string
  actor: string
  request: { question: string; dimensions: Record<string, string>; asOf: string }
  ms: number
  cached: boolean
  status: number
  reason?: string
  answer?: string
  citations: { chunkId: string; sourceAnchor: string; text: string }[]
  terms?: string[]
  refuse?: string
  rank?: { lexical: string[]; dense: string[]; fused: string[]; ranked: string[]; ms: number }
}
export interface Library {
  kafkaCourse:string
  kafkaRuns:{id:string;result:string}[]
  field: {id:string; title:string; body:string}[]
  walk: (Book["anchors"][number] & {ask:string})[]
  books: Book[]
  questions: Question[]
  cases: Case[]
  exercises: { task?: string; id: string; name: string; starter: string; solution: string }[]
}

export const library = ref<Library>()
export const status = ref<Status>()
export const locationKey = ref(location.hash.slice(1) || 'home')
export const tab = computed(() => locationKey.value.split('/')[0])
export const param = computed(() => locationKey.value.split('/')[1])
window.addEventListener('hashchange', () => {
  locationKey.value = location.hash.slice(1) || 'home'
  window.scrollTo(0, 0)
})
export const storageWarning = ref(false)
function persist<T>(key: string, defaultValue: T) {
  const value = ref(defaultValue)
  try {
    const stored = JSON.parse(localStorage.getItem('academy41:' + key) || 'null')
    if (
      stored !== null &&
      typeof stored === typeof defaultValue &&
      Array.isArray(stored) === Array.isArray(defaultValue)
    )
      value.value = stored
  } catch {
    storageWarning.value = true
  }
  watch(
    value,
    (v) => {
      try {
        localStorage.setItem('academy41:' + key, JSON.stringify(v))
      } catch {
        storageWarning.value = true
      }
    },
    { deep: true },
  )
  return value
}
export const done = persist<number[]>('done', [])
export const notes = persist<Record<number, string>>('notes', {})
export const oralScores = persist<Record<string, number>>('oral', {})
export const scores = persist<Record<string, number>>('assessment', {})
export const lastDay = persist('last', 1)
export const bookmarked = persist<string[]>('bookmarks', [])
export const next = computed(() => days.find((d) => !done.value.includes(d.day)) || days[59])
export const weak = computed(() => Object.keys(scores.value).filter((id) => scores.value[id] < 2))
export const passed = computed(
  () => Object.values(status.value?.practice || {}).filter((x) => x === '已通过').length,
)
export const showCase = ref<Case>()
export const labels: Record<string, string> = { theory: '原理课', source: '源码课', stack: '后端与中间件', story: '工程实战' }
export const error = ref('')
async function read(path: string) {
  const response = await fetch('/learn/' + path, { cache: 'no-store' })
  if (!response.ok) throw Error('加载失败，请检查桌面启动器是否仍在运行。')
  return response.json()
}
export async function refresh() {
  try {
    status.value = await read('status')
    error.value = ''
  } catch {
    error.value = '启动器连接已断开，请重新启动后刷新。'
  }
}
export async function init() {
  await Promise.all([
    refresh(),
    read('library')
      .then((l) => (library.value = l))
      .catch(() => (error.value = '无法读取课程资料，请重新启动。')),
  ])
}
export function download(name: string, data: unknown) {
  const a = document.createElement('a')
  a.download = name
  a.href = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }))
  a.click()
  setTimeout(() => URL.revokeObjectURL(a.href), 1000)
}
export function exportProgress() {
  download('rerag-learning.json', {
    done: done.value,
    notes: notes.value,
    scores: scores.value,
    oralScores: oralScores.value,
    bookmarks: bookmarked.value,
  })
}
