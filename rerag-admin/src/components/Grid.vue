<script setup lang="ts" generic="T extends object">
import { computed, ref, watch } from 'vue'
import { ChevronLeft, ChevronRight, Search, Inbox } from '@lucide/vue'
const props = defineProps<{
  rows: T[]
  columns: string[]
  hint?: string
  empty?: string
  busy?: boolean
  size?: number
  search?: (row: T) => string
  rowId: (row: T) => string | number
}>()
const query = ref('')
const page = ref(1)
const perPage = ref<number>()
const limit = computed(() => perPage.value ?? props.size ?? 10)
const sizes = computed(() => [...new Set([props.size ?? 10, 20, 50])].sort((a, b) => a - b))
const filtered = computed(() => {
  const key = query.value.trim().toLocaleLowerCase()
  return !key || !props.search
    ? props.rows
    : props.rows.filter((row) => props.search!(row).toLocaleLowerCase().includes(key))
})
const pages = computed(() => Math.max(1, Math.ceil(filtered.value.length / limit.value)))
const items = computed(() => filtered.value.slice((page.value - 1) * limit.value, page.value * limit.value))
watch([query, limit], () => (page.value = 1))
watch(pages, () => (page.value = Math.min(page.value, pages.value)))
</script>
<template>
  <div v-if="search || $slots.tools" class="tools">
    <label v-if="search" class="search"
      ><Search /><input
        v-model="query"
        type="search"
        :placeholder="hint || '搜索记录'"
        :aria-label="hint || '搜索记录'"
    /></label>
    <slot name="tools" />
  </div>
  <div class="scroll">
    <table>
      <thead>
        <tr>
          <th v-for="col in columns" :key="col" scope="col">{{ col }}</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in items" :key="rowId(row)">
          <slot :row="row" />
        </tr>
      </tbody>
    </table>
  </div>
  <div v-if="!items.length" class="empty">
    <Inbox />{{ busy ? '正在加载…' : query ? '没有匹配的记录' : empty || '暂无记录' }}
    <button v-if="!busy && query" class="link" @click="query = ''">清除搜索</button>
  </div>
  <div v-if="filtered.length" class="pagination">
    <span aria-live="polite">共 {{ filtered.length }} 条</span>
    <select
      v-if="filtered.length > (size ?? 10)"
      :value="limit"
      aria-label="每页条数"
      @change="perPage = Number(($event.target as HTMLSelectElement).value)"
    >
      <option v-for="n in sizes" :key="n" :value="n">{{ n }} 条 / 页</option>
    </select>
    <template v-if="pages > 1">
      <button class="icon" aria-label="上一页" :disabled="page === 1" @click="page--">
        <ChevronLeft /></button
      >{{ page }} / {{ pages }}
      <button class="icon" aria-label="下一页" :disabled="page === pages" @click="page++">
        <ChevronRight />
      </button>
    </template>
  </div>
</template>
<style scoped>
.pagination select {
  width: auto;
  font-size: 12px;
  padding: 6px 8px;
}
.pagination {
  font-variant-numeric: tabular-nums;
  flex-wrap: wrap;
  gap: 8px;
}
.pagination button {
  padding: 6px;
  border-color: var(--line);
}
</style>
