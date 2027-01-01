import { ref, shallowRef, onScopeDispose } from 'vue'
import { accessKey, type Session } from './domain'

export const user = shallowRef<Session>()
export const telecomEnabled = ref(false)
export const liveEnabled = ref(false)
export const reconciliationEnabled = ref(false)
export const receiptsEnabled = ref(false)
export const improvementEnabled = ref(false)
export const loginMessage = ref('')
export const notice = shallowRef<{ text: string; error: boolean }>()
let toastTimer: number
export function notify(text: string, error = false) {
  notice.value = { text, error }
  clearTimeout(toastTimer)
  toastTimer = window.setTimeout(() => (notice.value = undefined), error ? 8500 : 3500)
}

export interface Options {
  method?: 'GET' | 'PUT' | 'POST' | 'DELETE'
  body?: unknown
  headers?: Record<string, string>
  signal?: AbortSignal
  stream?: (response: Response) => Promise<unknown>
}

const messages: Record<number, string> = {
  400: '字段格式、业务维度或组织关系有误，请核对后重试',
  401: '账号或令牌无效，请确认租户和账号状态',
  403: '当前账号没有这项权限，请核对角色和知识空间',
  404: '记录不存在或已无法访问，请刷新列表',
  409: '版本或状态已发生变化，也可能存在引用冲突。请刷新后核对',
  412: '发布未通过质量门禁，请到「质量评测」核对指定题集、对照版本、评测结果和复核记录',
  422: '这个版本没有符合该格式要求的标注，请检查偏好对或负例',
  413: '文件超过服务端限制，请拆分后重试',
  429: '请求过于频繁，请稍后重试',
  503: '依赖服务暂时不可用，请检查模型和索引状态',
}
export class ApiError extends Error {
  status: number
  constructor(status: number, code?: string) {
    super((messages[status] ?? '请求失败') + ' · HTTP ' + status + (code ? ' / ' + code : ''))
    this.status = status
  }
}

let auth: Record<string, string> | undefined
let sessionScope = new AbortController()
const base = new URL('../api/v1/', location.href)

export const method = ref<'password' | 'sso' | 'token'>('password')
export const checking = ref(true)
export const browserSession = ref(false)
const channel = typeof BroadcastChannel !== 'undefined' ? new BroadcastChannel('rerag-auth') : null
if (channel)
  channel.onmessage = () => {
    if (browserSession.value || !user.value) location.reload()
  }

async function browserRequest(path: string, data?: object) {
  const res = await fetch(new URL('auth/' + path, base), {
    method: data ? 'POST' : 'GET',
    credentials: 'same-origin',
    cache: 'no-store',
    redirect: 'error',
    headers: { 'X-Rerag-Browser': '1', ...(data ? { 'Content-Type': 'application/json' } : {}) },
    body: data ? JSON.stringify(data) : undefined,
    signal: AbortSignal.timeout(12000),
  })
  if (!res.ok) throw new ApiError(res.status)
  return res
}

export async function restore() {
  try {
    const state = await (await browserRequest('status')).json()
    method.value = state.sso ? 'sso' : state.local ? 'password' : 'token'
    if (state.actor) await login(state.actor)
  } catch {
    // Historical preview gateways only accept explicitly supplied API credentials.
    method.value = 'token'
  } finally {
    checking.value = false
  }
}

export async function signIn(actor: string, password: string) {
  loginMessage.value = ''
  try {
    if (method.value === 'sso') {
      const response = await browserRequest('sso?admin=true', {})
      location.assign((await response.json()).url)
      return
    }
    await browserRequest('login', { actor, password })
    channel?.postMessage('changed')
    await login(actor)
  } catch (error) {
    loginMessage.value =
      error instanceof ApiError && error.status === 401
        ? '账号或密码错误，或账号未启用。首次使用请先设置密码。'
        : message(error)
  }
}

export async function signOut() {
  if (browserSession.value) {
    try {
      await browserRequest('logout', {})
      channel?.postMessage('changed')
    } catch {
      notify('退出失败，请检查连接后重试', true)
      return
    }
  }
  logout()
}

export function logout(message = '') {
  browserSession.value = false
  sessionScope.abort()
  sessionScope = new AbortController()
  auth = undefined
  user.value = undefined
  notice.value = undefined
  loginMessage.value = message
  history.replaceState(null, '', location.pathname)
}

