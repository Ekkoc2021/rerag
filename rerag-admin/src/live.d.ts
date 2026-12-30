declare module '*/static/live.js' {
  export type Mode = 'FAST' | 'DEEP' | 'MAX'
  export type Stats = {
    mode: Mode
    thought: boolean
    fallback: boolean
    repair: boolean
    missingReceipt: boolean
    elapsedMs: number
    inputTokens: number
    outputTokens: number
    reasoningTokens: number
    providerChunks: number
  }
  export type EventData = { id: string; stage: string; ms: number; text: string }
  export const modes: Record<Mode, string>
  export const stageLabel: Record<string, string>
  export function summary(stats: Stats): string
  export function readLive<T>(
    response: Response,
    callback: (name: string, data: EventData) => void,
  ): Promise<{ answer: T; stats: Stats }>
}
