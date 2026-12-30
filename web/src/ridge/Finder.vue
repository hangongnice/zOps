<script setup lang="ts">
import {computed,inject,ref,watch,onMounted,onBeforeUnmount,nextTick} from 'vue'
import {useRouter} from 'vue-router'
import {useHostStore} from '@/stores/host'
import {navTarget,type Destination} from './navigation'
import RIcon from './RIcon.vue'
import {searchScope} from './ordering'
import {shortcutKey} from './shortcuts'
import {animateSurface,motionEnabled} from './motion'
const props=defineProps<{items:Destination[]}>()
const router=useRouter(),store=useHostStore()
const box=ref<HTMLDialogElement>(),input=ref<HTMLInputElement>(),term=ref(''),idx=ref(0)
const saved=inject(shortcutKey,null)
const kinds=['全部','功能','主机']
const scope=ref(0)
const matches=computed(()=>{
 const s=term.value.trim().toLowerCase()
 const pinned = saved?.shortcuts.value ?? []
 const keys = new Set(pinned.map(i=>i.key))
 const pages=[...pinned,...props.items.filter(i=>!keys.has(i.key)),{key:'settings',title:'设置与偏好',icon:'settings-2'}]
 const ops=pages.map(i=>({...i,path:navTarget(i.key),sub:keys.has(i.key)?'常用':['overview','diagnose','hosts','alerts','terminal','host-exec'].includes(i.key)?'工作台':'功能'}))
 const apps=[['releases','Jenkins 构建',{tab:'jenkins'}],['website-runtimes','Tomcat 实例',{type:'java',section:'tomcat'}]] as const
 const sub=apps.filter(([k])=>pages.some(p=>p.key===k)).map(([key,title,query])=>({title,key,path:{name:key,query},icon:'package',sub:'子页签'}))
 const hs=store.hosts.map(h=>({key:'host-'+h.id,icon:'server',title:h.name,sub:h.port?h.host+':'+h.port:h.host,address:h.host,path:{name:'host-detail',params:{id:h.id}}}))
 const first=ops.filter(i=>i.sub!=='功能')
 const rest=ops.filter(i=>i.sub==='功能')
 const all=scope.value===2?hs:scope.value===1?[...ops,...sub]:s?[...ops,...sub,...hs]:[...first,...hs.slice(0,5),...rest,...sub,...hs.slice(5)]
 if(!s)return all
 const exact:typeof all=[],partial:typeof all=[]
 for(const item of all){
   const fields=[item.key,item.title,item.sub].map(field=>field.toLowerCase())
   if(fields.includes(s)||('address' in item && item.address.toLowerCase()===s))exact.push(item)
   else if(fields.join(' ').includes(s))partial.push(item)
 }
 return [...exact,...partial]
})
const results=computed(()=>matches.value.slice(0,100))
function groupLabel(row:{key:string;sub:string}){
 return /^host-\d+$/.test(row.key) ? '主机' : row.sub
}
let leaving:Animation|undefined
function dismiss(){
 const dialog=box.value
 if(!dialog?.open)return
 if(leaving){leaving.cancel();leaving=undefined;dialog.close();return}
 const animation = animateSurface(dialog,[{opacity:1,transform:'none'},{opacity:0,transform:'translateY(-6px) scale(.985)'}],135,'cubic-bezier(.4,0,.8,.45)')
 if(!animation){dialog.close();return}
 leaving=animation
 void animation.finished.then(()=>{if(leaving===animation){leaving=undefined;dialog.close()}},()=>{})
}
function open(){
 leaving?.cancel();leaving=undefined

 term.value='';scope.value=0;idx.value=0;box.value?.showModal();input.value?.focus()
 animateSurface(box.value,[{opacity:.15,transform:'translateY(-14px) scale(.972)'},{opacity:1,transform:'none'}],305)
 void nextTick(()=>box.value?.querySelector('.rz-list')?.scrollTo?.(0,0))
 if(!store.loading)void store.reload().catch(()=>{})
}
function pick(n:number){const row=results.value[n];if(row){box.value?.close();void router.push(row.path)}}
function move(n:number){idx.value=(idx.value+n+results.value.length)%(results.value.length||1);void nextTick(()=>box.value?.querySelector('.highlight')?.scrollIntoView?.({block:'nearest',behavior:motionEnabled()?'smooth':'auto'}))}
function shortcuts(e:KeyboardEvent){
 if((e.ctrlKey||e.metaKey)&&e.key.toLowerCase()==='k'&&!document.querySelector('dialog[open],.el-overlay:not([style*="display: none"])')&&!(e.target as Element)?.closest?.('.xterm')){
 e.preventDefault();open()
 }
}
function setScope(n:number){scope.value=n;input.value?.focus()}
function onSearchKey(event:KeyboardEvent){
 if(event.isComposing || event.keyCode===229)return
 if(event.key==='ArrowDown')move(1)
 else if(event.key==='ArrowUp')move(-1)
 else if(event.key==='Enter')pick(idx.value)
 else return
 event.preventDefault()
}
function parse(){
 const r=searchScope(term.value)
 if(r){scope.value=r.scope;term.value=r.text}
}
watch([term,scope],()=>{idx.value=0;box.value?.querySelector('.rz-list')?.scrollTo?.(0,0)})
watch(results,list=>{if(idx.value>=list.length)idx.value=0})
onMounted(()=>window.addEventListener('keydown',shortcuts))
onBeforeUnmount(()=>{leaving?.cancel();window.removeEventListener('keydown',shortcuts)})
defineExpose({open})
</script>
<template>
<button class="rz-search" aria-label="搜索功能、主机或 IP" @click="open"><RIcon name="search" :size="16"/><span>搜索功能、主机或 IP</span><kbd>Ctrl K</kbd></button>
<Teleport to="body">
<dialog ref="box" class="rz-box" aria-label="搜索功能和主机" @cancel.prevent="dismiss" @click.self="dismiss">
 <div>
 <header><RIcon name="search"/>
  <button class="scope-token" v-if="scope" :aria-label="'取消'+kinds[scope]+'范围'" @click="setScope(0)">{{kinds[scope]}}<RIcon name="x" :size="13"/></button>
  <input ref="input" v-model="term" aria-label="搜索" role="combobox" aria-controls="ridge-results" :aria-expanded="true" :aria-activedescendant="results.length?'result-'+idx:undefined" :placeholder="scope===2?'主机名或地址':scope===1?'输入功能名称':'搜索功能、主机或 IP'" @input="!($event as InputEvent).isComposing && nextTick(parse)" @compositionend="nextTick(parse)" @keydown.backspace="!term&&!$event.isComposing&&setScope(0)" @keydown="onSearchKey" @keydown.home.ctrl.prevent="move(-idx)" @keydown.end.ctrl.prevent="move(results.length-idx-1)">
  <button v-if="term" aria-label="清空搜索" @click="term='';input?.focus()"><RIcon name="x" :size="16"/></button>
  <button aria-label="关闭" @click="dismiss"><kbd>Esc</kbd></button>
 </header>
 <div class="finder-filters" role="group" aria-label="搜索范围"><button v-for="(k,i) of kinds" :key="k" @click="setScope(i)" :aria-pressed="scope===i">{{k}}</button><span role="status">{{matches.length > results.length ? '前 100 / ' : ''}}{{matches.length}} 项</span></div>
 <div class="rz-list" id="ridge-results" role="listbox">
  <template v-for="(r,n) in results" :key="r.key+r.title">
   <div v-if="n===0 || groupLabel(results[n-1])!==groupLabel(r)" role="presentation" class="result-section">{{groupLabel(r)}}</div>
   <button :id="'result-'+n" role="option" :aria-selected="n===idx" :class="{highlight:n===idx}" @pointermove="idx=n" @click="pick(n)"><i><RIcon :name="r.icon" :size="17"/></i><span>{{r.title}}</span><small v-if="groupLabel(r)==='主机'" :title="r.sub">{{r.sub}}</small><RIcon name="corner-down-left" :size="14"/></button>
  </template>
 <p v-if="!results.length" role="status">{{scope!==1&&store.loading?'正在读取主机…':(scope!==1&&store.loadError)||'没有匹配项，请尝试主机名、IP 或功能名称'}}</p></div>
 <footer><span><kbd>↑</kbd> <kbd>↓</kbd> 选择</span><span><kbd>Enter</kbd> 打开</span><span><kbd>Esc</kbd> 关闭</span></footer></div>