export async function api<T>(path: string, options: Options = {}): Promise<T> {
  const url = new URL(path, base)
  if (!auth || url.origin !== base.origin || !url.pathname.startsWith(base.pathname))
    throw Error('请求地址无效或尚未登录')
  const scope = sessionScope
  const signals = [scope.signal, AbortSignal.timeout(165000)]
  if (options.signal) signals.push(options.signal)
  const headers = { ...options.headers, ...auth }
  if (options.body !== undefined) headers['Content-Type'] = 'application/json'
  let response: Response
  try {
    response = await fetch(url, {
      method: options.method ?? (options.body === undefined ? 'GET' : 'POST'),
      body: JSON.stringify(options.body),
      headers,
      cache: 'no-store',
      redirect: 'error',
      credentials: browserSession.value ? 'same-origin' : 'omit',
      signal: AbortSignal.any(signals),
    })
  } catch (e) {
    if (scope.signal.aborted || options.signal?.aborted) throw e
    throw Object.assign(Error('连接失败或超时，请检查网络和服务状态。写操作请先刷新确认结果'), {
      transport: !!options.stream,
    })
  }
  if (scope.signal.aborted) throw new DOMException('取消', 'AbortError')
  if (!response.ok) {
    if (response.status === 401 && user.value) logout('登录已失效，请重新登录')
    const data = await response.json().catch(() => null)
    throw new ApiError(response.status, typeof data?.code === 'string' ? data.code : undefined)
  }
  if (options.stream) return (await options.stream(response)) as T
  if (path === 'iam/me')
    reconciliationEnabled.value = response.headers.get('X-Rerag-Reconciliation') === '40'
  if (path === 'iam/me') receiptsEnabled.value = response.headers.get('X-Rerag-Receipts') === '39'
  if (path === 'iam/me') telecomEnabled.value = response.headers.get('X-Rerag-Telecom') === '1'
  if (path === 'iam/me') liveEnabled.value = response.headers.get('X-Rerag-Live') === '38'
  if (path === 'iam/me') improvementEnabled.value = response.headers.get('X-Rerag-Feedback') === '37'
  if (response.status === 204) return undefined as T
  if (response.headers.get('Content-Type')?.includes('application/x-ndjson'))
    return response.text() as Promise<T>
  return response.json() as Promise<T>
}

export async function login(actor: string, token?: string) {
  loginMessage.value = ''
  browserSession.value = token === undefined
  auth =
    token === undefined
      ? { 'X-User-Id': actor, 'X-Rerag-Browser': '1' }
      : { 'X-User-Id': actor, Authorization: 'Bearer ' + token }
  try {
    user.value = await api<Session>('iam/me')
  } catch (e) {
    auth = undefined
    browserSession.value = false
    loginMessage.value = message(e)
  }
}

export const offline = ref(false)
export async function verifySession() {
  const previous = user.value
  if (!previous) return
  try {
    const current = await api<Session>('iam/me')
    if (previous !== user.value) return
    offline.value = false
    if (accessKey(previous) !== accessKey(current)) {
      logout('授权范围已变更，请重新登录以更新当前视图')
    } else if (current.revision !== previous.revision) user.value = current
  } catch {
    if (previous === user.value) offline.value = true
  }
}
export const message = (error: unknown) => (error instanceof Error ? error.message : '操作失败')

// Each mounted view has its own cancellation scope. Switching views drops late responses.
export function useTask() {
  const scope = new AbortController()
  onScopeDispose(() => scope.abort())
  const busy = ref(false)
  const error = ref('')
  async function run(action: () => Promise<void>) {
    if (busy.value) return
    busy.value = true
    error.value = ''
    try {
      await action()
    } catch (e) {
      if (!scope.signal.aborted && user.value) {
        error.value = message(e)
        notify(error.value, true)
        if (e instanceof ApiError && e.status === 403) void verifySession()
      }
    } finally {
      busy.value = false
    }
  }
  function request<T>(path: string, options: Options = {}) {
    const signal = options.signal ? AbortSignal.any([scope.signal, options.signal]) : scope.signal
    return api<T>(path, { ...options, signal })
  }
  return { request, busy, error, run }
}
