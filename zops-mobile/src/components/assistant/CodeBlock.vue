<script setup lang="ts">
import { ref } from 'vue'
import { tell } from '../../lib/state'
import I from '../I.vue'

const props = defineProps<{ text: string; label: string; output?: boolean }>()
const wrap = ref(true)
async function copy() {
  try {
    await navigator.clipboard.writeText(props.text)
    tell('已复制' + props.label)
  } catch {
    tell('无法访问剪贴板，请长按内容选择复制')
  }
}
</script>
<template>
  <div class="code-block">
    <div class="flex">
      <I :name="output ? 'file-text' : 'terminal'" :n="16" />
      <b class="grow cut">{{ label }}</b>
      <button :aria-pressed="wrap" @click="wrap = !wrap">换行</button>
      <button :aria-label="'复制' + label" @click="copy"><I name="copy" :n="15" />复制</button>
    </div>
    <pre class="trace" :class="{ output, nowrap: !wrap }" tabindex="0" :aria-label="label">{{ text }}</pre>
  </div>
</template>
