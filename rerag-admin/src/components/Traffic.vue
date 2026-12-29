<script setup lang="ts">
import { computed, ref, useId } from 'vue'
import type { Activity } from '../model'
const props = defineProps<{ buckets: Activity[] }>()
const series = ref<'requests' | 'errors'>('requests')
const area = useId()
const peak = computed(() => Math.max(1, ...props.buckets.map((b) => b[series.value])))
const max = computed(() => Math.ceil(peak.value / 4) * 4)
const selected = ref<number>()
const label = (s: string) =>
  new Date(s).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })
const points = computed(() =>
  props.buckets.map((bucket, i) => ({
    ...bucket,
    x: ((i + 0.5) / props.buckets.length) * 100,
    y: 100 - (bucket[series.value] / max.value) * 100,
  })),
)
// Horizontal tangents keep the curve inside each pair of observed hourly values.
const path = computed(() =>
  points.value
    .map((p, i, data) => {
      if (!i) return 'M' + p.x + ',' + p.y
      const prev = data[i - 1]
      const x = (prev.x + p.x) / 2
      return 'C' + x + ',' + prev.y + ' ' + x + ',' + p.y + ' ' + p.x + ',' + p.y
    })
    .join(' '),
)
</script>
<template>
  <div class="chart-info">
    <button :aria-pressed="series === 'requests'" @click="series = 'requests'">
      <i class="dot"></i>问答请求
    </button>
    <button :aria-pressed="series === 'errors'" @click="series = 'errors'">
      <i class="dot"></i>服务错误
    </button>
    <b v-if="selected !== undefined && points[selected]">
      {{ label(points[selected].start) }} · {{ points[selected][series] }} 次
    </b>
    <span v-else>峰值 {{ Math.max(0, ...buckets.map((b) => b[series])) }} 次</span>
  </div>
  <div class="chart" :class="{ errors: series === 'errors' }">
    <div v-for="n in 5" :key="n" class="guide" :style="{ top: (n - 1) * 25 + '%' }">
      <span>{{ (max * (5 - n)) / 4 }}</span>
    </div>
    <svg viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
      <defs>
        <linearGradient :id="area" x1="0" x2="0" y1="0" y2="1">
          <stop stop-color="currentColor" stop-opacity=".26" />
          <stop offset="1" stop-color="currentColor" stop-opacity=".025" />
        </linearGradient>
      </defs>
      <path
        :d="path + ' L' + points.at(-1)!.x + ',100 L' + points[0].x + ',100 Z'"
        :fill="'url(#' + area + ')'"
      />
      <path
        :d="path"
        fill="none"
        stroke="currentColor"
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
      @click="selected = i"
      @focus="selected = i"
      @blur="selected = undefined"
      @mouseleave="selected = undefined"
    >
      <span v-if="selected === i || p[series] === peak" :style="{ top: p.y + '%' }"></span>
      <small v-if="i % 5 === 0">{{ label(p.start) }}</small>
    </button>
  </div>
</template>
