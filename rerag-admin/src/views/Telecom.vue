<script setup lang="ts">
import { ref, onBeforeUnmount } from 'vue'
import { Network, ArrowRight, Search, BookOpen } from '@lucide/vue'
import { api } from '../api'
const scenes = [
  { id: 'SHOP', label: '客服与营业厅', example: '银杏卡营业厅续费月租多少？' },
  { id: 'FIELD', label: '宽带装维', example: '星河宽带移机需要什么材料？' },
  { id: 'NETWORK', label: '网络运维', example: '青石汇聚环主路由抖动报谁，多久销障？' },
]
type Hit = { id: string; title: string; quote: string; score: number }
type Report = {
  version: string
  model: string
  ranker: string
  ms: number
  rankings: { method: string; hits: Hit[] }[]
}
const names: Record<string, string> = {
  RAW: '原文检索',
  CONTEXT: '背景增强',
  LATE: '整页后池化',
  MMR: '多样性重排',
  RANDOM: '随机负例排序',
  HARD: '困难负例排序',
}
const scene = ref(scenes[0]!)
const question = ref(scene.value.example)
const report = ref<Report>()
const failure = ref('')
const busy = ref(false)
let active: AbortController | undefined
onBeforeUnmount(() => active?.abort())
function choose(next: (typeof scenes)[number]) {
  scene.value = next
  question.value = next.example
  report.value = undefined
  failure.value = ''
}
async function compare() {
  if (!question.value.trim() || busy.value) return
  const controller = (active = new AbortController())
  busy.value = true
  report.value = undefined
  failure.value = ''
  try {
    report.value = await api<Report>('telecom/compare', {
      body: { scene: scene.value.id, question: question.value.trim() },
      signal: controller.signal,
    })
  } catch (e) {
    failure.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="tel">
    <div class="hero">
      <div class="eyebrow"><Network :size="18" /> TELECOM · 运营商业务实验</div>
      <h2>同一个问题，证据如何变化？</h2>
      <p>使用合成业务手册。固定问题和知识版本，对照各策略的前三条原文。</p>
    </div>
    <form @submit.prevent="compare">
      <div class="choices">
        <button
          type="button"
          v-for="s in scenes"
          :key="s.id"
          :disabled="busy"
          :aria-pressed="scene.id === s.id"
          @click="choose(s)"
        >
          {{ s.label }}
        </button>
      </div>
      <div class="query">
        <Search :size="18" /><input
          v-model="question"
          :disabled="busy"
          aria-label="业务问题"
          @input="report = undefined"
          maxlength="320"
          required
        /><button class="primary" :disabled="busy || !question.trim()">
          {{ busy ? '检索中…' : '对照检索' }}<ArrowRight :size="16" />
        </button>
      </div>
      <p v-if="failure" role="alert">{{ failure }}</p>
    </form>
    <template v-if="report">
      <div class="meta">
        <BookOpen :size="16" />手册 {{ report.version.slice(0, 8) }} · 模型 {{ report.model.slice(0, 8) }} ·
        {{ report.ranker }} · {{ report.ms }} ms · 分数仅用于当前策略内对照
      </div>
      <div class="results">
        <section v-for="arm in report.rankings" :key="arm.method" class="rank">
          <header>
            <b>{{ names[arm.method] }}</b
            ><small>{{ arm.method }}</small>
          </header>
          <article v-for="(h, i) in arm.hits" :key="h.id">
            <span>{{ i + 1 }}</span>
            <div>
              <small>{{ h.id }} · {{ h.title }}</small>
              <p>{{ h.quote }}</p>
            </div>
            <code>{{ h.score.toFixed(3) }}</code>
          </article>
        </section>
      </div>
    </template>
    <p class="hint" v-else>
      检索背景仅参与排序。排名变化不代表事实正确，请逐条核对原文的业务对象与适用范围。
    </p>
  </section>
</template>
<style scoped>
.tel {
  max-width: 1150px;
  margin: auto;
  display: grid;
  gap: 18px;
  min-width: 0;
  color: #203b50;
}
.hero {
  padding: 28px;
  border-radius: 18px;
  background: radial-gradient(circle at 85% 15%, #216f74, transparent 55%), #122f4d;
  color: white;
}
.eyebrow,
.meta,
.query,
.choices,
.rank header {
  display: flex;
  align-items: center;
  gap: 10px;
}
.eyebrow {
  font-size: 12px;
  letter-spacing: 0.1em;
  color: #86e4db;
}
.hero h2 {
  color: white;
  margin: 14px 0 6px;
  font-size: clamp(20px, 3vw, 28px);
}
.hero p {
  color: #dbe8ef;
  margin: 0;
}
form,
.rank {
  background: white;
  border: 1px solid #dfe7ee;
  border-radius: 16px;
  padding: 19px;
  min-width: 0;
}
.choices,
.meta {
  flex-wrap: wrap;
}
.choices button {
  border-radius: 20px;
  padding: 8px 14px;
}
.choices [aria-pressed='true'] {
  background: #e3f4f3;
  color: #006558;
  border: 1px solid #86cfc2;
}
.query {
  margin-top: 16px;
}
.query input {
  flex: 1;
  min-width: 0;
  padding: 12px;
  border-radius: 10px;
  border: 1px solid #c7d6e1;
}
.meta,
.hint,
small,
code {
  color: #516a81;
  font-size: 13px;
}
.hint {
  text-align: center;
  padding: 24px;
  line-height: 1.9;
}
.results {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(405px, 100%), 1fr));
  gap: 16px;
  min-width: 0;
}
.rank header {
  justify-content: space-between;
  padding-bottom: 12px;
}
.rank header b {
  font-size: 16px;
}
.rank header small {
  color: #106a62;
  background: #e9f8f3;
  border-radius: 7px;
  padding: 4px 8px;
}
article {
  display: flex;
  gap: 12px;
  border-top: 1px solid #edf1f4;
  padding: 15px 0;
}
article span {
  font: 600 13px monospace;
  color: #267068;
}
article p {
  margin: 4px 0 0;
  line-height: 1.65;
}
code {
  margin-left: auto;
}
[role='alert'] {
  color: #a7322a;
}
@media (max-width: 620px) {
  .tel {
    grid-template-columns: minmax(0, 1fr);
  }
  .hero,
  form,
  .rank {
    padding: 15px;
  }
  .choices {
    gap: 6px;
  }
  .query {
    flex-wrap: wrap;
  }
  .query button {
    width: 100%;
    justify-content: center;
  }
  .choices button {
    font-size: 12px;
    padding: 7px 9px;
  }
}
</style>
