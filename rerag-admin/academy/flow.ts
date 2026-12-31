// Only the teaching subset used by the seven workshop handouts. No raw HTML or script execution.
export function flow(body: string) {
  const lines = body.trim().split('\n')
  if (!/^flowchart (TD|LR)$/.test(lines.shift() || '')) return
  const nodes = new Map<string, string>()
  const edges = new Map<string, { to: string; label: string }[]>()
  let start = ''
  for (const line of lines) {
    let from = ''
    for (const part of line.split('-->')) {
      const token = /^(?:\|([^|]+)\|\s*)?([A-Z])(?:\[([^\]]+)\]|\{([^}]+)\})?$/.exec(part.trim())
      if (!token) return
      const [, label, id, box, test] = token
      if (!start) start = id
      if (box || test) nodes.set(id, box || test)
      if (from) {
        if (!edges.has(from)) edges.set(from, [])
        edges.get(from)!.push({ to: id, label: label || '' })
      }
      from = id
    }
  }
  if (!nodes.has(start)) return
  for (const [id, list] of edges) if (!nodes.has(id) || list.some((e) => !nodes.has(e.to))) return
  return { nodes, edges, start }
}
