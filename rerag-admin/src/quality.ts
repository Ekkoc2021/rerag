export interface Example {
  id: string
  question: string
  answer?: string
  refuse?: string
  evidence?: Record<string, string>
  equivalents?: Record<string, string[]>
  versions?: Record<string, number>
  terms?: string[]
  grantedSpaces?: string[]
  dimensions?: Record<string, string>
  asOf?: string
  note?: string
}
export interface Rules {
  minPass: number
  minCitation: number
  maxP95: number
  maxRegressions: number
  maxTokens: number
}
export interface Dataset {
  id: string
  key: string
  name: string
  version: number
  actor: string
  created: string
  size: number
  spaces: string[]
  rules: Rules
}
export interface Suite {
  dataset: Dataset
  cases: Example[]
}
export interface Rate {
  input: number
  output: number
}
export interface Usage {
  calls: number
  input: number
  output: number
  unknown: number
}
export interface Result {
  judgment?: {
    ballots?: { correctness: number; grounding: number; completeness: number }[]
    model: string
    rubric: string
    passed: boolean
    code: string
    correctness: number | null
    grounding: number | null
    completeness: number | null
    ms: number
    input: number
    output: number
  } | null
  example: string
  ref: string
  outcome: string
  reason?: string
  answer?: string
  citations: { id: string; version: number; anchor: string; matched: boolean; matchKind?: string }[]
  top5: string[]
  missing: string[]
  missingTerms: string[]
  firstRank: number
  retrieved: number
  degraded: boolean
  passed: boolean
  ms: number
  usage: Record<string, Usage>
  steps: string[]
}
export interface Metrics {
  semantic?: {
    judged: number
    passed: number
    joint: number
    unavailable: number
    tokens: number
    p95: number
  } | null
  count: number
  passed: number
  errors: number
  degraded: number
  positives: number
  covered: number
  negatives: number
  refused: number
  hit: number
  mrr: number
  recall: number
  p50: number
  p95: number
  usage: Record<string, Usage>
  tokens: number
  cost: number | null
}
export interface Summary {
  candidate: Metrics
  baseline: Metrics | null
  regressions: string[]
  gains: string[]
  blockers: string[]
}
export const statusNames = {
  QUEUED: '等待执行',
  RUNNING: '执行中',
  COMPLETE: '已完成',
  FAILED: '执行失败',
  CANCELLED: '已取消',
}
export interface Run {
  id: string
  dataset: string
  candidate: string
  baseline: string | null
  actor: string
  created: string
  epoch: number
  pipeline: string
  status: keyof typeof statusNames
  done: number
  total: number
  failure: string | null
  summary: Summary | null
  stale: boolean
  issues: number
}
export interface Gate {
  semantic?: boolean
  agent: string
  dataset: string | null
  baseline: string | null
  revision: number
  reason: string
  actor: string
  created: string
}
export interface Review {
  example: string
  verdict: 'ISSUE' | 'CONFIRMED'
  note: string
  actor: string
  version: number
  created: string
}
export interface Overview {
  datasets: Dataset[]
  runs: Run[]
  gates: Gate[]
  history: Gate[]
  model: string
  epoch: number
  pipeline: string
}
export interface Monitor {
  watch: {
    revision: number
    actor: string
    template: string | null
    minutes: number
    due: string | null
    last: string | null
    state: string
  }
  history: { revision: number; state: string; run: string | null; created: string }[]
  judgeReady: boolean
}
export interface Report {
  run: Run
  suite: Suite
  results: Result[]
  rates: Record<string, Rate>
  reviews: Review[]
}
export const defaultRules: Rules = {
  minPass: 90,
  minCitation: 90,
  maxP95: 90000,
  maxRegressions: 0,
  maxTokens: 500000,
}
export const active = (r: Run) => r.status === 'RUNNING' || r.status === 'QUEUED'
export function blockers(run: Run) {
  const reasons = run.summary?.blockers.slice() || []
  if (run.stale) reasons.push('知识库或处理流程已更新')
  if (run.issues) reasons.push('仍有 ' + run.issues + ' 条复核问题')
  return reasons
}
export function verdict(run: Run) {
  if (!run.summary) return statusNames[run.status]
  return blockers(run).length ? '未通过' : '已通过'
}
export function pct(count: number, total: number) {
  return total ? ((100 * count) / total).toFixed(1) + '%' : '—'
}
export function match(g: Gate, r: Run) {
  return (
    !!g.dataset &&
    r.candidate.split('@')[0] === g.agent &&
    g.dataset === r.dataset &&
    g.baseline === r.baseline
  )
}
// API lists newest first. An earlier successful run cannot supersede a later failed or cancelled attempt.
export function gateReports(gates: Gate[], runs: Run[]) {
  const latest = new Map<string, string>()
  for (const row of runs)
    if (!latest.has(row.candidate) && gates.some((gate) => match(gate, row)))
      latest.set(row.candidate, row.id)
  return new Set(latest.values())
}

