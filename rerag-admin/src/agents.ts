export const strategies = ['RERAG', 'NAIVE', 'ADVANCED', 'SELF_RAG', 'CRAG', 'ADAPTIVE', 'AGENTIC'] as const
export const expansions = ['NONE', 'AUTO', 'REWRITE', 'HYDE', 'MULTI_QUERY'] as const
export const backends = ['ELASTICSEARCH', 'MILVUS', 'GRAPH_LOCAL', 'GRAPH_GLOBAL'] as const
export interface Retrieval {
  strategy: (typeof strategies)[number]
  expansion: (typeof expansions)[number]
  backend: (typeof backends)[number]
}
export interface Published {
  ref: string
  name: string
  retrieval: Retrieval
}
export interface ModelProfile {
  name: string
  model: string
  temperature: number
  maxTokens: number
}
export interface Template {
  name: string
  text: string
}
export interface Agent extends Retrieval {
  name: string
  audience: string
  modelRef: string
  promptRef: string
}
export interface Catalog {
  models: Record<string, ModelProfile>
  prompts: Record<string, Template>
  agents: Record<string, Agent>
  checks: Record<string, { ok: boolean; reportedModel: string; elapsedMs: number; checkedAt: string }>
  active: Record<string, string>
}
export interface Governance {
  revision: number
  allowedModels: string[]
  catalog: Catalog
  events: { revision: number; actor: string; operation: string; target: string; created: string }[]
}
export const tabs = { models: '模型配置', prompts: '提示词', agents: '智能体', events: '变更记录' }
export type Kind = Exclude<keyof typeof tabs, 'events'>
export function answerHeaders(agent: string, retrieval: Retrieval): Record<string, string> {
  if (agent) return { 'X-Rerag-Agent': agent }
  return {
    'X-Rerag-Strategy': retrieval.strategy,
    'X-Rerag-Expansion': retrieval.expansion,
    'X-Rerag-Backend': retrieval.backend,
  }
}
export function preview(text: string, agent: Pick<Agent, 'name' | 'audience'>) {
  return text.replace(/\{\{(agent|audience)\}\}/g, (_, key) =>
    key === 'agent' ? agent.name : agent.audience,
  )
}
export function versions<T extends object>(items: Record<string, T>) {
  return Object.entries(items)
    .sort(([a], [b]) => a.localeCompare(b, 'en', { numeric: true }) * -1)
    .map(([ref, item]) => ({ ref, ...item }))
}
export function publicationLabel(ref: string, active: Record<string, string>) {
  const current = active[ref.split('@')[0]!]
  if (!current) return '发布'
  if (current === ref) return '下线'
  return Number(current.split('@')[1]) > Number(ref.split('@')[1]) ? '回退' : '切换'
}
