export type Fields = Record<string, string>
export interface Doc {
  documentId: string
  version: number
  chunkCount: number
  updatedAt: string
}
export interface Version extends Doc {
  knowledgeSpace: string
  trustLevel: string
  dimensions: Fields
  validFrom?: string
  validUntil?: string
}
export interface Job {
  id: string
  doc: string
  space: string
  version: number
  strategy: string
  state: string
  attempts: number
  chunks?: number
  error?: string
  updated: string
}
export interface Submission {
  id: string
  doc: string
  version: number
  author: string
  reviewer?: string
  state: string
  updated: string
  preview: string
}
export interface Feedback {
  reason?: keyof typeof import('./feedback').reasons
  suggestion?: string
  reuse?: boolean
  id: string
  question: string
  outcome: string
  positive: boolean
  note: string
  updated: string
  handler?: string
  handled?: string
  resolution?: string
}
export interface Activity {
  start: string
  requests: number
  errors: number
}
export interface Platform {
  capacity?: import('./capacity').Capacity
  quality?: {
    end: string
    fresh: number
    cached: number
    refused: number
    verificationFailures: number
    degraded: number
    uncited: number
    p95: number
    feedback: number
    negative: number
  }[]
  deployment: string
  epoch: number
  cache: { live: number; hits: number; errors: number }
  traffic: { requests: number; errors: number; p95: number }
  usage: {
    model: string
    calls: number
    errors: number
    input?: number
    output?: number
    unknown: number
    fallbacks: number
    estimatedCost?: number
  }[]
  jobs: { state: string; total: number }[]
  alerts: { category: string; opened: string; last_seen: string }[]
  vectors: { epoch: number; total: number; created: string }[]
  policies: { mode: string; runs: number; ms: number }[]
}
export interface Thread {
  id: string
  title?: string
  messages: number
  updated: string
}
export interface Entry {
  messageId: string
  role: string
  content: string
  traceId?: string
  createdAt: string
}
export interface Run {
  id: string
  mode: string
  elapsed_ms: number
  created: string
  summary: string
}
export interface Event {
  revision: number
  actor: string
  operation: string
  target: string
  created: string
}
export interface Log {
  id: number
  actor: string
  operation: string
  status: number
  ms: number
  created: string
}
export interface Citation {
  chunkId: string
  documentVersion: number
  sourceAnchor: string
  text: string
}
export interface Answer {
  outcome: string
  answer?: string
  citations: Citation[]
  refusalReason?: string
  refusalDetail?: string
  degraded: boolean
  rounds: number
  cached: boolean
  traceId?: string
}
export interface Trace {
  traceId: string
  question: string
  knowledgeSpaces: string[]
  outcome: string
  cached: boolean
  durationMillis: number
  citationCount: number
  rounds: number
  createdAt: string
  contextStrategy?: string
  rewrittenQuestion?: string
}
export interface Rankings {
  lexical: Citation[]
  dense: Citation[]
  fused: Citation[]
  ranked: Citation[]
  vectorAvailable: boolean
  rerankStatus: string
}
export interface Experiment {
  runId: string
  response?: Answer
  decisions?: unknown
  diagnostic?: Record<string, unknown>
  rankings?: Rankings
  hits?: Citation[]
}
