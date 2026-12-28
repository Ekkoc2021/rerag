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
const limit = computed(() => props.size ?? 10)
const filtered = computed(() => {
  const key = query.value.trim().toLocaleLowerCase()
  return !key || !props.search
    ? props.rows
    : props.rows.filter((row) => props.search!(row).toLocaleLowerCase().includes(key))
})
const pages = computed(() => Math.max(1, Math.ceil(filtered.value.length / limit.value)))
const items = computed(() => filtered.value.slice((page.value - 1) * limit.value, page.value * limit.value))
watch(query, () => (page.value = 1))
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
  </div>
  <div v-if="filtered.length" class="pagination">
    <span>共 {{ filtered.length }} 条</span>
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
