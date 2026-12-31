<script setup lang="ts">
import { computed, watch, ref } from 'vue'
import {
  Check,
  Circle,
  ChevronRight,
  ArrowRight,
  BookOpen,
  CodeXml,
  History,
  FlaskConical,
  MessagesSquare,
  Download,
} from '@lucide/vue'
import { days, pad, phases } from './plan'
import { done, notes, param, next, lastDay, library, showCase, exportProgress } from './model'
const expanded = ref(false)
const lesson = computed(() => days[Number(param.value) - 1] || days[lastDay.value - 1] || next.value)
const sample = computed(() => library.value!.cases.find((c) => c.id === lesson.value.caseId))
const links = computed(() => {
  const l = lesson.value
  return [
    ['原理', 'theory' + l.theory, BookOpen],
    ['源码', 'source' + l.source, CodeXml],
    ['实战', 'story' + l.story, History],
    ...l.further.map(id => ['延伸', 'story' + id, BookOpen]),
  ].map(([kind, id, icon]) => ({
    kind,
    id,
    icon,
    title: library.value!.books.find((b) => b.id === id)?.title,
  }))
})
watch(lesson, (l) => (lastDay.value = l.day), { immediate: true })
function complete(day: number) {
  done.value = done.value.includes(day) ? done.value.filter((d) => d !== day) : [...done.value, day]
}
</script>
<template>
  <div class="row">
    <h1>60 天学习路线</h1>
    <button class="text" @click="exportProgress"><Download />导出</button>
  </div>
  <p>每天约 2 小时，先预测，再看证据，最后动手验证。已完成 {{ done.length }} / 60 天。</p>
  <button class="mobile text" @click="expanded = !expanded">
    {{ expanded ? '收起日历' : '展开全部 60 天' }} · 第 {{ lesson.day }} 天
  </button>
  <div class="map" :class="{ fold: !expanded }">
    <div v-for="(name, i) in phases" :class="{ today: i === lesson.phase }">
      <b>{{ pad(i + 1) }}　{{ name }}</b>
      <div class="days">
        <a
          v-for="d in days.filter((d) => d.phase === i)"
          :title="d.title"
          :href="'#route/' + d.day"
          :aria-current="d.day === lesson.day ? 'step' : undefined"
          :class="{ past: done.includes(d.day) }"
          >{{ pad(d.day) }}</a
        >
      </div>
    </div>
  </div>
  <section class="lesson" :key="lesson.day">
    <div class="row">
      <b class="tag">DAY {{ pad(lesson.day) }} · {{ phases[lesson.phase] }}</b
      ><button class="text" @click="showCase = sample">{{ lesson.caseId }} 业务回放<ChevronRight /></button>
    </div>
    <h2>{{ lesson.title }}</h2>
    <blockquote>{{ sample?.request.question }}</blockquote>
    <h3>先理解 · 15 分钟</h3>
    <p>{{ lesson.idea }}</p>
    <h3>对照原理与源码 · 40 分钟</h3>
    <p>先读与本题相关的小节，再去源码课选一个断点。记下进入方法前的预期，观察实际值，找出第一个分歧。</p>
    <a v-for="link in links" :href="'#books/' + link.id" class="item row"
      ><component :is="link.icon" /><b>{{ link.kind }}</b
      ><span class="grow">{{ link.title }}</span
      ><ChevronRight
    /></a>
    <h3>自己动手 · 45 分钟</h3>
    <p>{{ lesson.task }}</p>
    <div class="actions">
      <a href="#lab" class="outline"><FlaskConical />课程实验</a>
      <a :href="'#code/' + ([5, 6, 7].includes(lesson.day) ? '19' : lesson.source)" class="outline"
        ><CodeXml />练习代码</a
      >
      <a :href="'#interview/' + lesson.question" class="outline"><MessagesSquare />练习追问</a>
    </div>
    <h3>闭卷验收 · 20 分钟</h3>
    <p>{{ lesson.check }}</p>
    <textarea
      v-model="notes[lesson.day]"
      rows="4"
      maxlength="8000"
      placeholder="记录预测、观测值、失败样本和剩余疑问。离开本页会自动保存在此浏览器。"
    ></textarea>
    <div class="row">
      <button class="primary" @click="complete(lesson.day)">
        <template v-if="done.includes(lesson.day)"><Check />已掌握 · 撤销</template
        ><template v-else><Circle />自测通过，完成今天</template>
      </button>
      <a v-if="lesson.day < 60" :href="'#route/' + (lesson.day + 1)" class="text">下一天<ArrowRight /></a>
    </div>
  </section>
</template>
