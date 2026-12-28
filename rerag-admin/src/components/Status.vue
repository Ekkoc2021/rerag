<script setup lang="ts">
import { states } from '../domain'
defineProps<{ value: string }>()
</script>
<template>
  <span class="badge" :class="value">{{ states[value] || value }}</span>
</template>
