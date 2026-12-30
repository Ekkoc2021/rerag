export type Options = {
  question: string
  expansion: string
  topK: number
  constant: number
  vectors: boolean
  rerank: boolean
}
export type Row = {
  id: string
  source: string
  preview: string
  lexical: number | null
  bm25: number | null
  dense: number | null
  vectorScore: number | null
  fused: number
  rrf: number | null
  ranked: number | null
}
export type Report = {
  options: Options
  ms: number
  stages: { name: string; atMs: number }[]
  searches: {
    query: string
    document?: string
    limit: number
    vectorAvailable: boolean
    rerankStatus: string
    rows: Row[]
    ms: number
  }[]
  decisions: { action: string; added: number }[]
  assessments: { question: string; verdict: string; candidates: string[] }[]
  eligible: string[]
  prompts: string[]
  usage: { stage: string; model: string; input: number | null; output: number | null }[]
  fallback: boolean
  verification: string
  response: {
    outcome: string
    answer?: string
    citations: { chunkId: string; documentVersion: number; sourceAnchor: string; text: string }[]
    refusalReason?: string
    rounds: number
    traceId: string
    degraded: boolean
  }
}
export const labels: Record<string, string> = {
  init: '意图',
  analyze: '分析',
  plan: '规划',
  retrieve: '检索',
  reflect: '判证',
  generate: '生成',
  verify: '校验',
  finalize: '结束',
}
export const rankLabel: Record<string, string> = {
  OK: '精排成功',
  FALLBACK: '精排回退',
  SKIPPED: '手动关闭',
  DISABLED: '未配置精排',
  EMPTY: '候选为空',
}
export const verdicts: Record<string, string> = {
  Gap: '缺证据，考虑补查',
  Sufficient: '证据充分',
  Conflict: '来源冲突',
  Unanswerable: '不足以回答',
  Unavailable: '没有判定',
}
export const names: Record<keyof Options, string> = {
  question: '问题',
  expansion: '扩展方式',
  topK: '每次召回上限',
  constant: 'RRF 常数',
  vectors: '向量检索',
  rerank: '精排',
}
export function changes(a: Options, b: Options) {
  return (Object.keys(names) as (keyof Options)[]).filter((k) => a[k] !== b[k])
}
export function count(r: Report) {
  let input = 0,
    output = 0,
    missing = 0
  for (const call of r.usage) {
    if (!call.input || !call.output) missing++
    input += call.input || 0
    output += call.output || 0
  }
  return { input, output, missing, total: input + output }
}
export const presets = [
  'HyDE 为什么要先生成一段假设性答案？',
  'Self-RAG 和 CRAG 的评估时机有什么不同？',
  'Self-RAG 的重试顺序是什么？',
  '我的宽带新装订单明天几点到场？',
]
export async function execute(options: Options): Promise<Report> {
  const response = await fetch('/api/v1/lab/study', {
    method: 'POST',
    headers: { 'X-Rerag-UI': 'course', 'Content-Type': 'application/json' },
    body: JSON.stringify(options),
    signal: AbortSignal.timeout(155000),
  })
  if (!response.ok) {
    const hints: Record<number, string> = {
      400: '请核对输入范围',
      403: '需要独立课程读者授权',
      404: '请检查两个后端是否均已升级',
      429: '请求太频繁，请稍后再试',
      502: '检查 SSH 和网关',
      503: '服务暂不可用',
      504: '网关等待超时',
    }
    throw Error(
      'HTTP ' + response.status + ' · ' + (hints[response.status] || '请求未完成，请检查服务状态'),
    )
  }
  const data = await response.json()
  if (!data?.response?.traceId || !Array.isArray(data.searches))
    throw Error('返回数据不完整，请核对试点版本')
  return data
}
