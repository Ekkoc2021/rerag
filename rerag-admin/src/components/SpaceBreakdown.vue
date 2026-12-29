<script setup lang="ts">
import { computed, ref } from 'vue'
import { ChevronRight, FolderOpen } from '@lucide/vue'
import { number, spaceName } from '../domain'

const props = defineProps<{ spaces: { id: string; count: number; chunks: number }[] }>()
const dimension = ref<'count' | 'chunks'>('count')
const active = ref('')
const title = computed(() => (dimension.value === 'count' ? '文档' : '片段'))
const total = computed(() => props.spaces.reduce((acc, s) => acc + s[dimension.value], 0))
const colors = ['#5069fa', '#32b3df', '#8772fb', '#31c2a0', '#ffb257', '#fe839c']
const slices = computed(() => {
  let start = 0
  return props.spaces.map((space, i) => {
    const qty = space[dimension.value]
    const size = total.value ? (100 * qty) / total.value : 0
    const slice = { ...space, qty, start, size, color: colors[i % colors.length] }
    start += size
    return slice
  })
})
const selected = computed(() => slices.value.find((s) => s.id === active.value))
</script>

<template>
  <section class="panel breakdown">
    <div class="panel-title">
      <h2>知识空间</h2>
      <div class="switch" role="group" aria-label="知识空间统计方式">
        <button :aria-pressed="dimension === 'count'" @click="dimension = 'count'">文档</button>
        <button :aria-pressed="dimension === 'chunks'" @click="dimension = 'chunks'">片段</button>
      </div>
    </div>
    <div v-if="!total" class="empty"><FolderOpen />暂无可统计的{{ title }}</div>
    <div v-else class="distribution">
      <div class="ring" aria-hidden="true">
        <svg viewBox="0 0 124 124">
          <template v-for="s in slices" :key="s.id">
            <circle
              v-if="s.size"
              cx="62"
              cy="62"
              r="51"
              pathLength="100"
              fill="none"
              :stroke="s.color"
              :stroke-width="s.id === active ? 18 : 14"
              :opacity="active && s.id !== active ? 0.45 : 1"
              :stroke-dasharray="s.size - (s.size === 100 ? 0 : Math.min(0.55, s.size * 0.15)) + ' 100'"
              :stroke-dashoffset="-s.start"
            />
          </template>
        </svg>
        <div>
          <b>{{ number(selected?.qty ?? total) }}</b>
          <small>{{ selected ? spaceName(selected.id) : title + '总数' }}</small>
        </div>
      </div>
      <div class="legend">
        <a
          v-for="s in slices"
          :key="s.id"
          :href="'#documents?space=' + encodeURIComponent(s.id)"
          @focus="active = s.id"
          @blur="active = ''"
          @mouseenter="active = s.id"
          @mouseleave="active = ''"
          :title="spaceName(s.id) + ' · ' + number(s.count) + ' 篇文档 · ' + number(s.chunks) + ' 个片段'"
        >
          <i :style="{ background: s.color }"></i><span>{{ spaceName(s.id) }}</span>
          <strong>{{ number(s.qty) }}</strong>
        </a>
      </div>
    </div>
    <div class="spread">
      <small>共 {{ spaces.length }} 个空间 · 最新版本</small>
      <a href="#documents" class="link">文档目录<ChevronRight /></a>
    </div>
  </section>
</template>

<style scoped>
.breakdown {
  display: flex;
  flex-direction: column;
  container-type: inline-size;
}
.switch {
  display: flex;
  padding: 3px;
  border-radius: 9px;
  background: #f1f4fa;
}
.switch button {
  background: none;
  border: none;
  color: var(--muted);
  padding: 4px 10px;
  font-size: 12px;
  border-radius: 7px;
}
.switch button[aria-pressed='true'] {
  background: #fff;
  color: var(--brand);
  box-shadow: 0 1px 4px #26335717;
}
.distribution {
  display: flex;
  align-items: center;
  justify-content: space-evenly;
  flex: 1;
  gap: 6%;
  padding: 8px 0 22px;
}
.ring {
  width: 45%;
  max-width: 190px;
  aspect-ratio: 1;
  position: relative;
  display: grid;
  place-items: center;
  text-align: center;
  flex: none;
}
.ring svg {
  position: absolute;
  inset: 0;
  transform: rotate(-90deg);
}
.ring circle {
  transition:
    opacity 0.2s,
    stroke-width 0.2s;
}
.ring div {
  width: 67%;
  z-index: 1;
}
.ring b {
  font-size: clamp(20px, 7cqw, 30px);
  letter-spacing: -0.7px;
  line-height: 1.35;
}
.ring small {
  white-space: nowrap;
  text-overflow: ellipsis;
  overflow: hidden;
  font-size: 12px;
}
.legend {
  flex: 1;
  min-width: 110px;
  max-height: 200px;
  overflow: auto;
  scrollbar-width: thin;
}
.legend a {
  padding: 7px 5px;
  display: flex;
  align-items: center;
  gap: 9px;
  font-size: 13px;
  color: #566280;
  border-radius: 7px;
}
.legend a:hover,
.legend a:focus-visible {
  color: var(--brand);
  background: #f6f8fc;
}
.legend i {
  width: 9px;
  height: 9px;
  flex: none;
  border-radius: 3px;
}
.legend span {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.legend strong {
  margin-left: auto;
  font-weight: 600;
  color: #25375a;
}
.spread {
  border-top: 1px solid var(--line);
  padding-top: 14px;
  margin-top: auto;
}
.spread small {
  font-size: 12px;
}
.spread a {
  font-size: 13px;
}
@container (max-width:280px) {
  .distribution {
    gap: 3%;
  }
  .ring {
    width: 42%;
  }
  .legend a {
    gap: 5px;
    font-size: 12px;
  }
  .spread {
    flex-wrap: wrap;
  }
}
</style>
