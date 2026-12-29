<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { Network, Search, Layers, Trash2 } from '@lucide/vue'
import { useTask, user, notify } from '../api'
import { dimensions, spaceName } from '../domain'
import Modal from '../components/Modal.vue'
import type { Doc, Answer } from '../model'

interface Edge {
  fact: { subject: string; relation: string; object: string; quote: string }
  anchor: string
  chunk: string
  version: number
}
interface Result {
  revision: number
  epoch: number
  graph: {
    nodes: number
    relations: number
    seeds: string[]
    path: { hop: number; edge: Edge }[]
    communities: { topic: string; entities: string[]; report: Edge[] }[]
    selected: string[]
  }
  evidence: { chunkId: string; sourceAnchor: string; text: string }[]
}
interface Source {
  document: string
  space: string
  version: number
  relations: number
  extractor: string
  revision: number
}
const { busy, run, request, error } = useTask()
const access = user.value!.access
const spaces = access.publicationSpaces.filter((s) => access.spaces.includes(s))
const canBuild = access.permissions.includes('PUBLISH') && spaces.length > 0
const space = ref(spaces[0] ?? '')
const docs = ref<Doc[]>([])
const docId = ref('')
const registry = ref<{ revision: number; documents: Source[] }>()
const selected = computed(() => docs.value.find((d) => d.documentId === docId.value))
const mode = ref('AUTO')
const buildInfo = ref('')
const removing = ref<Source>()
const question = ref('')
const dims = ref('')
const date = ref('')
const global = ref(false)
const hops = ref(3)
const result = ref<Result>()
const answer = ref<Answer>()
const active = ref<Edge>()
const focus = ref('')
const key = (s: string) => s.normalize('NFKC').trim().replace(/\s+/g, ' ').toLowerCase()
const neighborhood = computed(() => {
  const view = result.value?.graph
  if (!view || !focus.value) return []
  const edges = global.value ? view.communities.flatMap((c) => c.report) : view.path.map((p) => p.edge)
  const adjacent = new Map<string, { edge: Edge; neighbor: string; outgoing: boolean }>()
  for (const edge of edges) {
    const { subject, object, relation } = edge.fact
    const outgoing = key(subject) === key(focus.value)
    if (!outgoing && key(object) !== key(focus.value)) continue
    const neighbor = outgoing ? object : subject
    adjacent.set(JSON.stringify([edge.chunk, subject, relation, object]), { edge, neighbor, outgoing })
  }
  return Array.from(adjacent.values())
})
function inspect(edge: Edge, entity = edge.fact.subject) {
  active.value = edge
  focus.value = entity
}
function clear() {
  focus.value = ''
  active.value = undefined
  answer.value = undefined
  result.value = undefined
}
watch([question, dims, date, hops, global], clear)
async function refresh() {
  registry.value = undefined
  docs.value = []
  const catalog = await request<{ documents: Doc[] }>('knowledge-bases/' + space.value + '/documents')
  docs.value = catalog.documents
  if (!selected.value) docId.value = docs.value[0]?.documentId ?? ''
  registry.value = await request('graph/documents')
}
onMounted(() => {
  if (canBuild) run(refresh)
})
function build() {
  run(async () => {
    if (!selected.value || !registry.value) return
    buildInfo.value = ''
    clear()
    const saved = await request<{ relations: number; calls: number; rejected: number; chunks: number }>(
      'graph/build',
      {
        body: {
          document: docId.value,
          version: selected.value.version,
          space: space.value,
          mode: mode.value,
          revision: registry.value.revision,
        },
      },
    )
    buildInfo.value = `${saved.chunks} 个切片 · ${saved.relations} 条关系 · ${saved.calls} 次抽取调用 · 过滤 ${saved.rejected} 条`
    notify('图谱已更新')
    await refresh()
  })
}
function remove() {
  run(async () => {
    const item = removing.value
    if (!item || !registry.value) return
    await request('graph/remove', {
      body: {
        document: item.document,
        version: item.version,
        space: item.space,
        mode: item.extractor,
        revision: registry.value.revision,
      },
    })
    removing.value = undefined
    clear()
    buildInfo.value = ''
    await refresh()
    notify('图谱关系已移除，原文档保留')
  })
}
function execute(generate: boolean) {
  run(async () => {
    clear()
    const body = {
      question: question.value.trim(),
      dimensions: dimensions(dims.value),
      asOf: date.value ? new Date(date.value).toISOString() : new Date().toISOString(),
    }
    if (!body.question) throw Error('请先输入问题或实体')
    result.value = await request<Result>('graph/search', {
      body: { ...body, global: global.value, hops: hops.value },
    })
    const first = global.value
      ? result.value.graph.communities[0]?.report[0]
      : result.value.graph.path[0]?.edge
    if (first)
      inspect(
        first,
        result.value.graph.seeds.find((s) =>
          [key(first.fact.object), key(first.fact.subject)].includes(key(s)),
        ),
      )
    if (generate) {
      answer.value = await request<Answer>('answers', {
        body,
        headers: {
          'X-Rerag-Backend': global.value ? 'GRAPH_GLOBAL' : 'GRAPH_LOCAL',
          'X-Rerag-Strategy': 'RERAG',
        },
      })
    }
  })
}
</script>

