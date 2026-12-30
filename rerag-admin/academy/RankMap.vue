<script setup lang="ts">
import { computed, ref, onUnmounted } from 'vue'
import type { Row } from './lab'
const small = window.matchMedia('(max-width: 640px)')
const mobile = ref(small.matches)
const update = () => {
  mobile.value = small.matches
}
small.addEventListener('change', update)
onUnmounted(() => small.removeEventListener('change', update))
const x = (i: number) => (mobile.value ? 38 + i * 85 : 70 + i * 180)
const props = defineProps<{ rows: Row[]; selected: number; hybrid: boolean }>()
const emit = defineEmits<{ select: [number] }>()
const cols = ['lexical', 'dense', 'fused', 'ranked'] as const
const top = computed(() => Math.min(10, Math.max(3, ...props.rows.map((r) => r.fused))))
function xy(r: Row, i: number) {
  const rank = r[cols[i]]
  return [x(i), rank && rank <= top.value ? 30 + rank * 24 : 66 + top.value * 24]
}
function path(row: Row) {
  const [a, b, c, d] = cols.map((_, i) => xy(row, i).join(','))
  return 'M' + a + ' L' + b + ' L' + c + ' L' + d
}
</script>
<template>
  <div class="rankMap">
    <div class="row"><b>追踪片段的名次</b><small>每列独立排名 · 点线或下表可切换</small></div>
    <svg
      :viewBox="'0 0 ' + (mobile ? 331 : 680) + ' ' + (top * 24 + 93)"
      role="img"
      aria-label="从关键词、向量到融合与最终入选的名次变化"
    >
      <g v-for="(name, i) in ['关键词', hybrid ? '向量' : '向量未用', hybrid ? '融合' : '原序', '入选']">
        <text :x="x(i)" y="21" text-anchor="middle">{{ name }}</text>
        <path :d="'M' + x(i) + ' 37v' + 24 * top" stroke="#dbe9e8" stroke-dasharray="3 3" />
      </g>
      <g v-for="(row, i) in rows" @click="emit('select', i)">
        <title>{{ row.source }}</title>
        <path :d="path(row)" fill="none" stroke="#c6d9da" stroke-width="2" />
        <path :d="path(row)" fill="none" stroke="transparent" stroke-width="10" cursor="pointer" />
        <circle v-for="(_, j) in cols" :cx="xy(row, j)[0]" :cy="xy(row, j)[1]" r="3" fill="#b8cccd" />
      </g>
      <g v-if="rows[selected]" pointer-events="none">
        <path
          :d="path(rows[selected])"
          fill="none"
          stroke="#007968"
          stroke-width="3"
          stroke-linejoin="round"
        />
        <g v-for="(key, i) in cols" :transform="'translate(' + xy(rows[selected], i) + ')'">
          <rect x="-20" y="-11" width="40" height="22" rx="9" fill="#007968" />
          <text fill="white" text-anchor="middle" y="5">{{ rows[selected][key] ?? '—' }}</text>
        </g>
      </g>
    </svg>
    <small
      >底部收纳十名外或缺席的片段，横线表示该路无名次。连接线用于对照同一片段，两路召回互相独立。</small
    >
    <p>{{ rows[selected]?.source }}</p>
  </div>
</template>
<style scoped>
.rankMap {
  background: #f6fafb;
  border: 1px solid var(--line);
  border-radius: 12px;
  padding: 16px;
  margin: 15px 0;
}
.rankMap svg:not(.art) {
  width: 100%;
  height: auto;
  max-height: 360px;
  display: block;
  margin: 10px auto;
  font-size: 15px;
  font-weight: 600;
}
.rankMap p {
  margin: 8px 0 0;
  color: var(--teal);
  font-size: 14px;
}
@media (max-width: 640px) {
  .rankMap {
    overflow: auto;
  }
  .rankMap svg:not(.art) {
    font-size: 14px;
  }
}
</style>
