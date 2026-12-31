<script setup lang="ts">
import { ref, computed, onMounted, onScopeDispose, watch } from 'vue'
import { Play, ThumbsUp, ThumbsDown, Plus, ArrowUpRight, Sparkles, Square, RotateCcw } from '@lucide/vue'
import { notify, useTask, user, improvementEnabled, liveEnabled, api } from '../api'
import { dimensions, spaceName, time } from '../domain'
import type { Answer, Experiment, Entry, Trace } from '../model'
import Modal from '../components/Modal.vue'
import Progress from '../components/Progress.vue'
import { strategies, expansions, answerHeaders, type Published, type Retrieval } from '../agents'
import { reasons } from '../feedback'
import {
  readLive,
  recoverLive,
  resumeHeaders,
  stageLabel,
  modes as intensity,
  summary,
  type Stats,
  type Mode as Depth,
} from '../../../rerag-app/rerag-boot/src/main/resources/static/live.js'
const attemptLabels: Record<string, string> = {
  OK: '已完成',
  LENGTH: '长度触顶',
  DEADLINE: '时间触顶',
  HEADERS_TIMEOUT: '连接等待超时',
  IDLE: '分片停滞',
  PROTOCOL: '响应格式异常',
  PROVIDER: '服务异常',
  INTERRUPTED: '分片中断',
  MISSING_USAGE: '未返回用量',
  TRANSPORT: '连接异常',
  UNAVAILABLE: '备用不可用',
}
const depth = ref<Depth>('FAST')
const stage = ref('')
const elapsed = ref(0)
const partial = ref('')
const liveStats = ref<Stats>()
let streamId = ''
let abort: AbortController | undefined
function stop() {
  if (streamId) void api('answers/cancel', { body: { id: streamId } }).catch(() => {})
  abort?.abort()
}
onScopeDispose(stop)
const reason = ref(''),
  suggestion = ref(''),
  reuse = ref(false)
