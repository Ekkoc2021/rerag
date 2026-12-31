export interface Answer {
  outcome: string
  answer?: string | null
  refusalReason?: string
  citations: {chunkId: string, documentVersion: number, text: string}[]
}

export function exactSet(selected: number[], expected: number[]) {
  return selected.length === expected.length && expected.every(i => selected.includes(i))
}

export function assess(r: Answer, doc: string, facts: string[]) {
  if (!facts.length)
    return r.outcome === 'REFUSED' && r.refusalReason === 'NO_EVIDENCE' && !r.answer && !r.citations.length
  const citations = r.citations
  return r.outcome === 'ANSWER_READY'
    && citations.every(c => c.documentVersion === 1 && c.chunkId.startsWith(doc + ':'))
    && facts.every(f => r.answer?.includes(f) && citations.some((c,i) =>
      c.text.includes(f) && r.answer?.includes('[' + (i + 1) + ']')))
}

// The lab measures the complete response and checks the delivered stream, including refusals.
export function readEvents(raw: string): Answer {
  let final: Answer | undefined
  let text = ''
  for (const block of raw.split(/\r?\n\r?\n/)) {
    const event = /^event:\s*(\S+)/m.exec(block)?.[1]
    if (event !== 'delta' && event !== 'final' && event !== 'error') continue
    const json = block.split(/\r?\n/).filter(l => l.startsWith('data:')).map(l => l.slice(5)).join('\n')
    if (final || event === 'error') throw Error('流式响应异常，请核对请求记录')
    const item = JSON.parse(json)
    if (event === 'delta') text += item.text
    else final = item.answer
  }
  if (!final || text !== (final.answer || '')) throw Error('流式增量与终态不一致或中途断开')
  return final
}