</dialog></Teleport>
</template>

<style scoped>
.rz-box[open] .rz-list button[role=option]:has(small) {
 display:grid;
 grid-template-columns:24px minmax(0,1fr) auto 16px;
}
.rz-box[open] .rz-list button[role=option] small {max-width:220px}
.rz-box[open] .rz-list button.highlight {box-shadow:inset 3px 0 var(--accent)}
.rz-box[open] .rz-list .result-section {position:sticky;top:0;background:var(--bg-card);z-index:1}
.rz-box[open] .rz-list {scroll-padding-top:36px}
@media(max-width:600px) {
 .rz-box[open] {margin-top:5dvh}
 .rz-box[open] .finder-filters {flex-wrap:wrap;padding:8px 12px}
 .rz-box[open] .finder-filters button {min-height:36px;padding-inline:10px}
 .rz-box[open] .rz-list button[role=option]:has(small) {
   grid-template-columns:24px minmax(0,1fr) 16px;
   grid-template-rows:auto auto;row-gap:2px;padding-block:9px;
 }
 .rz-box[open] .rz-list button[role=option] small {grid-area:2/2;margin:0;max-width:100%;text-overflow:ellipsis}
 .rz-box[open] .rz-list button[role=option]:has(small) > :is(i,.rz-i) {grid-row:1/3}
 .rz-box[open] .rz-list button[role=option]:has(small) > .rz-i {grid-column:3}
}
</style>
