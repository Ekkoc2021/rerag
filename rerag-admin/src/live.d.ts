declare module '*/static/live.js' {
  export type Mode = 'FAST' | 'DEEP' | 'MAX'
  export type Stats = {
    mode: Mode
    thought: boolean
    fallback: boolean
    routed?: boolean
    reduced?: boolean
    queueMs?: number
    recovered?: boolean
    attempts?: {
      route: string
      result: string
      ms: number
      input: number | null
      output: number | null
      reasoning: number | null
      complete: boolean
    }[]
    repair: boolean
    missingReceipt: boolean
    elapsedMs: number
    inputTokens: number
    outputTokens: number
    reasoningTokens: number
    providerChunks: number
  }
  export type EventData = { id: string; stage: string; ms: number; text: string }
  export type ResumeCursor = { seq: number; turn: string; text: string }
  export function resumeHeaders(cursor?: ResumeCursor): Record<string, string>
  export const modes: Record<Mode, string>
  export const stageLabel: Record<string, string>
  export function summary(stats: Stats): string
  export function recoverLive<T>(
    body: object,
    signal: AbortSignal,
    issue: (
      event: (name: string, data: EventData) => void,
      cursor?: ResumeCursor,
    ) => Promise<{ answer: T; stats: Stats }>,
    callback: (name: string, data: EventData) => void,
  ): Promise<{ answer: T; stats: Stats }>
  export function readLive<T>(
    response: Response,
    callback: (name: string, data: EventData) => void,
    cursor?: ResumeCursor,
  ): Promise<{ answer: T; stats: Stats }>
}
