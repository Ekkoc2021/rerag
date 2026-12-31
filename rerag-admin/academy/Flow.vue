<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { flow } from './flow'
const props = defineProps<{ body: string }>()
const graph = computed(() => flow(props.body))
const path = ref<string[]>([])
function reset() {
  path.value = graph.value ? [graph.value.start] : []
}
watch(graph, reset, { immediate: true })
const options = computed(() => graph.value?.edges.get(path.value.at(-1)!) || [])
</script>
<template>
  <div v-if="graph" class="tour">
    <div class="row">
      <b>流程推演</b>
      <div class="grow"></div>
      <button class="text" @click="reset">重走</button>
    </div>
    <div class="trail">
      <button
        v-for="(id, i) in path"
        :key="i"
        @click="path = path.slice(0, i + 1)"
        :aria-current="i === path.length - 1"
      >
        {{ i + 1 }}　{{ graph.nodes.get(id) }}
      </button>
    </div>
    <small v-if="options.length">选择下一步，点击已走过的环节可以返回。</small>
    <small v-else>已到终点。换一条路径试试。</small>
    <div class="trail">
      <button v-for="e in options" :key="e.to" @click="path.push(e.to)">
        {{ e.label }} → {{ graph.nodes.get(e.to) }}
      </button>
    </div>
  </div>
  <details>
    <summary>流程图 · 查看 Mermaid 节点关系</summary>
    <pre>{{ body }}</pre>
  </details>
</template>
<style scoped>
.tour {
  background: #f3faf7;
  padding: 18px;
  border: 1px solid #c8e6dc;
  border-radius: 14px;
  margin: 20px 0 8px;
}
.trail {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 14px 0;
}
.trail button {
  border: 1px solid #a7d7ca;
  border-radius: 9px;
  background: white;
  color: #105b53;
  padding: 9px 12px;
  max-width: 100%;
  overflow-wrap: anywhere;
}
.trail button[aria-current='true'] {
  background: #0b6459;
  color: white;
}
</style>
