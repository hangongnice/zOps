<script setup lang="ts">
import {ref,onBeforeUnmount,onMounted,watch,nextTick} from 'vue'
import {useRoute} from 'vue-router'
import RIcon from './RIcon.vue'
// Keep the real trigger nodes mounted so their refs, overlays and keyboard shortcuts survive resizes.
const route=useRoute()
const root=ref<HTMLElement>(),button=ref<HTMLButtonElement>(),shown=ref(false)
function outside(e:Event){
 if(!root.value?.contains(e.target as Node)&&!(e.target as Element)?.closest?.('.el-popper,#session-history-panel'))shown.value=false
}
function toggle(){
 shown.value=!shown.value
 if(shown.value)void nextTick(()=>root.value?.querySelector<HTMLButtonElement>('.pt-overflow button')?.focus())
}
function close(){if(shown.value){shown.value=false;button.value?.focus()}}
watch(()=>route.fullPath,()=>shown.value=false)
onMounted(()=>{document.addEventListener('pointerdown',outside);document.addEventListener('focusin',outside)})
onBeforeUnmount(()=>{document.removeEventListener('pointerdown',outside);document.removeEventListener('focusin',outside)})
</script>
<template>
 <div ref="root" class="pt-tools" @keydown.esc="close">
  <button class="rz-ib pt-more" ref="button" type="button" :aria-expanded="shown" title="更多工具" aria-label="更多工具" @click="toggle"><RIcon name="ellipsis" :size="19"/></button>
  <div class="pt-overflow" :class="{shown}"><slot/></div>
 </div>
</template>