<template>
  <div class="graph-page">
    <details v-if="canBuild" class="panel graph-build">
      <summary><Layers /> 图谱构建与版本管理</summary>
      <p class="hint">
        请选择已发布文档。自动模式会向已配置的模型发送正文抽取关系。结构化模式只读取每行的「主体 | 关系 |
        客体」。新版本发布后请重新构建。
      </p>
      <fieldset :disabled="busy">
        <label
          >知识空间<select v-model="space" @change="run(refresh)">
            <option v-for="s in spaces" :key="s" :value="s">{{ spaceName(s) }} · {{ s }}</option>
          </select></label
        >
        <label
          >文档版本<select v-model="docId">
            <option v-for="doc in docs" :key="doc.documentId" :value="doc.documentId">
              {{ doc.documentId }} · v{{ doc.version }}
            </option>
          </select></label
        >
        <label
          >抽取方式<select v-model="mode">
            <option value="AUTO">自动抽取</option>
            <option value="STRUCTURED">仅结构化关系</option>
          </select></label
        >
        <button class="primary" :disabled="!selected || !registry" @click="build">构建或更新图谱</button>
        <button @click="run(refresh)">刷新版本</button>
      </fieldset>
      <p v-if="buildInfo" role="status">{{ buildInfo }}</p>
      <article
        v-for="row in registry?.documents"
        :key="row.space + '/' + row.document"
        class="spread record"
      >
        <span
          >{{ row.space }} / {{ row.document }} · v{{ row.version }} · {{ row.relations }} 条关系 · r{{
            row.revision
          }}</span
        >
        <button class="link danger" :disabled="busy" @click="removing = row"><Trash2 /> 移除</button>
      </article>
    </details>
    <section class="panel">
      <div class="panel-title">
        <h3><Network /> 探索关系与来源</h3>
        <span class="chip">{{ global ? '全局社群' : '局部多跳' }}</span>
      </div>
      <form @submit.prevent="execute(false)">
        <fieldset :disabled="busy">
          <label class="wide"
            >实体或问题<input
              v-model="question"
              required
              maxlength="2000"
              placeholder="输入实体名或要查证的问题"
          /></label>
          <label
            >检索范围<select v-model="global">
              <option :value="false">局部多跳</option>
              <option :value="true">全局社群</option>
            </select></label
          >
          <label v-if="!global"
            >探索深度<select v-model="hops">
              <option v-for="v in 4" :key="v" :value="v">{{ v }} 跳</option>
            </select></label
          >
          <label>业务维度 JSON<input v-model="dims" placeholder='{"region":"north"}' /></label>
          <label>查询时点<input type="datetime-local" v-model="date" /></label>
          <button type="submit" class="primary"><Search /> 探索图谱</button>
          <button type="button" @click="execute(true)">正式问答</button>
        </fieldset>
      </form>
      <p class="hint">
        仅展示当前授权、维度与时点有效的关系。正式问答使用三跳或全局检索，结合文本召回、规划和核验，最终以回答引用为准。
      </p>
      <p v-if="busy" role="status">正在处理，请稍候…</p>
      <p v-if="error" role="alert" class="danger">{{ error }}</p>
      <article v-if="answer" class="record">
        <strong>{{ answer.answer || answer.refusalReason }}</strong>
        <p v-for="c in answer.citations" :key="c.chunkId">
          {{ c.chunkId.split(':')[0] }} · {{ c.sourceAnchor }} · {{ c.text }}
        </p>
        <small>追踪编号 {{ answer.traceId }}</small>
      </article>
      <template v-if="result">
        <div class="tags">
          <span class="chip">{{ result.graph.nodes }} 个实体</span>
          <span class="chip">{{ result.graph.relations }} 条关系</span>
          <span class="chip">{{ result.graph.communities.length }} 个社群</span>
          <span class="chip">图谱 r{{ result.revision }} · 知识 {{ result.epoch }}</span>
        </div>
        <div v-if="!result.graph.nodes" class="empty">
          当前范围没有可见关系。请检查文档版本、授权和时点。
        </div>
        <section v-if="neighborhood.length" class="neighborhood" aria-label="相邻实体">
          <strong>{{ focus }}</strong>
          <div>
            <button v-for="(link, i) in neighborhood" :key="i" @click="inspect(link.edge, link.neighbor)">
              <span>{{
                link.outgoing
                  ? '── ' + link.edge.fact.relation + ' →'
                  : '← ' + link.edge.fact.relation + ' ──'
              }}</span>
              <b>{{ link.neighbor }}</b>
            </button>
          </div>
        </section>
        <div v-if="result.graph.nodes" class="graph-grid">
          <div class="paths">
            <template v-if="!global">
              <p>起点 · {{ result.graph.seeds.join('、') || '无匹配实体' }}</p>
              <button
                v-for="({ edge, hop }, index) in result.graph.path"
                :key="index"
                class="edge"
                :aria-pressed="active === edge"
                @click="inspect(edge)"
              >
                <small>{{ hop }} 跳</small><b>{{ edge.fact.subject }}</b
                ><span>─ {{ edge.fact.relation }} →</span><b>{{ edge.fact.object }}</b>
              </button>
            </template>
            <template v-else>
              <article v-for="(community, i) in result.graph.communities" :key="i" class="record">
                <strong>{{ i + 1 }} · {{ community.topic }}</strong>
                <p class="hint">{{ community.entities.join('、') }}</p>
                <button
                  v-for="edge in community.report"
                  :key="edge.chunk"
                  class="edge"
                  :aria-pressed="active === edge"
                  @click="inspect(edge)"
                >
                  <b>{{ edge.fact.subject }}</b
                  ><span>─ {{ edge.fact.relation }} →</span><b>{{ edge.fact.object }}</b>
                </button>
              </article>
            </template>
          </div>
          <div>
            <article v-if="active" class="record">
              <h3>关系原句</h3>
              <p>{{ active.fact.quote }}</p>
              <small>{{ active.chunk.split(':')[0] }} · v{{ active.version }} · {{ active.anchor }}</small>
            </article>
            <h3>入选证据 · {{ result.evidence.length }}</h3>
            <details v-for="e in result.evidence" :key="e.chunkId" class="record">
              <summary>{{ e.chunkId.split(':')[0] }} · {{ e.sourceAnchor }}</summary>
              <p>{{ e.text }}</p>
            </details>
          </div>
        </div>
      </template>
    </section>
    <Modal v-if="removing" title="移除图谱关系" :busy="busy" @close="removing = undefined">
      <p>确认移除 {{ removing.document }} v{{ removing.version }} 的关系？原始文档仍可正常检索。</p>
      <button class="danger" :disabled="busy" @click="remove">确认移除</button>
    </Modal>
  </div>
