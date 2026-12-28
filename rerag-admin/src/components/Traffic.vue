<script setup lang="ts">
import { computed, ref } from 'vue'
import type { Activity } from '../model'
const props = defineProps<{ buckets: Activity[] }>()
const peak = computed(() => Math.max(4, ...props.buckets.map((b) => b.requests)))
const max = computed(() => Math.ceil(peak.value / 4) * 4)
const selected = ref<number>()
const label = (s: string) =>
  new Date(s).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })
const points = computed(() =>
  props.buckets.map((bucket, i) => ({
    ...bucket,
    x: ((i + 0.5) / props.buckets.length) * 100,
    y: 100 - (bucket.requests / max.value) * 100,
  })),
)
const path = computed(() => points.value.map((p, i) => (i ? 'L' : 'M') + p.x + ',' + p.y).join(' '))
</script>
<template>
  <div class="chart-info">
    <span class="dot"></span>问答请求
    <template v-if="selected !== undefined"
      ><b
        >{{ label(points[selected].start) }} 起 · {{ points[selected].requests }} 次 ·
        {{ points[selected].errors }} 个错误</b
      ></template
    >
    <span v-else>每小时最高 {{ peak === 4 ? Math.max(...buckets.map((b) => b.requests)) : peak }} 次</span>
  </div>
  <div class="chart">
    <div v-for="n in 5" :key="n" class="guide" :style="{ top: (n - 1) * 25 + '%' }">
      <span>{{ (max * (5 - n)) / 4 }}</span>
    </div>
    <svg viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
      <defs>
        <linearGradient id="area" x1="0" x2="0" y1="0" y2="1">
          <stop stop-color="#6959e8" stop-opacity=".26" />
          <stop offset="1" stop-color="#6959e8" stop-opacity=".025" />
        </linearGradient>
      </defs>
      <path :d="path + ' L' + points.at(-1)!.x + ',100 L' + points[0].x + ',100 Z'" fill="url(#area)" />
      <path
        :d="path"
        fill="none"
        stroke="#6752dc"
        stroke-width="2.5"
        vector-effect="non-scaling-stroke"
        stroke-linejoin="round"
      />
    </svg>
    <button
      v-for="(p, i) in points"
      :key="p.start"
      :aria-label="label(p.start) + ' 起 ' + p.requests + ' 次问答，错误 ' + p.errors"
      :style="{ left: p.x + '%' }"
      @mouseenter="selected = i"
      @focus="selected = i"
      @blur="selected = undefined"
      @mouseleave="selected = undefined"
    >
      <span v-if="selected === i || p.requests === peak" :style="{ top: p.y + '%' }"></span>
      <small v-if="i % 5 === 0">{{ label(p.start) }}</small>
    </button>
  </div>
</template>
