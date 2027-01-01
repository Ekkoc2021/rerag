<script setup lang="ts">
import {computed} from 'vue'
import {ArrowRight, ArrowLeft, BookOpen} from '@lucide/vue'
import {library,param} from './model'
import {parse} from './reader'
const all=computed(()=>library.value!.field)
const lesson=computed(()=>all.value.find(l=>l.id===param.value))
const parts=computed(()=>all.value.filter(l=>l.id.startsWith('72-')))
const kafkaRun=computed(()=>lesson.value?.id.startsWith('72-') ? library.value!.kafkaRuns.find(r=>r.id===lesson.value!.id.slice(3)):undefined)
const index=computed(()=>all.value.findIndex(l=>l.id===lesson.value?.id))
</script>
<template>
<div class="field">
  <template v-if="!lesson">
    <div class="eyebrow">RE RAG　/　BACKEND</div>
    <h1>实战工作台</h1>
    <p>先预测结果，再运行实验。离线演示、历史记录和新跑的结果分别核对。</p>
    <div class="grid2">
      <a v-for="l in all.filter(x=>x.id.length===2)" :key="l.id" class="book" :href="'#field/'+l.id">
        <code>阶段 {{l.id}}　↗</code><h3>{{l.title}}</h3><small>{{l.body.split('\n')[2]}}</small>
      </a>
    </div>
    <a class="text" href="#books/stack"><BookOpen/>回看后端与中间件 18 讲</a>
  </template>
  <template v-else>
    <div class="actions">
      <a class="text" href="#field"><ArrowLeft/>实战目录</a>
      <a v-if="lesson.id.startsWith('72-')" class="text" href="#field/72">Kafka 实验目录</a>
    </div>
    <article :key="lesson.id">
      <small>实战 / {{lesson.id}}</small><h1>{{lesson.title}}</h1>
      <div v-if="lesson.id==='71'" class="actions">
        <a class="primary" href="#books/stack">18 讲目录</a><a class="text" href="#code/21">从第 21 题开始</a>
      </div>
      <nav v-if="lesson.id==='72'" class="lab-links">
        <a v-for="x in parts" :href="'#field/'+x.id" :key="x.id"><code>{{x.id.slice(3)}}</code> {{x.title}}<ArrowRight/></a>
      </nav>
      <div v-if="lesson.id==='72'" class="actions">
        <a class="text" href="#books/stack08">用分区图预习</a>
        <a class="text" href="#code/29">独立编码 · 提交位置</a>
      </div>
      <div v-if="kafkaRun" class="anchors">
        <details><summary>先预测，再核对历史真机结果</summary><pre>{{kafkaRun.result}}</pre></details>
        <details><summary>展开可运行的 Java 实验代码 · case {{Number(kafkaRun.id)}}</summary><pre>{{library!.kafkaCourse}}</pre></details>
      </div>
      <template v-for="(b,i) in parse(lesson.body)" :key="i">
        <pre v-if="b.kind==='code'">{{b.value}}</pre>
        <div v-else-if="b.kind==='table'" class="scroll"><table><tr v-for="(r,j) in b.rows" :key="j"><component v-for="(v,k) in r" :key="k" :is="j?'td':'th'">{{v}}</component></tr></table></div>
        <component v-else :is="b.kind">{{b.value}}</component>
      </template>
      <div class="actions">
        <a v-if="index>0" class="text" :href="'#field/'+all[index-1].id"><ArrowLeft/>上一步</a>
        <a v-if="all[index+1]" class="text" :href="'#field/'+all[index+1].id">下一步 · {{all[index+1].title}}<ArrowRight/></a>
      </div>
    </article>
  </template>
</div>
</template>
<style scoped>
.field .grid2,.field .actions,.field nav{margin:20px 0}
.field .book {border-top:3px solid #129884}
.field .lab-links{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(225px,100%),1fr));gap:9px}
.lab-links a{display:flex;align-items:center;gap:9px;background:#f2f8f7;padding:12px;border-radius:10px;font-size:14px}
.lab-links a:hover{background:var(--mint)}
.lab-links svg{margin-left:auto;flex-shrink:0;width:16px}
.field article {overflow-wrap:anywhere}
</style>