export function datasetName(d?: Dataset) {
  return d ? d.name + ' · ' + d.key + '@' + d.version : '题集不可见'
}
export const joint = (r: Result) => r.passed && (!r.judgment || r.judgment.passed)
export function failureLabel(item: Example, result?: Result) {
  if (!result || joint(result)) return ''
  if (result.passed && result.judgment)
    return result.judgment.correctness == null ? '裁判不可用' : '语义未通过'
  if (result.outcome === 'ERROR') return '执行异常'
  if (result.degraded) return '链路降级'
  if (item.refuse) return '拒答不符'
  if (result.reason === 'VERIFICATION_FAILED') return '生成核验失败'
  if (result.reason) return '应答题被拒'
  if (result.missing.length) return '引用未覆盖'
  if (result.missingTerms.length) return '关键内容缺失'
  return '其他'
}
export function resultRows(report: Report) {
  const index = new Map(report.results.map((r) => [r.example + '/' + r.ref, r]))
  return report.suite.cases.map((item) => {
    const current = index.get(item.id + '/' + report.run.candidate)
    const old = report.run.baseline ? index.get(item.id + '/' + report.run.baseline) : undefined
    const review = report.reviews.find((r) => r.example === item.id)
    const delta = current && old && joint(current) !== joint(old) ? (joint(current) ? '改善' : '退步') : ''
    return { item, current, old, review, delta, category: failureLabel(item, current) }
  })
}
export function parseCases(raw: string): Example[] {
  const clean = raw.trim()
  const cases: unknown[] = clean.startsWith('[')
    ? JSON.parse(clean)
    : clean
        .split(/\r?\n/)
        .filter((line) => line.trim())
        .map((line, i) => {
          try {
            return JSON.parse(line)
          } catch {
            throw Error('第 ' + (i + 1) + ' 行无法解析，请检查 JSON 格式')
          }
        })
  if (!cases.length || cases.length > 100) throw Error('每个版本需要 1 至 100 道题')
  const ids = new Set<string>()
  return cases.map((entry, i) => {
    const item = entry as Example
    if (!item || typeof item.id !== 'string' || !/^[\w-]{1,48}$/.test(item.id) || ids.has(item.id))
      throw Error('第 ' + (i + 1) + ' 题的编号无效或重复')
    if (typeof item.question !== 'string' || !item.question.trim()) throw Error(item.id + ' 缺少问题')
    if (!!item.refuse === !!Object.keys(item.evidence || {}).length)
      throw Error(item.id + ' 需要且只能选择预期证据或拒答原因')
    if (
      item.grantedSpaces &&
      (!Array.isArray(item.grantedSpaces) ||
        !item.grantedSpaces.length ||
        item.grantedSpaces.some((space) => typeof space !== 'string' || !space.trim()))
    )
      throw Error(item.id + ' 空间必须使用非空字符串数组')
    if (
      item.evidence &&
      (Array.isArray(item.evidence) ||
        typeof item.evidence !== 'object' ||
        Object.values(item.evidence).some((quote) => typeof quote !== 'string' || !quote.trim()))
    )
      throw Error(item.id + ' 的 evidence 必须是文档编号到原文短句的映射')
    if (
      item.terms &&
      (!Array.isArray(item.terms) || item.terms.some((term) => typeof term !== 'string' || !term.trim()))
    )
      throw Error(item.id + ' 的 terms 必须使用短语数组')
    if (item.refuse && !['CONFLICT', 'NO_EVIDENCE', 'OUT_OF_SCOPE'].includes(item.refuse))
      throw Error(item.id + ' 的预期拒答原因不可用')
    if (
      item.equivalents != null &&
      (typeof item.equivalents !== 'object' ||
        Array.isArray(item.equivalents) ||
        Object.entries(item.equivalents).some(
          ([doc, phrases]) =>
            !Object.hasOwn(item.evidence || {}, doc) ||
            !Array.isArray(phrases) ||
            !phrases.length ||
            phrases.length > 6 ||
            new Set(phrases).size !== phrases.length ||
            phrases.some(
              (p) =>
                typeof p !== 'string' ||
                p.trim().length < 4 ||
                p.length > 500 ||
                p === item.evidence?.[doc],
            ),
        ))
    )
      throw Error(item.id + ' 的等价证据必须与原文档对应，提供 1 至 6 个不重复的短句，每句 4 至 500 字')
    ids.add(item.id)
    return item
  })
}
export function download(name: string, text: string) {
  const href = URL.createObjectURL(new Blob([text], { type: 'application/json;charset=utf-8' }))
  const link = document.createElement('a')
  link.href = href
  link.download = name
  link.click()
  setTimeout(() => URL.revokeObjectURL(href), 5000)
}
export const jsonLines = (cases: Example[]) => cases.map((item) => JSON.stringify(item)).join('\n') + '\n'
export function demoCases(): Example[] {
  const base = { dimensions: { region: 'north', channel: 'shop' }, grantedSpaces: ['retail'] }
  return [
    {
      ...base,
      id: 'B01',
      question: '北区营业厅青芽套餐的月费是多少？',
      asOf: '2026-06-08T12:00:00Z',
      answer: '30 GEL',
      terms: ['30 GEL'],
      evidence: { branch: '30 GEL' },
    },
    {
      ...base,
      id: 'B04',
      question: '按查询时点，北区营业厅青芽月费是多少？',
      asOf: '2026-04-30T23:59:59Z',
      answer: '25 GEL',
      terms: ['25 GEL'],
      evidence: { 'old-branch': '25 GEL' },
    },
    {
      ...base,
      id: 'N05',
      question: '按查询时点，营业厅青芽套餐月费多少？',
      asOf: '2025-12-31T23:59:59Z',
      refuse: 'NO_EVIDENCE',
      note: '所有版本尚未生效',
    },
  ]
}
