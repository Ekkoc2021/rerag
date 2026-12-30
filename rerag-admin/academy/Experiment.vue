<script setup lang="ts">
import { ref, computed, reactive } from 'vue'
import { Play, Download, Pin, ArrowRight, Check, ChevronRight, LoaderCircle } from '@lucide/vue'
import RankMap from './RankMap.vue'
import { status, download } from './model'
import {
  execute,
  presets,
  count,
  labels,
  rankLabel,
  verdicts,
  changes,
  names,
  type Options,
  type Report,
} from './lab'
const options = reactive<Options>({
  question: presets[0],
  expansion: 'NONE',
  topK: 5,
  constant: 60,
  vectors: true,
  rerank: true,
})
const busy = ref(false),
  message = ref(''),
  seconds = ref(0)
const r = ref<Report>(),
  baseline = ref<Report>()
const searchIndex = ref(0),
  rowIndex = ref(0)
const search = computed(() => r.value?.searches[searchIndex.value])
const selected = computed(() => search.value?.rows[rowIndex.value])
const different = computed(() =>
  baseline.value && r.value ? changes(baseline.value.options, r.value.options) : [],
)
const totals = computed(() => r.value && count(r.value))
const panels = ['查询与召回', '证据筛选', '生成输入', '校验与答案']
const current = ref(0)
function selectSearch(index: number) {
  searchIndex.value = index
  rowIndex.value = 0
}
async function run() {
  if (busy.value || !options.question.trim()) return
  busy.value = true
  message.value = ''
  seconds.value = 0
  const timer = setInterval(() => seconds.value++, 1000)
  try {
    r.value = await execute({ ...options, question: options.question.trim() })
    current.value = searchIndex.value = rowIndex.value = 0
  } catch (e) {
    message.value = e instanceof Error ? e.message : '未完成'
  } finally {
    clearInterval(timer)
    busy.value = false
  }
}
</script>
<template>
  <div class="row">
    <h1>RAG 调试实验室</h1>
    <a class="text" href="#books/source07">学习 RRF<ChevronRight /></a>
  </div>
  <p>
    在线只查课程库，实验会实际调用模型。使用合成问题，请勿输入个人信息。<a class="text" href="#home"
      >运营商历史回放</a
    >
  </p>
  <section class="lab">
    <form @submit.prevent="run">
      <fieldset :disabled="busy">
        <label for="question">研究问题</label>
        <textarea id="question" v-model="options.question" rows="2" required maxlength="500"></textarea>
        <div class="actions presets">
          <button type="button" v-for="(p, i) in presets" @click="options.question = p">
            {{ ['HyDE 原理', '跨策略对比', '检索顺序', '业务拒答'][i] }}
          </button>
        </div>
        <div class="tuning">
          <label
            >查询扩展<select v-model="options.expansion">
              <option value="NONE">不额外扩展</option>
              <option value="REWRITE">改写</option>
              <option value="MULTI_QUERY">多查询</option>
              <option value="HYDE">假设答案</option>
              <option value="AUTO">自动判断</option>
            </select></label
          >
          <label
            >检索上限<input type="number" min="1" max="10" required v-model.number="options.topK"
          /></label>
          <label
            >RRF 常数<input type="number" required min="1" max="200" v-model.number="options.constant"
          /></label>
          <label class="check"><input type="checkbox" v-model="options.vectors" />向量</label>
          <label class="check"><input type="checkbox" v-model="options.rerank" />精排</label>
          <button class="primary" type="submit" :disabled="status?.offline || !options.question.trim()">
            <LoaderCircle class="spin" v-if="busy" /><Play v-else />{{
              busy ? '执行中 ' + seconds + ' s' : '运行实验'
            }}
          </button>
        </div>
      </fieldset>
    </form>
    <p v-if="status?.offline" class="warning">离线模式不发送请求，请用 start.cmd 重新启动在线学习。</p>
    <p class="warning" role="alert" v-if="message">
      {{ message }}。{{ r ? '下方保留上一次成功返回的记录。' : '' }}
    </p>
    <small
      >每次检索以规划器要求和你的上限中较小者截断。扩展可能触发多次搜索。一次运行不读取答案缓存。</small
    >
  </section>
  <section v-if="!r">
    <h2>先做一次单变量实验</h2>
    <div class="flow">
      <span v-for="(p, i) in panels">0{{ i + 1 }}　{{ p }} <ArrowRight v-if="i < 3" /></span>
    </div>
    <p>
      先保留默认参数，预测关键词和向量谁能找到 HyDE
      的定义。运行后点击一行，逐项复算它的融合分。再固定这次基线，只关闭向量，检查最终引用有没有改变。
    </p>
    <p>如果问题涉及个人订单，课程资料无法证明到场时间。即使搜到相似文字，也应检查是否被证据筛选拦下。</p>
  </section>
  <template v-if="r && totals">
    <section>
      <div class="row">
        <b class="tag">最新完成 · {{ r.response.outcome }}</b>
        <div class="actions">
          <button class="text" @click="baseline = r"><Pin />固定基线</button>
          <button
            class="text"
            @click="download('study-' + r!.response.traceId + '.json', { baseline, current: r })"
          >
            <Download />导出
          </button>
        </div>
      </div>
      <p v-if="changes(r.options, options).length" class="warning">输入已变更，以下仍为上次运行结果。</p>
      <h3>{{ r.options.question }}</h3>
      <small
        >运行号 {{ r.response.traceId }} · {{ r.options.expansion }} · 上限 {{ r.options.topK }} · k={{
          r.options.constant
        }}
        · 向量{{ r.options.vectors ? '开' : '关' }} · 精排{{ r.options.rerank ? '开' : '关' }}</small
      >
      <div class="metrics">
        <span
          ><b>{{ (r.ms / 1000).toFixed(2) }} s</b>服务端耗时</span
        ><span
          ><b>{{ r.searches.length }} 次</b>检索 · {{ r.response.rounds }} 轮</span
        >
        <span
          ><b>{{ totals.total }}{{ totals.missing ? '+' : '' }}</b
          >已知 Token</span
        ><span
          ><b>{{ r.response.citations.length }} 条</b>最终引用</span
        >
      </div>
      <div class="flow">
        <button
          v-for="(node, i) in r.stages"
          @click="
            current =
              ({ reflect: 1, generate: 2, verify: 3, finalize: 3 } as Record<string, number>)[node.name] ||
              0
          "
        >
          {{ labels[node.name] || node.name }}
          <small>{{ (r.stages[i + 1]?.atMs ?? r.ms) - node.atMs }} ms</small>
        </button>
      </div>
      <small>时间线按真实节点开始时间计算间隔，包含调度开销。点击节点查看对应数据。</small>
      <details>
        <summary>
          模型回执 · {{ r.usage.length }} 次调用 · 输入 {{ totals.input }} / 输出 {{ totals.output }}
        </summary>
        <p v-if="totals.missing" class="warning">{{ totals.missing }} 次用量不完整，只合计已知值。</p>
        <div v-for="u in r.usage" class="row item">
          <b>{{ labels[u.stage] || u.stage }}</b
          ><span>{{ u.model }}</span
          ><code>{{ u.input ?? '未知' }} / {{ u.output ?? '未知' }}</code>
        </div>
        <small>仅对话模型，不含向量与精排。{{ r.fallback ? '发生了后备调用。' : '' }}</small>
      </details>
      <div v-if="baseline" class="comparison">
        <div class="row">
          <b>基线对照</b><button class="text" @click="baseline = undefined">移除</button>
        </div>
        <p v-if="baseline === r">基线已固定。只改一个参数，再点运行实验。</p>
        <template v-else>
          <p v-if="!different.length">同条件复测，留意模型波动。</p>
          <p v-if="different.length > 1" class="warning">多处条件变化，无法归因给单项。</p>
          <p v-for="k in different">{{ names[k] }}　{{ baseline.options[k] }} → {{ r.options[k] }}</p>
          <div class="scroll">
            <table>
              <tr>
                <th>试次</th>
                <th>耗时 ms</th>
                <th>已知 Token</th>
                <th>终态</th>
                <th>出处</th>
              </tr>
              <tr v-for="(item, i) in [baseline, r]">
                <td>{{ i ? '本次' : '基线' }}</td>
                <td>{{ item.ms }}</td>
                <td>{{ count(item).total }}{{ count(item).missing ? '+' : '' }}</td>
                <td>{{ item.response.outcome }}</td>
                <td>{{ item.response.citations.map((c) => c.sourceAnchor).join('、') || '无' }}</td>
              </tr>
            </table>
          </div>
          <details>
            <summary>基线答案与首轮候选</summary>
            <p>{{ baseline.response.answer || baseline.response.refusalReason }}</p>
            <div v-for="hit in baseline.searches[0]?.rows">
              {{ hit.fused }} → {{ hit.ranked ?? '未入选' }}　{{ hit.source }}
            </div>
          </details>
        </template>
      </div>
    </section>
    <div class="filters actions">
      <button v-for="(p, i) in panels" @click="current = i" :class="{ active: current === i }">
        {{ i + 1 }}　{{ p }}
      </button>
    </div>
    <section v-if="current === 0">
      <h2>真正执行了哪些查询？</h2>
      <p>{{ r.decisions.map((s) => s.action).join(' → ') || '没有检索动作' }}</p>
      <div class="actions filters">
        <button
          v-for="(_, i) in r.searches"
          :class="{ active: searchIndex === i }"
          @click="selectSearch(i)"
        >
          检索 {{ i + 1 }}
        </button>
      </div>
      <template v-if="search">
        <p
          class="warning"
          v-if="
            r.options.expansion !== 'NONE' && !r.decisions.some((d) => d.action === 'REWRITE_AND_RETRIEVE')
          "
        >
          选用了扩展，实际没有追加检索。自动策略可能选了原问，重复、过长或空的改写也会被过滤。请以动作记录为准。
        </p>
        <blockquote>
          {{ r.options.question }}<br />↓ 实际检索词 · {{ search.document || '课程库' }}<br /><b>{{
            search.query
          }}</b>
        </blockquote>
        <p>
          {{ search.ms }} ms · 截断上限 {{ search.limit }} ·
          {{
            search.vectorAvailable ? '向量可用' : r.options.vectors ? '向量不可用，使用关键词' : '仅关键词'
          }}
          · {{ rankLabel[search.rerankStatus] || search.rerankStatus }}
        </p>
        <RankMap
          v-if="search.rows.length"
          :rows="search.rows"
          :selected="rowIndex"
          :hybrid="search.vectorAvailable"
          @select="rowIndex = $event"
        />
        <small
          >展示融合前 10 及额外入选项。每列先看名次，再看本路 ES
          得分。末列是该次检索交给策略的名次。点击出处查看原文。</small
        >
        <div class="scroll">
          <table class="ranks">
            <tr>
              <th>片段出处</th>
              <th>BM25</th>
              <th>向量</th>
              <th>融合 / 分值</th>
              <th>入选</th>
            </tr>
            <tr
              v-for="(hit, i) in search.rows"
              :class="{ highlight: rowIndex === i }"
              @click="rowIndex = i"
            >
              <td>
                <button @click="rowIndex = i">{{ hit.source }}</button>
              </td>
              <td>
                {{ hit.lexical ?? '—' }}<small>{{ hit.bm25?.toFixed(3) }}</small>
              </td>
              <td>
                {{ hit.dense ?? '—' }}<small>{{ hit.vectorScore?.toFixed(3) }}</small>
              </td>
              <td>
                {{ hit.fused }}<small>{{ hit.rrf?.toFixed(6) }}</small>
              </td>
              <td>
                <b>{{ hit.ranked ?? '—' }}</b>
              </td>
            </tr>
          </table>
        </div>
        <div v-if="selected" class="preview">
          <b v-if="selected.rrf"
            >RRF =
            {{
              [selected.lexical, selected.dense]
                .filter(Boolean)
                .map((pos) => '1 / (' + r!.options.constant + ' + ' + pos + ')')
                .join(' + ')
            }}
            = {{ selected.rrf.toFixed(6) }}</b
          >
          <b v-else>单路命中，沿用关键词名次</b>
          <p class="wrap">{{ selected.preview }}</p>
          <small>{{ selected.id }}</small>
        </div>
        <p v-else>这次查询没有命中片段。</p>
      </template>
      <p v-else>当前路径没有执行索引检索。</p>
    </section>
    <section v-if="current === 1">
      <h2>最后一轮，哪些材料能作证？</h2>
      <p>扩展与补查可能改变候选集合。按片段 ID 和版本对齐，未进入可用集合的资料不能作为生成依据。</p>
      <div v-for="a in r.assessments">
        <h3>{{ a.question }}</h3>
        <b class="tag">{{ verdicts[a.verdict] || a.verdict }}</b>
        <div class="item" v-for="id in a.candidates">
          <small>{{ id }}</small>
          <p>{{ r.searches.flatMap((s) => s.rows).find((h) => h.id === id)?.source }}</p>
          <b v-if="r.eligible.includes(id)"><Check />进入可用集合</b><span v-else>未入选</span>
        </div>
      </div>
      <p v-if="!r.eligible.length">没有可用证据。检查上游是否提前结束或资料不足。</p>
    </section>
    <section v-if="current === 2">
      <h2>生成器收到的用户消息</h2>
      <p>包含真实证据编号与输出格式。这里不展示系统指令、模型内部推理或未核验草稿。</p>
      <div v-for="(prompt, i) in r.prompts">
        <h3>第 {{ i + 1 }} 次组装</h3>
        <pre class="wrap">{{ prompt }}</pre>
      </div>
      <p v-if="!r.prompts.length">本次没有进入模型生成，先检查判证结果。</p>
    </section>
    <section v-if="current === 3">
      <h2>{{ r.response.answer ? '最终答案' : '未给出答案' }}</h2>
      <p class="wrap">{{ r.response.answer || r.response.refusalReason || r.response.outcome }}</p>
      <p v-if="r.verification === 'CHINESE_QUANTITY'" class="warning">
        中文数量校验拦截了草稿。检查问题、证据中的数量和单位，区分新增事实与中文表达差异。未核验的文本不会显示。
      </p>
      <p>
        {{
          r.verification !== 'NONE'
            ? '校验失败 · ' + r.verification
            : r.response.answer
              ? '已通过答案核验'
              : '没有记录到校验违规，检查终止原因'
        }}
        · {{ r.response.degraded || r.fallback ? '出现降级' : '无降级标记' }}
      </p>
      <blockquote v-for="(c, i) in r.response.citations">
        <b>[{{ i + 1 }}] {{ c.sourceAnchor }}</b>
        <p class="wrap">{{ c.text }}</p>
        <small>{{ c.chunkId }}@{{ c.documentVersion }}</small>
      </blockquote>
      <a class="text" href="#books/source12">学习逐句核验<ArrowRight /></a>
    </section>
  </template>
</template>
