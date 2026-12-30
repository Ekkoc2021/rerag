export type Permission = 'READ' | 'PUBLISH' | 'SUBMIT' | 'REVIEW' | 'AUDIT' | 'OPERATE'

export interface Session {
  tenant: string
  revision: number
  actor: string
  administrator: boolean
  bootstrap: boolean
  access: {
    active: boolean
    roles: string[]
    permissions: Permission[]
    spaces: string[]
    publicationSpaces: string[]
    historyAfter: string
  }
}

export const permissions: Record<Permission, string> = {
  READ: '知识查阅',
  PUBLISH: '文档发布',
  SUBMIT: '沙箱投稿',
  REVIEW: '沙箱审批',
  AUDIT: '审计查询',
  OPERATE: '平台运维',
}

export const spaces: Record<string, string> = {
  course: '课程知识库',
  retail: '零售业务',
  care: '客户服务',
  staff: '员工资料',
  review: '复核资料',
  sandbox: '沙箱空间',
}
export const spaceName = (id: string) => spaces[id] ?? id

export const pages = {
  overview: '工作概览',
  documents: '知识文档',
  graph: '知识图谱',
  meeting: '会议服务与运维',
  telecom: '运营商策略对照',
  jobs: '入库任务',
  submissions: '我的投稿',
  reviews: '内容审批',
  studio: '问答与检索',
  history: '会话与实验',
  feedback: '反馈处理',
  governance: '模型与智能体',
  quality: '质量评测',
  users: '用户管理',
  departments: '组织架构',
  roles: '角色权限',
  operations: '运行监控',
  audit: '审计日志',
  profile: '我的权限',
}
export type Page = keyof typeof pages

// Navigation is a convenience. AccessRoutes and resource checks remain authoritative.
export function visiblePages(session: Session): Page[] {
  const { permissions: grants, spaces: scope, active } = session.access
  if (!active) return []
  const has = (right: Permission) => grants.includes(right)
  const read = has('READ') && scope.length > 0
  const items: Page[] = ['overview']
  if (read) items.push('documents', 'graph')
  if (read && scope.includes('course') && has('OPERATE')) items.push('telecom')
  if (has('PUBLISH')) items.push('jobs')
  if (scope.includes('sandbox') && has('SUBMIT')) items.push('submissions')
  if (scope.includes('sandbox') && has('REVIEW')) items.push('reviews')
  if (read && scope.some((s) => ['care', 'retail', 'staff'].includes(s))) items.push('meeting')
  if (read) items.push('studio', 'history')
  if (read && session.administrator) items.push('feedback')
  if (session.administrator) items.push('governance', 'users', 'departments', 'roles')
  if (session.administrator && read) items.push('quality')
  if (has('OPERATE')) items.push('operations')
  if (has('AUDIT') || session.administrator) items.push('audit')
  return [...items, 'profile']
}

export function canWithdraw(session: Session, id: string, space: string) {
  const access = session.access
  return (
    access.active &&
    ((access.permissions.includes('PUBLISH') && access.publicationSpaces.includes(space)) ||
      (access.permissions.includes('REVIEW') &&
        space === 'sandbox' &&
        access.spaces.includes(space) &&
        id.startsWith('sandbox-')))
  )
}

export function accessKey(session: Session) {
  const { spaces, publicationSpaces, permissions, roles, historyAfter, active } = session.access
  return JSON.stringify([
    session.tenant,
    session.actor,
    session.administrator,
    active,
    historyAfter,
    ...[spaces, publicationSpaces, permissions, roles].map((list) => [...list].sort()),
  ])
}

export function dimensions(raw: string) {
  let parsed: unknown
  try {
    parsed = JSON.parse(raw.trim() || '{}')
  } catch {
    throw Error('维度需要填写合法的 JSON 对象')
  }
  if (
    !parsed ||
    Array.isArray(parsed) ||
    typeof parsed !== 'object' ||
    Object.entries(parsed).some(([k, v]) => !k.trim() || typeof v !== 'string' || !v.trim())
  ) {
    throw Error('维度的键和值都需要是非空字符串')
  }
  return parsed as Record<string, string>
}

export function number(value?: number | null) {
  return value == null ? '—' : value.toLocaleString('zh-CN')
}
export function time(value?: string | null) {
  if (!value) return '—'
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

export function csvCell(value: unknown) {
  let text = String(value ?? '')
  if (/^[\s\u0000-\u001f]*[=+@-]/.test(text)) text = "'" + text
  return '"' + text.replaceAll('"', '""') + '"'
}

export const states: Record<string, string> = {
  FAILED: '失败',
  DONE: '已完成',
  RUNNING: '处理中',
  QUEUED: '排队中',
  PENDING: '待审批',
  PUBLISHED: '已发布',
  PUBLISHING: '发布中',
  REJECTED: '已驳回',
  ANSWER_READY: '已回答',
  REFUSED: '已拒答',
}