</template>

<style scoped>
.graph-page {
  display: grid;
  gap: 18px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.graph-page .panel {
  padding: 20px;
  min-width: 0;
}
.graph-page summary {
  cursor: pointer;
  font-weight: 600;
}
.graph-page fieldset {
  display: flex;
  flex-wrap: wrap;
  align-items: end;
  gap: 12px;
  padding: 0;
  margin: 16px 0;
  border: 0;
  min-width: 0;
}
.graph-page label {
  flex: 1 1 140px;
  min-width: 0;
  display: grid;
  gap: 6px;
}
.graph-page .wide {
  flex-basis: 310px;
}
.graph-page input,
.graph-page select {
  min-width: 0;
  width: 100%;
}
.graph-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr);
  gap: 20px;
  margin-top: 16px;
}
.paths {
  max-height: 62vh;
  overflow: auto;
}
.neighborhood {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 2fr);
  gap: 4px;
  align-items: center;
  background: #f2f7fa;
  padding: 12px;
  border-radius: 12px;
  max-height: 260px;
  overflow: auto;
  margin-top: 16px;
}
.neighborhood strong,
.neighborhood b {
  border-radius: 12px;
  padding: 10px;
  background: #176c66;
  color: white;
  text-align: center;
}
.neighborhood b {
  background: white;
  border: 1px solid #afcbd3;
  color: #174257;
}
.neighborhood button {
  background: none;
  border: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  height: auto;
  white-space: normal;
  width: 100%;
  padding: 4px;
  color: #41647c;
}
.neighborhood button:hover b {
  background: #dff3ef;
}
.edge {
  width: 100%;
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  justify-content: start;
  height: auto;
  padding: 14px 10px;
  margin: 5px 0;
  white-space: normal;
  text-align: left;
}
.edge span,
.edge small {
  font-size: 12px;
  color: #41647c;
}
.edge[aria-pressed='true'] {
  background: #e6f5f4;
  border-color: #1c8474;
}
.graph-page article p {
  white-space: pre-wrap;
}
@media (max-width: 900px) {
  .graph-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .graph-page .panel {
    padding: 12px;
  }
  .graph-page fieldset > * {
    flex-basis: 100%;
  }
}
</style>