const agents = ref<Published[]>([])
const agent = ref('')
const answeredBy = ref('')
const selection = computed(() => agents.value.find((item) => item.ref === agent.value))
const modes = { answers: '正式问答', rank: '四路检索', experiment: '策略实验', diagnose: '链路诊断' }
type Mode = keyof typeof modes
const mode = ref<Mode>('answers')
const question = ref('')
const editor = ref<HTMLTextAreaElement>()
const examples: Record<string, string> = {
  course: '按基础篇，HyDE 用什么内容做向量检索？',
  retail: '北区营业厅办青芽，每月含税多少钱？',
  care: '在营业厅开通青芽后哪天生效，账单能不能要纸质的？',
}
const suggestions = computed(
  () => user.value?.access.spaces.filter((id) => Object.hasOwn(examples, id)) ?? [],
)
function useExample(id: string) {
  question.value = examples[id]
  editor.value?.focus()
}
const dims = ref('')
const asOf = ref('')
const strategy = ref<Retrieval['strategy']>('RERAG')
const expansion = ref<Retrieval['expansion']>('NONE')
const backend = ref<Retrieval['backend']>('ELASTICSEARCH')
watch(strategy, (s) => {
  if (s === 'NAIVE' && backend.value.startsWith('GRAPH_')) backend.value = 'ELASTICSEARCH'
})
const generate = ref(true)
const note = ref('')
const trace = ref<Trace>()
const answer = ref<Answer>()
const report = ref<Experiment>()
const thread = ref(new URLSearchParams(location.hash.split('?')[1] || '').get('thread') || '')
const messages = ref<Entry[]>([])
const { busy, error, request, run } = useTask()
const comparison: Record<'lexical' | 'dense' | 'fused' | 'ranked', string> = {
  lexical: '关键词',
  dense: '语义向量',
  fused: '融合排序',
  ranked: '重排结果',
}
const lastTrace = ref('')
const retryKey = ref<{ signature: string; id: string }>()
const body = computed(() => ({
  question: question.value.trim(),
  dimensions: dimensions(dims.value),
  asOf: asOf.value ? new Date(asOf.value).toISOString() : undefined,
}))
function clear() {
  answer.value = undefined
  liveStats.value = undefined
  report.value = undefined
  note.value = ''
  lastTrace.value = ''
}
function newThread() {
  thread.value = ''
  messages.value = []
  question.value = ''
  retryKey.value = undefined
  clear()
  history.replaceState(null, '', '#studio')
}
async function restore() {
  const result = await request<{ messages: Entry[]; truncated: boolean }>(
    'conversations/' + thread.value + '/messages',
  )
  messages.value = result.messages
  if (result.truncated) notify('会话过长，本页仅显示服务端返回的部分记录')
}
onMounted(() => {
  if (thread.value) {
    if (!/^[\w-]+$/.test(thread.value)) {
      newThread()
      return
    }
  }
  run(async () => {
    if (thread.value) await restore()
    agents.value = await request<Published[]>('agents')
  })
})
async function ask() {
  const input = body.value
  if (!thread.value) {
    const room = await request<{ conversationId: string }>('conversations', {
      body: { title: input.question.slice(0, 60) },
    })
    thread.value = room.conversationId
    history.replaceState(null, '', '#studio?thread=' + thread.value)
  }
  const headers =
    agent.value === 'rolloutTag'
      ? { 'X-Rerag-Rollout': 'feedback' }
      : answerHeaders(agent.value, {
          strategy: strategy.value,
          expansion: expansion.value,
          backend: backend.value,
        })
  const signature = JSON.stringify([input, headers, thread.value, depth.value])
  if (retryKey.value?.signature !== signature) retryKey.value = { signature, id: crypto.randomUUID() }
  const payload = { ...input, conversationId: thread.value, requestId: retryKey.value.id }
  const response = liveEnabled.value
    ? await streamAnswer(headers, payload)
    : await request<Answer>('answers', { headers, body: payload })
  if (!response) return
  reason.value = ''
  suggestion.value = ''
  reuse.value = false
  note.value = ''
  answeredBy.value = agent.value === 'rolloutTag' ? '反馈优化通道' : agent.value
  answer.value = response
  lastTrace.value = response.traceId || ''
  retryKey.value = undefined
  await restore()
}
async function streamAnswer(headers: Record<string, string>, payload: object) {
  const guard = new AbortController()
  abort = guard
  stage.value = '正在连接'
  partial.value = ''
  elapsed.value = 0
  try {
    const selected = depth.value
    const result = await recoverLive<Answer>(
      payload,
      guard.signal,
      (event, cursor) =>
        request<{ answer: Answer; stats: Stats }>('answers/stream', {
          headers: { ...headers, ...resumeHeaders(cursor), Accept: 'text/event-stream', 'X-Rerag-Mode': selected },
          body: payload,
          signal: guard.signal,
          stream: (response) => readLive<Answer>(response, event, cursor),
        }),
      (name, data) => {
        if (data.stage === 'recovering') streamId = ''
        if (name === 'open') streamId = data.id
        if (name === 'stage') stage.value = stageLabel[data.stage]
        if (name === 'delta') partial.value += data.text
        if (name === 'ping' || name === 'stage') elapsed.value = data.ms
      },
    )
    liveStats.value = result.stats
    return result.answer
  } catch (e) {
    if (!guard.signal.aborted) throw e
    notify('已停止显示，已提交的回答可从历史会话查看')
  } finally {
    streamId = ''
    stage.value = ''
    abort = undefined
  }
}
const execute = () =>
  run(async () => {
    clear()
    if (!question.value.trim()) throw Error('请先填写问题')
    if (mode.value === 'answers') return ask()
    const params =
      mode.value === 'experiment'
        ? '?' +
          new URLSearchParams({
            strategy: strategy.value,
            expansion: expansion.value,
            generate: String(generate.value),
          })
        : ''
    report.value = await request<Experiment>('lab/' + mode.value + params, { body: body.value })
    answer.value = report.value.response
  })
