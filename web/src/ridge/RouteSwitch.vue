<script setup lang="ts">
import {computed,nextTick,ref,watch,onMounted,onBeforeUnmount} from 'vue'
import {useRoute} from 'vue-router'
import {menuGroups,navSelection,navTarget} from './navigation'
import type {WorkspaceNavGroup} from '@/components/layout/WorkspaceNav.vue'
import RIcon from './RIcon.vue'

const props=defineProps<{groups:WorkspaceNavGroup[]; pinned:string[][];
  canWelcome:boolean}>()
const route=useRoute()
const current=computed(()=>navSelection(route))
const groups=computed(()=>[...menuGroups(props.groups,props.pinned),
 {name:'账号与帮助',icon:'circle-user-round',items:[{key:'settings',icon:'settings-2',title:'设置与偏好'},
 ...props.canWelcome?[{key:'welcome',title:'快速上手',icon:'book-open'}]:[]]}])
const active=computed(()=>groups.value.find(g=>g.items.some(x=>x.key===(current.value==='host-detail'?'hosts':current.value))))
const open=ref(false),root=ref<HTMLElement>(),trigger=ref<HTMLButtonElement>()
function focus(i:number){
 const links=root.value?.querySelectorAll<HTMLAnchorElement>('a')
 if(links?.length)links[(i+links.length)%links.length].focus()
}
function toggle(){
 open.value=!open.value
 if(open.value)void nextTick(()=>focus(Math.max(0,active.value?.items.findIndex(x=>x.key===current.value)??0)))
}
function keyboard(e:KeyboardEvent){
 if(!open.value)return
 if(e.key==='Escape'){open.value=false;trigger.value?.focus();e.stopPropagation();return}
 if(!['ArrowDown','ArrowUp','Home','End'].includes(e.key))return
 e.preventDefault()
 const i=Array.from(root.value?.querySelectorAll('a')||[]).indexOf(document.activeElement as HTMLAnchorElement)
 focus(e.key==='Home'?0:e.key==='End'?-1:i+(e.key==='ArrowDown'?1:-1))
}
function outside(e:Event){if(!root.value?.contains(e.target as Node))open.value=false}
watch(()=>route.fullPath,()=>open.value=false)
onMounted(()=>{document.addEventListener('pointerdown',outside);document.addEventListener('focusin',outside)})
onBeforeUnmount(()=>{document.removeEventListener('pointerdown',outside);document.removeEventListener('focusin',outside)})
</script>
<template>
 <div class="waypoint" v-if="active" ref="root" @keydown="keyboard">
  <RIcon name="chevron-right" :size="14"/>
  <button type="button" ref="trigger" :aria-expanded="open" :aria-label="'切换同组页面，'+active.name" @click="toggle">{{active.name}}<RIcon name="chevron-down" :size="14"/></button>
  <Transition name="way-pop"><div class="waypoint-menu" v-if="open">
   <RouterLink v-for="row in active.items" :key="row.key" :to="navTarget(row.key)" :class="{here:row.key===current}" @click="open=false">
    <RIcon :name="row.icon" :size="17"/>{{row.title}}<RIcon v-if="row.key===current" name="check" :size="15"/>
   </RouterLink>
  </div></Transition>
 </div>
</template>
