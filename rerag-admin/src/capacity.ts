export interface Channel {
  active: number | null
  served: number
  limited: number
  rejected: number
  error: number
  meanMs: number | null
}
export interface Capacity {
  sampledAt: string
  node: string
  fleet: {
    total: number
    fresh: number
    nodes: { node: string; role: string; ageSeconds: number; fresh: boolean }[]
  } | null
  json: Channel
  sse: Channel
  modelActive: number | null
  modelRejected: number
  hotLocal: number
  hotShared: number
  joined: number
  waitsExpired: number
}

export function channelSummary(channel: Channel) {
  const total = channel.served + channel.limited + channel.rejected + channel.error
  const parts = [
    ['served', '已响应'],
    ['limited', '限流'],
    ['rejected', '其他拒绝'],
    ['error', '传输异常'],
  ] as const
  return {
    ...channel,
    total,
    parts: parts.map(([kind, title]) => ({
      kind,
      title,
      count: channel[kind],
      percent: total ? (channel[kind] * 100) / total : 0,
    })),
  }
}

export function fleetSummary(fleet: Capacity['fleet']) {
  if (!fleet) return { label: '心跳暂不可读', state: 'missing' }
  if (!fleet.total) return { label: '等待首次上报', state: 'missing' }
  const stale = fleet.total - fleet.fresh
  return {
    label: stale > 0 ? stale + ' 个节点心跳过期' : '心跳正常',
    state: stale > 0 ? 'stale' : 'fresh',
  }
}

export function roleLabel(role: string) {
  return (
    ({ api: '问答服务', worker: '后台任务', combined: '综合服务' } as Record<string, string>)[role] ?? role
  )
}

export const scenarios = [
  {
    name: '客服与营业厅',
    question: '相同套餐问题同时涌入',
    hint: '观察本机和共享缓存命中是否增加。如果合并等待超时也在增长，检查热点键持有者与上游耗时。不同省份、权限或生效日期的答案不能共用。',
  },
  {
    name: '宽带装维',
    question: '工程师在楼道切换网络后只看到半句',
    hint: '对照流式在途和传输异常。若已收到可信正文，检查断点是否过期、是否沿用原会话和请求编号。恢复请求也计入传输次数。',
  },
  {
    name: '网络运维',
    question: '集中告警时多跳问答变慢',
    hint: '先核对问答节点的心跳，再看模型执行数和拒绝次数。若后台评测挤占预算，调整后台配额，避免无上限地重试故障模型。',
  },
]
