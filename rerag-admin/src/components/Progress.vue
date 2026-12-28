<script setup lang="ts">
import { RefreshCw, TriangleAlert } from '@lucide/vue'
defineProps<{ busy: boolean; error: string; action?: string }>()
defineEmits<{ retry: [] }>()
</script>
<template>
  <div v-if="busy" class="loading" role="status"><RefreshCw class="spin" />正在处理，请稍候…</div>
  <div v-else-if="error" class="warning" role="alert">
    <TriangleAlert />{{ error }}<button @click="$emit('retry')">{{ action || '刷新数据' }}</button>
  </div>
</template>
