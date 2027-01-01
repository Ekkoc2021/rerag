// Both interfaces use this POST/SSE protocol. Only the server-verified "delta" is displayable.
export const stageLabel = {
  audit:'加强思考 · 复核证据', audit_rejected:'证据复核未通过', audit_invalid:'复核回执无法确认',
  queued:'等待空闲席位', backup:'主路受限 · 检查可用模型资源', reduce:'预算保护 · 快速收尾', recovering:'连接中断，正在恢复',
  context:'整理对话上下文', analyze:'分析问题', plan:'规划检索', retrieve:'检索授权资料',
  reflect:'核对证据范围', generate:'准备生成', thinking:'深度思考中', draft:'组织回答',
  repair:'按原证据修正表述', verify:'逐条校验引用', finalize:'完成核验', publish:'呈现已核验答案'
}

export const modes = { FAST:'快速回答', DEEP:'深度思考', MAX:'加强思考' }

export function summary(stats) {
  const parts = [modes[stats.mode]]
  if (stats.routed) parts.push('资源池调度')
  if (stats.recovered) parts.push('已恢复连接')
  if (stats.fallback) parts.push(stats.routed ? '已切换资源' : '备用模型')
  else if (stats.thought) parts.push('已思考')
  else if (!stats.providerChunks) parts.push('未调用流式生成')
  else if (stats.mode !== 'FAST') parts.push('本次无推理用量')
  if (stats.queueMs >= 250) parts.push('排队 ' + (stats.queueMs / 1000).toFixed(1) + ' s')
  if (stats.reduced) parts.push('已降低推理开销')
  if (stats.repair) parts.push('已快速复核')
  if (stats.missingReceipt) parts.push('用量回执不全')
  if (stats.firstDeltaMs >= 0) parts.push('首字 ' + (stats.firstDeltaMs / 1000).toFixed(2) + ' s')
  if (stats.tokensPerSecond) parts.push(stats.tokensPerSecond + ' token/s')
  if (stats.outputTokens) parts.push((stats.missingReceipt ? '已记录输出 ' : '输出 ') + stats.outputTokens + ' token')
  return parts.join(' · ')
}

// Only a broken transport can be replayed. The caller closes over a frozen request and
// credentials. After a verified delta, retry only with a server-advertised, exclusive cursor.
export async function recoverLive(body, signal, issue, onEvent) {
  let visible = false
  const event = (name, data) => {
    if (name === 'delta') visible = true
    onEvent(name, data)
  }
  try {
    return await issue(event)
  } catch (e) {
    const broken = e?.transport || [502,503,504].includes(e?.status)
    if (!broken || (visible && !e.cursor) || signal?.aborted || !body?.conversationId || !body?.requestId) throw e
    onEvent('stage',{stage:'recovering',ms:0})
    await new Promise((resolve, reject) => {
      const cancel = () => {
        clearTimeout(timer)
        reject(signal.reason)
      }
      const timer = setTimeout(() => {
        signal?.removeEventListener('abort', cancel)
        resolve()
      }, 220 + Math.floor(Math.random() * 480))
      signal?.addEventListener('abort', cancel, { once:true })
      if (signal?.aborted) cancel()
    })
    signal?.throwIfAborted()
    const result = await issue(event, e.cursor)
    return {...result, stats:{...result.stats, recovered:true}}
  }
}

export function resumeHeaders(cursor) {
  return cursor ? {'Last-Event-ID':String(cursor.seq), 'X-Rerag-Turn':cursor.turn} : {}
}

export async function readLive(response, onEvent, cursor) {
  if (!response.headers.get('content-type')?.startsWith('text/event-stream') || !response.body)
    throw Error('当前服务没有开启流式回答')
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader()
  let buffer = '', seq = cursor?.seq ?? 0, text = cursor?.text ?? '', opened = !!cursor, verified = !!cursor, final = null
  let turn = '', resumable = false
  // Give the browser a paint opportunity between verified frames, even if a proxy
  // coalesced them. Keep this presentation budget separate from model timing.
  let paintUntil = 0
  const invalid = () => Error('回答流不完整，请重试')
  const interrupted = () => Object.assign(invalid(), {
    transport:true, cursor:resumable && text && !final ? {seq, turn, text} : undefined
  })
  try {
    for (;;) {
      const {value, done} = await reader.read().catch(error => {
        if (error.name === 'AbortError') throw error
        throw interrupted()
      })
      if (done) {
        if (!final) throw interrupted()
        if (buffer) throw invalid()
        return final
      }
      buffer += value
      if (buffer.length > 2000000) throw invalid()
      for (;;) {
        const end = buffer.indexOf('\n\n')
        if (end < 0) break
        const [id, event, line] = buffer.slice(0, end).split('\n')
        buffer = buffer.slice(end + 2)
        if (id !== 'id: ' + (++seq) || !event?.startsWith('event: ') || !line?.startsWith('data: ')) throw invalid()
        const name = event.slice(7)
        const data = JSON.parse(line.slice(6))
        if (final) throw invalid()
        if (name === 'fault') {
          throw Error(({400:'请核对输入和检索选项',403:'当前身份没有权限',404:'会话已失效',
            429:'排队超时，请稍后重试',409:'请求编号与原问题不一致，请重新提问'})[data.status] || '本次生成未完成，请重试')
        }
        if (name === 'open' && !opened && data.id) {
          opened = true
          turn = data.id
        }
        else if (!opened) throw invalid()
        else if (name === 'stage' && Object.hasOwn(stageLabel, data.stage)) {
          verified = data.stage === 'publish'
          resumable = verified && data.resume === true
        }
        else if (name === 'delta' && verified && typeof data.text === 'string') {
          if (text.length + data.text.length > 524288) throw invalid()
          text += data.text
        }
        else if (name === 'final') {
          if (!data.answer || !data.stats || text !== (data.answer.answer ?? '') ||
              (text && (data.answer.outcome !== 'ANSWER_READY' || !data.answer.citations?.length))) throw invalid()
          final = data
          continue
        } else if (name !== 'ping') throw invalid()
        if (name === 'stage' && data.stage === 'reflect' &&
            ['audit','audit_rejected','audit_invalid'].includes(data.detail)) data.stage = data.detail
        onEvent(name, data)
        if (name === 'delta' && typeof window !== 'undefined' &&
            !window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
          if (!paintUntil) paintUntil = performance.now() + 600
          if (performance.now() < paintUntil) await new Promise(resolve => setTimeout(resolve, 32))
        }
      }
    }
  } finally {
    await reader.cancel().catch(() => {})
  }
}
// Interactive callers should see the wait, not silently sleep and retry a user action.
export function quotaError(value) {
  const seconds = /^\d{1,5}$/.test(value || '') ? Math.max(1, Number(value)) : 2
  return Object.assign(Error('本次请求已限流，请等待 '+seconds+' 秒后手动重试。'),
    {status:429, retrySeconds:seconds})
}
