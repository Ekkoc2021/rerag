export interface Assumptions {
  groups: number
  keys: number
  slots: number
  seconds: number
  rpm: number
  tpm: number
  tokens: number
  nodes: number
  local: number
  calls: number
  bypass: number
}

export function capacity(a: Assumptions) {
  const numeric = Object.values(a)
  if (
    numeric.some((n) => !Number.isFinite(n) || n < 0 || n > 1e10) ||
    a.seconds <= 0 ||
    a.tokens <= 0 ||
    a.calls <= 0 ||
    a.bypass >= 100 ||
    [a.nodes, a.local, a.keys, a.groups, a.slots].some((n) => n < 1 || !Number.isInteger(n))
  )
    return
  const caps = [
    { label: '组并发', value: (a.groups * a.slots) / a.seconds },
    { label: 'RPM', value: (a.groups * a.rpm) / 60 },
    { label: 'TPM', value: (a.groups * a.tpm) / 60 / a.tokens },
    { label: 'Java 并发', value: (a.nodes * a.local) / a.seconds },
  ]
  const peak = Math.min(...caps.map((i) => i.value))
  return {
    caps,
    peak,
    answers: peak / (a.calls * (1 - a.bypass / 100)),
    bottleneck: caps
      .filter((i) => i.value === peak)
      .map((i) => i.label)
      .join('、'),
  }
}
