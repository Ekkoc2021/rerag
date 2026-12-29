<script setup lang="ts">
import { computed, ref, onMounted } from 'vue'
import { Lightbulb, Search, Check, Minus, FileText } from '@lucide/vue'
import { useTask, notify } from '../api'
import {
  causes,
  evidencePool,
  keyOf,
  reasons,
  type Detail,
  type Cause,
  type Mark,
  type Passage,
} from '../feedback'
import { time, spaceName } from '../domain'
import Modal from './Modal.vue'
import Progress from './Progress.vue'
const props = defineProps<{ id: string }>()
const emit = defineEmits<{ close: []; saved: [] }>()
const { request, run, busy, error } = useTask()
const detail = ref<Detail>()
const query = ref(''),
  doc = ref(''),
  question = ref(''),
  answer = ref(''),
  terms = ref(''),
  refuse = ref(''),
  analysis = ref('')
const cause = ref<Cause>('OTHER')
const checked = ref(false),
  pair = ref(false)
const marks = ref<Record<string, Mark>>({})
const evidence = computed(() => (detail.value ? evidencePool(detail.value) : []))
const validPair = computed(
  () =>
    !!detail.value?.replay?.answer &&
    !detail.value.positive &&
    question.value === detail.value.question &&
    !refuse.value,
)
function load() {
  run(async () => {
    const item = await request<Detail>('improvement/case?id=' + encodeURIComponent(props.id))
    detail.value = item
    cause.value = item.label?.cause || item.hint.cause
    question.value = item.label?.question || item.replay?.rewrite || item.question
    answer.value = item.label?.answer ?? item.suggestion ?? ''
    analysis.value = item.label?.analysis ?? ''
    terms.value = item.label?.terms.join('，') || ''
    refuse.value = item.label?.refuse || ''
    pair.value = item.label?.pair || false
    for (const mark of item.label?.marks ?? []) marks.value[keyOf(mark)] = mark
  })
}
onMounted(load)
function toggle(p: Passage, relevant: boolean) {
  const id = keyOf(p)
  if (marks.value[id]?.relevant === relevant) delete marks.value[id]
  else marks.value[id] = { chunk: p.chunk, version: p.version, relevant, phrase: '' }
}
function search() {
  const item = detail.value!
  run(async () => {
    const hits = await request<Passage[]>('improvement/search', {
      body: { id: props.id, updated: item.updated, query: query.value, document: doc.value.trim() || null },
    })
    item.supplement = hits
    for (const key of Object.keys(marks.value))
      if (!evidence.value.some((p) => keyOf(p) === key)) delete marks.value[key]
    notify(hits.length ? '已更新补查证据，请在下方选择' : '没有匹配的补查证据')
  })
}
const validation = computed(() => {
  if (!question.value.trim() || !analysis.value.trim()) return '请补充独立问题与核查说明'
  if (refuse.value) return ''
  const positives = Object.values(marks.value).filter((m) => m.relevant)
  if (!positives.length) return '请先标记至少一个正例'
  const docs = positives.map((m) => m.chunk.split(':')[0])
  if (new Set(docs).size !== docs.length) return '每篇文档请选择一个关键片段'
  for (const m of positives) {
    const hit = evidence.value.find((h) => keyOf(m) === keyOf(h))
    if (!hit || m.phrase.trim().length < 4 || !hit.text.includes(m.phrase.trim()))
      return '请为每个正例填写至少四个字符的原文摘录'
  }
  if (!answer.value.trim() || !keywords().length || keywords().some((t) => !answer.value.includes(t)))
    return '请填写标准答案，必含词应出现在答案中'
  return ''
})
const keywords = () =>
  terms.value
    .split(/[,，]/)
    .map((t) => t.trim())
    .filter(Boolean)
