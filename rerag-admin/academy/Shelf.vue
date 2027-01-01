<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Search, Bookmark, ArrowLeft, ArrowRight, ChevronRight, CodeXml } from '@lucide/vue'
import { library, param, labels, bookmarked, lastDay } from './model'
import CapacityPlanner from '../src/components/CapacityPlanner.vue'
import Flow from './Flow.vue'
import KafkaLab from './KafkaLab.vue'
import { workshops } from './workshops'
import { parse, plain } from './reader'
const selected = computed(() => library.value!.books.find((b) => b.id === param.value))
const workshop = computed(() =>
  selected.value?.kind === 'story' ? workshops[Number(selected.value.num) - 55] : undefined,
)
const blocks = computed(() => parse(selected.value?.body || ''))
const application = computed(() =>
  library.value!.books.filter((b) => b.kind === 'story' && Number(b.num) >= 79 && Number(b.num) <= 90),
)
const stack = computed(() => library.value!.books.filter((b) => b.kind === 'stack'))
const query = ref('')
const kind = ref('theory')
const search = ref<HTMLInputElement>()
watch(
  param,
  (p) => {
    if (selected.value) kind.value = selected.value.kind
    if (p === 'stack') {
      query.value = ''
      kind.value = 'stack'
    }
    if (p === 'search') {
      kind.value = 'all'
      search.value?.focus()
    }
  },
  { immediate: true, flush: 'post' },
)
const books = computed(() =>
  library.value!.books.filter(
    (b) =>
      (kind.value === 'all' ||
        kind.value === b.kind ||
        (kind.value === 'star' && bookmarked.value.includes(b.id))) &&
      b.body.toLowerCase().includes(query.value.toLowerCase().trim()),
  ),
)
function toggle(id: string) {
  bookmarked.value = bookmarked.value.includes(id)
    ? bookmarked.value.filter((k) => k !== id)
    : [...bookmarked.value, id]
}
</script>
<template>
  <template v-if="!selected">
    <h1>课程资料</h1>
    <p>
      18 讲原理、18 讲源码、{{ stack.length }} 讲后端与中间件和
      {{ library!.books.filter((b) => b.kind === 'story').length }}
      篇工程记录。工程课保留历史版本与失败样本，运行环境以启动页为准。
    </p>
    <section class="engineering">
      <h2>Java 应用工程 · 12 讲</h2>
      <p>从两把 Key 能否扩容出发，一路走到召回、流式交付与排障答辩。</p>
      <div class="grid2">
        <a class="text" v-for="b in application" :key="b.id" :href="'#books/' + b.id"
          >{{ b.num }}　{{ b.title }}</a
        >
      </div>
      <CapacityPlanner />
    </section>
    <label class="search"
      ><Search /><input
        ref="search"
        v-model="query"
        placeholder="检索本栏全文，比如 BM25、装维、错误拒答"
        type="search"
    /></label>
    <div class="actions filters">
      <button
        v-for="(name, key) in { all: '全部', ...labels, star: '已收藏' }"
        @click="kind = key"
        :class="{ active: kind === key }"
      >
        {{ name }}
      </button>
    </div>
    <div class="grid2">
      <a v-for="b in books" :href="'#books/' + b.id" class="book"
        ><code>{{ labels[b.kind] }} / {{ b.num }}</code>
        <h3>{{ b.title }}</h3>
        <small
          >{{
            plain(b.body.split('\n').find((s) => s.length > 26 && !/^[#|[`]/.test(s)) || '').slice(0, 75)
          }}…</small
        ></a
      >
    </div>
    <p v-if="!books.length">本栏未找到课程。可切换到全部或修改检索词。</p>
  </template>
  <template v-else>
    <CapacityPlanner v-if="selected.id === 'story90'" />
    <div class="row">
      <a href="#books" class="text"><ArrowLeft />课程目录</a
      ><a :href="'#route/' + lastDay" class="text">回到第 {{ lastDay }} 天</a>
      <button class="text" @click="toggle(selected.id)">
        <Bookmark />{{ bookmarked.includes(selected.id) ? '取消收藏' : '收藏' }}
      </button>
    </div>
    <article :key="selected.id">
      <small>{{ labels[selected.kind] }}　/　{{ selected.file }}</small>
      <h1>{{ selected.title }}</h1>
      <div v-if="selected.kind === 'stack'" class="actions">
        <a class="primary" :href="'#code/' + (20 + Number(selected.num))"
          >动手写 Java · 第 {{ 20 + Number(selected.num) }} 题<ArrowRight
        /></a>
        <a class="text" href="#field">实战工作台<ArrowRight /></a>
      </div>
      <div v-if="selected.kind === 'stack' && ['08', '09', '10'].includes(selected.num)" class="actions">
        <a href="#field/73" class="text">图解一条 Kafka 消息<ArrowRight /></a>
        <a href="/learn/kafka-cluster.html" target="_blank" rel="noopener" class="text">
          三台 Broker 与 RocketMQ 对照<ArrowRight />
        </a>
      </div>
      <KafkaLab v-if="selected.kind === 'stack' && ['08', '09', '10'].includes(selected.num)" />
      <div v-if="selected.anchors.length" class="anchors">
        <CapacityPlanner v-if="selected.id === 'story90'" />
        <div class="row">
          <h3>项目源码 · {{ selected.anchors.length }} 个断点</h3>
          <a v-if="selected.kind === 'source'" class="text" :href="'#code/' + selected.num"
            >对应练习<ArrowRight
          /></a>
        </div>
        <small>展开查看当前源码，箭头后是断点行号。</small>
        <details v-for="a in selected.anchors">
          <summary><CodeXml /> {{ a.label }} → L{{ a.at }}</summary>
          <p>{{ a.note }}</p>
          <small>{{ a.file }}</small>
          <pre><span v-for="(line,i) in a.lines" class="line" :class="{marked:i+a.from===a.at}">{{i+a.from}}　{{line||' '}}</span></pre>
        </details>
      </div>
      <a v-if="workshop" :href="'#' + workshop.id" class="primary">进入{{ workshop.name }}<ArrowRight /></a>
      <template v-for="b in blocks">
        <a
          class="diagram"
          target="_blank"
          rel="noopener"
          v-if="b.diagram !== undefined && b.diagram < 2 && selected.kind === 'theory'"
          :href="'/learn/fig' + selected.num + b.diagram + '.svg'"
        >
          <img :src="'/learn/fig' + selected.num + b.diagram + '.svg'" alt="课程图解" />点击放大图解
        </a>
        <Flow
          v-else-if="b.diagram !== undefined && selected.kind === 'story' && Number(selected.num) >= 54"
          :body="b.value"
        />
        <details v-else-if="b.diagram !== undefined">
          <summary>流程图 · 查看 Mermaid 节点关系</summary>
          <pre>{{ b.value }}</pre>
        </details>
        <pre v-else-if="b.kind === 'code'">{{ b.value }}</pre>
        <div class="scroll" v-else-if="b.kind === 'table'">
          <table>
            <tr v-for="(r, i) in b.rows">
              <component v-for="v in r" :is="i ? 'td' : 'th'">{{ v }}</component>
            </tr>
          </table>
        </div>
        <component v-else :is="b.kind">{{ b.value }}</component>
      </template>
      <div v-if="selected.resources?.length" class="anchors">
        <h3>随课资料 · 点击查看</h3>
        <template v-for="r in selected.resources" :key="r.label">
          <a v-if="r.href" class="text" :href="r.href" target="_blank" rel="noopener noreferrer"
            >{{ r.label }} ↗</a
          >
          <details v-else>
            <summary>{{ r.label }} · {{ r.file }}</summary>
            <pre>{{ r.text }}</pre>
          </details>
        </template>
      </div>
      <div v-if="selected.kind === 'stack'" class="actions">
        <a class="text" href="#books/stack">18 讲目录</a>
        <a
          v-if="stack[Number(selected.num) - 2]"
          class="text"
          :href="'#books/' + stack[Number(selected.num) - 2].id"
          ><ArrowLeft />上一讲</a
        >
        <a
          v-if="stack[Number(selected.num)]"
          class="text"
          :href="'#books/' + stack[Number(selected.num)].id"
          >下一讲 · {{ stack[Number(selected.num)].title }}<ArrowRight
        /></a>
      </div>
      <a
        v-else-if="application.includes(selected) && Number(selected.num) < 90"
        class="text"
        :href="'#books/story' + (Number(selected.num) + 1)"
        >下一讲 · Java 应用工程<ChevronRight
      /></a>
      <a v-else class="text" href="#books">回到课程目录<ChevronRight /></a>
    </article>
  </template>
</template>