const viewTrace = (id: string) =>
  run(async () => {
    trace.value = await request<Trace>('traces/' + id)
  })
function feedback(positive: boolean) {
  run(async () => {
    await request('lab/feedback', {
      body: {
        traceId: lastTrace.value,
        positive,
        note: note.value.trim(),
        reason: positive ? null : reason.value || null,
        suggestion: positive ? '' : suggestion.value.trim(),
        reuse: reuse.value,
      },
    })
    notify('反馈已保存')
    note.value = ''
  })
}
</script>
<template>
  <div class="studio">
    <form class="panel studio-form" @submit.prevent="execute">
      <h2>测试配置</h2>
      <fieldset :disabled="busy">
        <label
          >运行模式<select v-model="mode" @change="clear">
            <option v-for="(label, id) in modes" :key="id" :value="id">{{ label }}</option>
          </select></label
        >
        <label
          >问题<textarea
            ref="editor"
            rows="3"
            required
            maxlength="2000"
            v-model="question"
            placeholder="输入希望知识库回答的问题"
          ></textarea>
        </label>
        <label v-if="mode === 'answers'"
          >智能体<select v-model="agent">
            <option value="">手动配置</option>
            <option v-if="improvementEnabled" value="rolloutTag">反馈优化通道 · 按发布策略分流</option>
            <option v-for="item in agents" :key="item.ref" :value="item.ref">
              {{ item.name }} · {{ item.ref }}
            </option>
          </select></label
        >
        <small v-if="selection && mode === 'answers'"
          >{{ selection.retrieval.strategy }} · {{ selection.retrieval.expansion }} ·
          {{ selection.retrieval.backend }}</small
        >
        <template v-if="(mode === 'answers' && !agent) || mode === 'experiment'">
          <div class="fields">
            <label
              >问答策略<select v-model="strategy">
                <option v-for="s in strategies" :key="s">
                  {{ s }}
                </option>
              </select></label
            >
            <label
              >查询扩展<select v-model="expansion">
                <option v-for="s in expansions" :key="s">
                  {{ s }}
                </option>
              </select></label
            >
          </div>
          <label v-if="mode === 'answers'"
            >检索后端<select v-model="backend">
              <option value="ELASTICSEARCH">Elasticsearch</option>
              <option value="MILVUS">Milvus</option>
              <option :disabled="strategy === 'NAIVE'" value="GRAPH_LOCAL">图谱 · 局部多跳</option>
              <option :disabled="strategy === 'NAIVE'" value="GRAPH_GLOBAL">图谱 · 全局社群</option>
            </select></label
          >
          <label v-else class="check"><input v-model="generate" type="checkbox" />生成答案</label></template
        >
        <div v-if="liveEnabled && mode === 'answers'" class="depth-box">
          <span><Sparkles />回答模式</span>
          <div class="depth-switch" role="group" aria-label="思考模式">
            <button
              v-for="(label, value) in intensity"
              :key="value"
              type="button"
              :aria-pressed="depth === value"
              @click="depth = value"
            >
              {{ label }}
            </button>
          </div>
          <small>{{
            depth === 'FAST'
              ? '核验引用后即时呈现'
              : '增强生成推理 · 单次生成上限 ' +
                (depth === 'DEEP' ? '2560' : '3072') +
                ' token，受模型配置限制'
          }}</small>
        </div>
        <details class="scope-fields" :open="Boolean(dims || asOf)">
          <summary>业务维度与生效时间</summary>
          <label>业务维度 JSON<input v-model="dims" placeholder='{"region":"north"}' /></label>
          <label>资料生效时间<input type="datetime-local" v-model="asOf" /></label>
        </details>
        <button class="primary full">
          <Play />{{
            busy ? '执行中…' : mode === 'answers' ? (thread ? '继续提问' : '发起问答') : '运行测试'
          }}
        </button>
      </fieldset>
      <p class="hint">可检索范围 · {{ user?.access.spaces.map(spaceName).join('、') }}</p>
    </form>
    <section class="panel">
      <div class="panel-title">
        <h2>{{ modes[mode] }}</h2>
        <button v-if="mode === 'answers'" @click="newThread" :disabled="busy"><Plus />新会话</button>
      </div>
      <div class="stream-progress" v-if="stage">
        <div>
          <Sparkles /><strong role="status">{{ stage }}</strong>
          <small>{{ (elapsed / 1000).toFixed(1) }} s</small>
          <button @click="stop"><Square />停止生成</button>
        </div>
        <p v-if="partial" class="prose">{{ partial }}</p>
      </div>
      <Progress v-bind="{ busy: busy && !stage, error }" action="关闭提示" @retry="error = ''" />
      <details v-if="mode === 'answers' && messages.length" :open="!answer">
        <summary>当前会话 · {{ messages.length }} 条消息</summary>
        <div class="messages">
          <article v-for="entry in messages" :key="entry.messageId">
            <b>{{ entry.role === 'USER' ? '提问' : '回答' }}</b> · {{ time(entry.createdAt) }}
            <button
              v-if="entry.traceId && entry.role !== 'USER'"
              class="link"
              :disabled="busy"
              @click="viewTrace(entry.traceId)"
            >
              轨迹
            </button>
            <p class="prose">{{ entry.content }}</p>
          </article>
        </div>
      </details>
      <div
        v-if="!busy && !report && !answer && (mode !== 'answers' || !messages.length)"
        class="empty hero-empty"
      >
        <img :src="'../mark.svg'" width="76" alt="" />
        <b>{{ question.trim() ? '准备就绪' : '从一个问题开始' }}</b>
        <span>选择运行模式，输入问题后查看回答与检索依据。</span>
        <div class="sample-list" v-if="!question.trim()">
          <button type="button" v-for="id in suggestions" :key="id" @click="useExample(id)">
            <span>{{ examples[id] }}</span
            ><ArrowUpRight />
          </button>
        </div>
      </div>
      <article v-if="answer">
        <div class="tags">
          <span v-if="mode === 'answers' && answeredBy" class="chip">{{ answeredBy }}</span>
          <span class="badge" :class="answer.outcome">{{ answer.answer ? '已回答' : '已拒答' }}</span
          ><span class="chip">{{ answer.rounds }} 轮</span
          ><span v-if="answer.cached" class="chip">命中缓存</span
          ><span v-if="answer.degraded" class="badge FAILED">已降级</span>
          <button v-if="lastTrace" :disabled="busy" class="link" @click="viewTrace(lastTrace)">
            查看轨迹
          </button>
        </div>
        <div v-if="liveStats" class="receipt">
          <div>
            <strong>{{ summary(liveStats) }}</strong>
            <small
              >已记录输入 {{ liveStats.inputTokens }} · 推理
              {{
                liveStats.missingReceipt && !liveStats.reasoningTokens
                  ? '待核对'
                  : liveStats.reasoningTokens + ' token'
              }}
              · {{ liveStats.providerChunks }} 个模型分片 · 总计
              {{ (liveStats.elapsedMs / 1000).toFixed(2) }} s</small
            >
          </div>
          <button :disabled="busy || !question.trim()" @click="execute"><RotateCcw />重新生成</button>
        </div>
        <details v-if="liveStats?.attempts?.length" class="attempts">
          <summary>生成明细 · {{ liveStats.attempts.length }} 次调用</summary>
          <div v-for="(attempt, index) in liveStats.attempts" :key="index">
            <b>{{ attempt.route === 'BACKUP' ? '备用模型' : intensity[attempt.route as Depth] }}</b>
            <span
              >{{ attemptLabels[attempt.result] ?? '调用失败' }} ·
              {{ (attempt.ms / 1000).toFixed(2) }} s</span
            >
            <span>输入 {{ attempt.input ?? '—' }} · 输出 {{ attempt.output ?? '—' }}</span>
            <strong v-if="!attempt.complete">回执不全</strong>
          </div>
        </details>
        <p class="prose">
          {{ answer.answer || answer.refusalDetail || answer.refusalReason || '当前证据不足' }}
        </p>
        <details v-for="(c, i) in answer.citations" :key="c.chunkId">
          <summary>引用 {{ i + 1 }} · {{ c.sourceAnchor }} · v{{ c.documentVersion }}</summary>
          <small>{{ c.chunkId }}</small>
          <pre>{{ c.text }}</pre>
        </details>
        <form v-if="lastTrace" @submit.prevent>
          <label
            >回答反馈<input v-model="note" maxlength="600" placeholder="说明问题或改进建议（选填）"
          /></label>
          <details v-if="improvementEnabled">
            <summary>标记原因与建议答案</summary>
            <label
              >主要问题<select v-model="reason">
                <option value="">未选择</option>
                <option v-for="(title, id) in reasons" :key="id" :value="id">{{ title }}</option>
              </select></label
            >
            <label
              >建议答案<textarea
                rows="3"
                maxlength="2000"
                v-model="suggestion"
                placeholder="仅在选择需改进时提交，勿填个人信息"
              ></textarea>
            </label>
          </details>
          <label v-if="improvementEnabled" class="check"
            ><input type="checkbox" v-model="reuse" />允许脱敏复核后用于评测和训练</label
          >
          <div class="actions">
            <button :disabled="busy" @click="feedback(true)"><ThumbsUp />有帮助</button
            ><button :disabled="busy" @click="feedback(false)"><ThumbsDown />需改进</button>
          </div>
        </form>
      </article>
      <template v-if="report">
        <small>实验编号 · {{ report.runId }}</small>
        <template v-if="report.rankings">
          <p>
            向量{{ report.rankings.vectorAvailable ? '可用' : '不可用' }} · 重排
            {{ report.rankings.rerankStatus }}
          </p>
          <div class="fields">
            <article v-for="(label, key) in comparison" :key="key" class="record">
              <h3>{{ label }} · {{ report.rankings[key].length }}</h3>
              <details v-for="(hit, i) in report.rankings[key]" :key="hit.chunkId">
                <summary>{{ i + 1 }}. {{ hit.sourceAnchor }}</summary>
                <small>{{ hit.chunkId }}</small>
                <pre>{{ hit.text }}</pre>
              </details>
            </article>
          </div></template
        >
        <details v-for="hit in report.hits" :key="hit.chunkId">
          <summary>{{ hit.sourceAnchor }}</summary>
          <pre>{{ hit.text }}</pre>
        </details>
        <details v-if="report.decisions || report.diagnostic" open>
          <summary>执行记录</summary>
          <pre>{{ JSON.stringify(report.diagnostic || report.decisions, null, 2) }}</pre>
        </details></template
      >
    </section>
  </div>
  <Modal v-if="trace" title="问答轨迹" @close="trace = undefined">
    <p>{{ trace.question }}</p>
    <small>{{ trace.traceId }}</small>
    <dl>
      <dt>检索范围</dt>
      <dd>{{ trace.knowledgeSpaces.map(spaceName).join('、') }}</dd>
      <dt>创建时间</dt>
      <dd>{{ time(trace.createdAt) }}</dd>
      <dt>回答状态</dt>
      <dd>{{ trace.outcome }}</dd>
      <dt>耗时</dt>
      <dd>{{ trace.durationMillis }} ms</dd>
      <dt>引用数</dt>
      <dd>{{ trace.citationCount }}</dd>
      <dt>推理轮次</dt>
      <dd>{{ trace.rounds }}</dd>
      <dt>命中缓存</dt>
      <dd>{{ trace.cached ? '是' : '否' }}</dd>
      <dt>上下文策略</dt>
      <dd>{{ trace.contextStrategy || '—' }}</dd>
      <dt>改写结果</dt>
      <dd>{{ trace.rewrittenQuestion || '—' }}</dd>
    </dl>
  </Modal>
