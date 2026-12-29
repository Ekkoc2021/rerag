import type { Dataset, Run } from './quality'
import type { Feedback } from './model'

export const reasons = {
  WRONG: '事实有误',
  CITATION: '出处不对',
  OUTDATED: '资料过期',
  PARTIAL: '遗漏信息',
  REFUSAL: '不该拒答',
  INTENT: '理解有误',
  OTHER: '其他',
}
export const causes = {
  RETRIEVAL: '召回不足',
  RANKING: '排序偏差',
  CITATION: '引用不符',
  GENERATION: '生成质量',
  REFUSAL: '拒答判断',
  STALE: '知识时效',
  INTENT: '意图理解',
  SERVICE: '服务异常',
  OK: '符合预期',
  OTHER: '待分析',
}
export type Cause = keyof typeof causes
export interface Passage {
  chunk: string
  version: number
  anchor: string
  text: string
}
export interface Mark {
  chunk: string
  version: number
  phrase: string
  relevant: boolean
}
export interface Label {
  cause: Cause
  analysis: string
  question: string
  answer: string
  terms: string[]
  refuse?: string
  marks: Mark[]
  pair: boolean
}
export interface Detail extends Feedback {
  refusal: string | null
  cached: boolean
  degraded: boolean
  ms: number
  dimensions: Record<string, string>
  spaces: string[]
  asOf: string
  replay: null | {
    variant: string
    model: string
    prompt: string
    answer: string
    rewrite: string
    rolloutTag: string
    steps: string[]
    searches: { query: string; hits: Passage[] }[]
    citations: Passage[]
  }
  supplement: Passage[]
  revision: number
  label: Label | null
  hint: { cause: Cause; reason: string; action: string }
}
export interface Approved {
  id: string
  revision: number
  question: string
  actor: string
  cause: Cause
  created: string
}
export interface Release {
  revision: number
  run: string
  dataset: string
  candidate: string
  baseline: string
  percent: number
  actor: string
  reason: string
  created: string
}
export interface Improvement {
  approved: Approved[]
  versions: Dataset[]
  retired: string[]
  runs: Run[]
  history: Release[]
  revision: number
}
export const keyOf = (p: Passage | Mark) => p.chunk + '@' + p.version
export function evidencePool(item: Detail) {
  const pool = new Map<string, Passage>()
  for (const hit of [
    ...(item.replay?.searches.flatMap((s) => s.hits) ?? []),
    ...(item.replay?.citations ?? []),
    ...item.supplement,
  ]) {
    pool.set(keyOf(hit), hit)
  }
  return [...pool.values()]
}
export function canRelease(r: Run) {
  return (
    r.status === 'COMPLETE' &&
    !!r.summary?.baseline &&
    !r.stale &&
    !r.issues &&
    !r.summary.regressions.length &&
    !r.summary.blockers.length &&
    !r.summary.candidate.errors &&
    !r.summary.candidate.degraded &&
    !r.summary.baseline.errors
  )
}
