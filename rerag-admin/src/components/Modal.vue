<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { X } from '@lucide/vue'
defineProps<{ title: string; wide?: boolean; busy?: boolean }>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement>()
onMounted(() => dialog.value?.showModal())
onBeforeUnmount(() => dialog.value?.close())
</script>
<template>
  <dialog ref="dialog" :aria-label="title" :class="{ wide }" @cancel.prevent="!busy && emit('close')">
    <header>
      <h2>{{ title }}</h2>
      <button type="button" class="icon" aria-label="关闭" :disabled="busy" @click="emit('close')">
        <X />
      </button>
    </header>
    <div class="dialog-body"><slot /></div>
  </dialog>
</template>
