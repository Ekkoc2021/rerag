<script setup lang="ts">
import { computed } from 'vue'
import { ArrowRight } from '@lucide/vue'
import { tab } from './model'
import { workshops } from './workshops'
const index = computed(() => workshops.findIndex(w => w.id === tab.value))
const current = computed(() => workshops[index.value])
const next = computed(() => workshops[index.value + 1])
</script>
<template>
  <div v-if="current" class="studio">
    <div class="mast">
      <div class="eyebrow">专线实训　/　0{{ index + 2 }}</div>
      <h1>{{ current.name }}</h1>
      <p>{{ current.skill }}</p>
      <a class="text" :href="'#books/story' + (55 + index)">阅读本课讲义 <ArrowRight /></a>
    </div>
    <component :is="current.page" />
    <div class="row actions">
      <a class="text" href="#home">回学习门户</a>
      <a class="primary" :href="next ? '#' + next.id : '#route/60'">{{ next?.name || '结业验收' }}<ArrowRight /></a>
    </div>
  </div>
</template>