function save() {
  const item = detail.value!
  if (validation.value || !checked.value) return
  run(async () => {
    await request('improvement/labels', {
      body: {
        id: item.id,
        updated: item.updated,
        previous: item.revision,
        cause: cause.value,
        question: question.value,
        analysis: analysis.value,
        answer: refuse.value ? '' : answer.value,
        refuse: refuse.value || null,
        terms: refuse.value ? [] : keywords(),
        marks: refuse.value ? [] : Object.values(marks.value),
        pair: validPair.value && pair.value,
        reviewed: checked.value,
      },
    })
    notify('已复核，可在标注与数据集中选用')
    emit('saved')
  })
}
</script>
<template>
  <Modal title="复盘与标注" wide :busy="busy" @close="emit('close')">
    <Progress v-if="!detail" v-bind="{ busy, error }" @retry="load" />
    <template v-if="detail">
      <small
        >{{ detail.spaces.map(spaceName).join('、') }} · {{ time(detail.asOf) }} · {{ detail.ms }} ms ·
        {{ detail.cached ? '缓存命中' : '实时问答' }} · {{ detail.degraded ? '已降级' : '未降级' }}</small
      >
      <h3 class="question">{{ detail.question }}</h3>
      <div class="paper">
        <strong>原回答</strong>
        <p>{{ detail.replay?.answer || detail.refusal || '历史记录未保存回答快照' }}</p>
        <small
          >{{ detail.positive ? '有帮助' : '需改进' }} · {{ detail.reason ? reasons[detail.reason] : '' }}
          {{ detail.note || '未填写意见' }}</small
        >
        <p v-if="detail.suggestion">建议答案 · {{ detail.suggestion }}</p>
      </div>
      <div class="finding">
        <Lightbulb />
        <div>
          <b>归因建议 · {{ causes[detail.hint.cause] }}</b>
          <p>{{ detail.hint.reason }}。{{ detail.hint.action }}</p>
        </div>
      </div>
      <details class="trace">
        <summary>
          作答轨迹 · {{ detail.replay?.searches.length ?? 0 }} 次检索 ·
          {{ detail.replay?.citations.length ?? 0 }} 条引用
        </summary>
        <small>轨迹 {{ detail.id }} · 业务维度 {{ JSON.stringify(detail.dimensions) }}</small>
        <template v-if="detail.replay">
          <p>
            {{ detail.replay.variant }} · {{ detail.replay.model }} · {{ detail.replay.prompt }}
            {{ detail.replay.rolloutTag }}
          </p>
          <p v-if="detail.replay.rewrite">改写 · {{ detail.replay.rewrite }}</p>
          <p>{{ detail.replay.steps.join(' → ') }}</p>
          <div v-for="(s, i) in detail.replay.searches" :key="i">
            <strong>第 {{ i + 1 }} 次 · {{ s.query }}</strong>
            <ol>
              <li v-for="h in s.hits" :key="keyOf(h)">{{ h.anchor }} · {{ h.text.slice(0, 90) }}</li>
            </ol>
          </div>
          <p v-if="detail.cached">缓存命中，没有本次检索排序。</p>
          <p v-for="(c, i) in detail.replay.citations" :key="i">
            [{{ i + 1 }}] {{ c.anchor }} · {{ c.text }}
          </p>
        </template>
        <p v-else>没有作答快照，不用当前检索替代原始记录。</p>
      </details>
      <p v-if="!detail.reuse" class="hint">
        用户没有授权复用。可在收件箱登记处理意见，不能转成训练或评测数据。
      </p>
      <div class="editor-grid" v-else>
        <div>
          <h3><FileText /> 标注证据</h3>
          <small>选择支持答案的正例和容易混淆的负例。点击已选按钮可取消。显示每次检索前十条的摘录。</small>
          <form class="supplement" @submit.prevent="search">
            <input
              required
              maxlength="500"
              v-model="query"
              placeholder="输入关键词，补查缺失证据"
              aria-label="补查关键词"
            />
            <input v-model="doc" placeholder="文档 ID（选填）" aria-label="限定文档" />
            <button :disabled="busy"><Search />补查</button>
          </form>
          <small>补查保留原有授权、维度和生效时间，重新搜索会替换上次补查。</small>
          <div class="passages">
            <article v-for="p in evidence" :key="keyOf(p)" :class="{ marked: marks[keyOf(p)] }">
              <small
                >{{ detail.supplement.some((s) => keyOf(s) === keyOf(p)) ? '补查' : '现场' }} ·
                {{ p.chunk.split(':')[0] }} @{{ p.version }} · {{ p.anchor }}</small
              >
              <p>{{ p.text }}</p>
              <div class="actions">
                <button :aria-pressed="marks[keyOf(p)]?.relevant === true" @click="toggle(p, true)">
                  <Check />正例
                </button>
                <button :aria-pressed="marks[keyOf(p)]?.relevant === false" @click="toggle(p, false)">
                  <Minus />负例
                </button>
              </div>
              <label v-if="marks[keyOf(p)]?.relevant"
                >关键原文<input
                  v-model="marks[keyOf(p)].phrase"
                  maxlength="500"
                  placeholder="从上方复制一句原文"
              /></label>
            </article>
          </div>
        </div>
        <form @submit.prevent="save" class="supervision">
          <h3>人工复核 · 第 {{ detail.revision + 1 }} 版</h3>
          <label
            >根因<select v-model="cause">
              <option v-for="(label, id) in causes" :value="id" :key="id">{{ label }}</option>
            </select></label
          >
          <label
            >核查说明<textarea
              v-model="analysis"
              maxlength="600"
              required
              rows="2"
              placeholder="核实了哪些证据，问题出在哪一步？"
            ></textarea>
          </label>
          <label>独立问题<textarea v-model="question" maxlength="2000" rows="2" required></textarea></label>
          <label
            >期望行为<select v-model="refuse">
              <option value="">给出答案</option>
              <option value="NO_EVIDENCE">缺少证据，拒答</option>
              <option value="CONFLICT">证据冲突，拒答</option>
              <option value="OUT_OF_SCOPE">范围外，拒答</option>
            </select></label
          >
          <template v-if="!refuse">
            <label
              >标准答案<textarea
                v-model="answer"
                maxlength="2000"
                rows="3"
                placeholder="独立核实，不直接采信用户建议"
              ></textarea>
            </label>
            <label>答案必含词<input v-model="terms" placeholder="多个词用逗号分隔" /></label>
            <label class="tick" v-if="validPair"
              ><input type="checkbox" v-model="pair" />标准答案优于同题原回答，纳入 DPO 偏好对</label
            >
          </template>
          <p v-else class="hint">仅纳入拒答评测，不保存已选证据和训练对。</p>
          <label class="tick"
            ><input type="checkbox" v-model="checked" />已核实出处、标注和隐私，可入样本池</label
          >
          <small v-if="validation">{{ validation }}</small>
          <button class="primary" :disabled="busy || !checked || !!validation">确认标注</button>
          <p v-if="error" role="alert" class="danger">{{ error }}</p>
        </form>
      </div>
    </template>
  </Modal>
