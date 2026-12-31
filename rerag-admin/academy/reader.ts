export type Block = { kind: string; value: string; rows?: string[][]; diagram?: number }
export const plain = (line: string) =>
  line
    .replace(/!?\[([^\]]+)\]\([^)]+\)/g, '$1')
    .replaceAll('**', '')
    .replaceAll('`', '')
export function parse(body: string) {
  const out: Block[] = []
  const lines = body.trim().split('\n')
  let fig = 0
  for (let i = 1; i < lines.length; i++) {
    const line = lines[i].trim()
    if (!line || (i < 5 && line.startsWith('['))) continue
    if (line.startsWith('```') || line.startsWith('~~~')) {
      const fence = line.slice(0, 3)
      const code = []
      while (++i < lines.length && !lines[i].startsWith(fence)) code.push(lines[i])
      out.push({
        kind: 'code',
        value: code.join('\n'),
        diagram: line.includes('mermaid') ? fig++ : undefined,
      })
    } else if (line.startsWith('|')) {
      const rows = []
      do {
        const row = lines[i].trim().slice(1, -1).split('|')
        if (!row.every((c) => /^\s*:?-+:?\s*$/.test(c))) rows.push(row.map((v) => plain(v.trim())))
      } while (lines[++i]?.trim().startsWith('|'))
      i--
      out.push({ kind: 'table', value: '', rows })
    } else {
      const kind = line.startsWith('## ')
        ? 'h2'
        : line.startsWith('###')
          ? 'h3'
          : line.startsWith('>')
            ? 'blockquote'
            : 'p'
      out.push({ kind, value: plain(line.replace(/^(?:#+|>)\s*/, '').replace(/^- /, '• ')) })
    }
  }
  return out
}
