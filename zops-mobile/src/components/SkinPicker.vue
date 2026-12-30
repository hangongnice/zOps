<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { nights, skin } from '../lib/state'
import I from './I.vue'
import { touch } from '../lib/touch'
import Row from './Row.vue'

defineProps<{ row?: boolean }>()
const sheet = ref<HTMLDialogElement>()
const opened = ref(false)
async function show() {
  opened.value = true
  await nextTick()
  sheet.value?.showModal()
}
const names = { prism: '棱镜', tide: '潮汐' }
function choose(id: keyof typeof names) {
  if (skin.value !== id) touch('select')
  skin.value = id
  sheet.value?.close()
}
</script>

<template>
  <Row v-if="row" icon="swatch-book" title="界面皮肤" :sub="names[skin]" @click="show" />
  <button
    v-else
    class="skin-button"
    :aria-label="'界面皮肤，当前' + names[skin]"
    aria-haspopup="dialog"
    @click="show"
  >
    <span class="badge"
      ><I name="swatch-book" :n="16" /><span>{{ names[skin] }}</span
      ><I name="chevron-down" :n="14"
    /></span>
  </button>
  <dialog
    v-if="opened"
    ref="sheet"
    @close="opened = false"
    class="skin-sheet"
    aria-label="界面皮肤"
    @cancel.prevent="sheet?.close()"
    @click.self="sheet?.close()"
  >
    <div class="between">
      <h2>界面皮肤</h2>
      <button class="back" aria-label="关闭" @click="sheet?.close()"><I name="x" /></button>
    </div>
    <div class="stack">
      <button
        v-for="(name, id) in names"
        :key="id"
        class="scenery skin-option"
        :class="[id, { dim: nights[id] }]"
        :aria-label="name"
        :aria-pressed="skin === id"
        @click="choose(id)"
      >
        <span class="flex"
          ><strong>{{ name }}</strong
          ><I v-if="skin === id" name="check" :n="18"
        /></span>
        <small>{{ nights[id] ? '夜间模式' : '日间模式' }}</small>
      </button>
    </div>
  </dialog>
</template>
