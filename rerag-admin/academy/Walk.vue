<script setup lang="ts">
import { computed, ref } from 'vue'
import { library } from './model'
const paths = [
  { label:'S2 · 普通双费用', order:[0,2,3,5,6,7] },
  { label:'N2 · 流式生成', order:[1,2,3,5,6,8,9] },
  { label:'工单 · 工具关闭', order:[0,2,3,4] },
]
const route = ref(0)
const at = ref(0)
const reveal = ref(false)
const steps = computed(() => paths[route.value].order.map(i=>library.value!.walk[i]))
const point = computed(() => steps.value[at.value])
function go(i:number) { reveal.value=false; at.value=i }
</script>
<template>
  <div class="tabs"><button v-for="(p,i) in paths" :key="p.label" :aria-pressed="route===i" @click="route=i;go(0)">{{ p.label }}</button></div>
  <section>
    <p>沿选定场景逐步定位仓库代码。这里展示预期路径，实际断点以本机配置、缓存与运行结果为准。</p>
    <div class="tabs">
      <button v-for="(p,i) in steps" :key="p.label" :aria-pressed="at===i" @click="go(i)">{{i+1}} · {{p.label}}</button>
    </div>
    <h2>{{ point.ask }}</h2>
    <small style="overflow-wrap:anywhere">{{ point.file }} · L{{point.at}}</small>
    <pre><span v-for="(line,i) in point.lines" :key="i" :class="{breakpoint:point.from+i===point.at}">{{ point.from+i }}   {{line}}{{'\n'}}</span></pre>
    <div class="row actions">
      <button class="outline" @click="reveal=!reveal">{{ reveal?'收起':'看断点提示' }}</button>
      <button class="primary" @click="go((at+1)%steps.length)">{{ at+1===steps.length?'再走一次':'下一断点' }}</button>
    </div>
    <div class="hint" v-if="reveal">{{ point.note }}</div>
  </section>
</template>
<style scoped>
.breakpoint {background:#365953;color:#bcffb6;font-weight:700}
</style>
