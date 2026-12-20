<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref } from 'vue'
import I from '../I.vue'
defineProps<{ title: string }>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement>()
onMounted(() => dialog.value?.showModal())
onBeforeUnmount(() => dialog.value?.close())
</script>
<template>
  <dialog
    ref="dialog"
    class="ai-sheet"
    :aria-label="title"
    @cancel.prevent="emit('close')"
    @click.self="emit('close')"
  >
    <section>
      <header>
        <h2>{{ title }}</h2>
        <button aria-label="关闭面板" class="back" @click="emit('close')"><I name="x" /></button>
      </header>
      <div class="sheet-body"><slot /></div>
    </section>
  </dialog>
</template>