</template>
<style scoped>
.question {
  font-size: 18px;
  margin: 0;
}
.paper,
.finding,
.passages article {
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: 13px;
  margin: 0;
}
.finding {
  display: flex;
  gap: 12px;
  color: #354bb3;
  background: linear-gradient(120deg, #eff3ff, #f6f9ff);
  border: none;
}
.finding svg {
  flex: none;
}
.trace {
  overflow-wrap: anywhere;
}
.trace li {
  margin: 8px 0;
  line-height: 1.7;
}
.editor-grid {
  display: grid;
  grid-template-columns: 1.15fr 1fr;
  gap: 22px;
  margin-top: 6px;
}
.editor-grid > * {
  min-width: 0;
}
.editor-grid h3 {
  margin-bottom: 10px;
  display: flex;
  align-items: center;
  gap: 6px;
}
.supplement {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 8px;
  margin: 15px 0 6px;
}
.supplement input:first-child {
  grid-column: 1/-1;
}
.supervision {
  display: grid;
  gap: 13px;
  align-content: start;
}
.passages {
  max-height: 570px;
  overflow: auto;
  padding-right: 4px;
}
.passages article {
  margin-top: 12px;
}
.passages article.marked {
  border-color: #8596fa;
  background: #f8faff;
}
.passages button[aria-pressed='true'] {
  background: var(--light);
  color: var(--brand);
  border-color: #8fa3ff;
}
.passages p,
.paper p,
.finding p {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  font-size: 14px;
  line-height: 1.75;
  margin: 7px 0;
}
.tick {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  line-height: 1.6;
}
.tick input {
  width: auto;
  flex: none;
}
@media (max-width: 740px) {
  .editor-grid {
    grid-template-columns: 1fr;
  }
  .passages {
    max-height: 350px;
  }
}
</style>