</template>
<style scoped>
.studio-form fieldset {
  gap: 14px;
}
.studio-form h2 {
  margin-bottom: 0;
}
.scope-fields {
  padding: 3px 0 12px;
}
.scope-fields label + label {
  margin-top: 12px;
}
.sample-list button svg {
  background: none;
  padding: 0;
}

.hero-empty {
  min-height: 410px;
  background: radial-gradient(ellipse closest-side, #edf3ffbb, transparent);
}
.hero-empty img {
  margin-bottom: 8px;
  filter: drop-shadow(0 6px 6px #465fe529);
}
.sample-list {
  display: grid;
  gap: 8px;
  margin-top: 16px;
}
.sample-list button {
  white-space: normal;
  text-align: left;
  justify-content: space-between;
  font-weight: 400;
  color: #415376;
  border-color: var(--line);
  font-size: 13px;
}
.sample-list button:hover {
  color: var(--brand);
  border-color: #afbbfa;
}
.sample-list svg {
  width: 16px;
  height: 16px;
  color: var(--brand);
}
.attempts {
  font-size: 12px;
  color: #485e89;
  margin: 8px 0 14px;
}
.attempts summary {
  cursor: pointer;
  color: #3454ba;
}
.attempts div {
  display: flex;
  gap: 8px 14px;
  flex-wrap: wrap;
  padding: 9px 0;
  border-bottom: 1px solid #edf1f8;
}
.attempts strong {
  color: #975010;
}
</style>

<style scoped>
.depth-box {
  display: grid;
  gap: 8px;
}
.depth-box > span,
.stream-progress > div,
.receipt {
  display: flex;
  align-items: center;
  gap: 8px;
}
.depth-box > span {
  font-weight: 600;
  color: #445371;
}
.depth-box svg,
.stream-progress > div > svg {
  color: #6655d2;
}
.depth-switch {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  padding: 4px;
  background: #eef1fa;
  border-radius: 12px;
}
.depth-switch button {
  min-width: 0;
  border: 1px solid transparent;
  background: transparent;
  padding: 6px 1px;
  font-size: 12px;
  color: #5d6885;
  border-radius: 9px;
}
.depth-switch button[aria-pressed='true'] {
  background: #fff;
  box-shadow: 0 2px 6px #4356991a;
  border-color: #e3e6fb;
  color: #493cc0;
}
.depth-box small,
.receipt small {
  display: block;
  color: #68758b;
  font-size: 12px;
}
.receipt,
.stream-progress {
  border: 1px solid #e0e4fc;
  background: linear-gradient(115deg, #f2f6ff, #f9f7ff);
  color: #414bad;
  padding: 14px;
  border-radius: 13px;
  margin: 14px 0;
  font-size: 13px;
}
.receipt,
.stream-progress > div {
  flex-wrap: wrap;
}
.receipt button,
.stream-progress button {
  margin-left: auto;
  font-size: 12px;
  background: #fff;
}
.stream-progress::after {
  content: '';
  display: block;
  margin-top: 12px;
  height: 3px;
  border-radius: 6px;
  background: linear-gradient(90deg, #e6e6fb, #7162e0, #e6e6fb);
  background-size: 200%;
  animation: flow 2.4s infinite linear;
}
@keyframes flow {
  to {
    background-position: 200%;
  }
}
@media (prefers-reduced-motion: reduce) {
  .stream-progress::after {
    animation: none;
  }
}
.attempts {
  font-size: 12px;
  color: #485e89;
  margin: 8px 0 14px;
}
.attempts summary {
  cursor: pointer;
  color: #3454ba;
}
.attempts div {
  display: flex;
  gap: 8px 14px;
  flex-wrap: wrap;
  padding: 9px 0;
  border-bottom: 1px solid #edf1f8;
}
.attempts strong {
  color: #975010;
}
</style>
