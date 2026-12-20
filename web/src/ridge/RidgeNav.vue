<script setup lang="ts">
import {computed,inject,nextTick,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {useRoute} from 'vue-router'
import type {WorkspaceNavGroup} from '@/components/layout/WorkspaceNav.vue'
import RIcon from './RIcon.vue'
import {shortcutKey} from './shortcuts'
import { animateSurface, cancelSurface } from './motion'
import {menuGroups,navSelection} from './navigation'

const props=defineProps<{groups:WorkspaceNavGroup[];pinned?:string[][];collapsed?:boolean;badges?:Record<string,number>}>()
const emit=defineEmits<{navigate:[key:string];search:[]}>()
const route=useRoute()
const current=computed(()=>navSelection(route))
const tree=computed(()=>menuGroups(props.groups,props.pinned))
const nav=ref<HTMLElement>(),panel=ref<HTMLElement>()
const open=ref(''), narrow=ref(false), ready=ref(false)
const left=ref(0),top=ref(0),arrow=ref(0)
const group=computed(()=>tree.value.find(g=>g.name===open.value))
const saved = inject(shortcutKey, null)
const shortcuts = computed(()=>saved?.shortcuts.value ?? [])
const isSaved = (key:string)=>shortcuts.value.some(s=>s.key===key)
const pinTip = (key:string,title:string)=>(isSaved(key)?'从常用移除':'固定到常用')+' · '+title
async function toggleShortcut(key:string){
 saved?.toggle(key)
 await nextTick()
 place()
}
const tips:Record<string,string>={
 experts:'选择专长与协作方式',memory:'查找运维经验和处理记录',versions:'查看备份与恢复版本','model-settings':'管理模型连接与会话偏好',
 groups:'按业务或集群组织主机',monitor:'资源趋势与采集设置','monitor-wall':'多台主机同屏查看',processes:'查看进程与占用',disks:'磁盘、分区与挂载',firewall:'管理端口和访问规则','ssh-management':'SSH 服务与登录记录','file-share':'管理共享目录和服务',toolbox:'系统配置与维护工具',
 websites:'站点与反向代理','website-caddy':'Caddy 代理站点','website-certificates':'管理 HTTPS 证书','website-templates':'静态站点模板','website-runtimes':'语言环境与 Tomcat','website-clusters':'多节点站点与发布状态',
 containers:'容器、镜像与编排',k8s:'管理集群与工作负载',vms:'虚拟机与宿主机资源',databases:'实例、账号与数据管理','database-wall':'多实例负载与趋势',
 apps:'查找应用与部署记录',releases:'发布版本与 Jenkins 构建',schedules:'管理定时任务和运行周期','script-library':'在目标主机执行脚本库中的只读脚本',
 inspection:'创建巡检策略并配置异常通知','automation-runs':'按主机、来源和结果查找执行记录',
 audit:'追溯操作与访问记录',notices:'查看站内消息与提醒','message-gateway':'管理 AI 消息通道与绑定','team-overview':'成员、资产与待办',teams:'成员、邀请与交接',approvals:'申请与审批记录','terminal-sessions':'实时会话和录像',notifications:'团队消息与通知',
 platform:'平台运行与用量概况',security:'安全检查与异常记录',analytics:'统计模型与用户用量',models:'模型接入与配额',permissions:'账号与操作权限',users:'账号资料和邀请',punishments:'查看与管理账号限制',
}
// 只移动选中背景，文字和命中区域保持稳定。
const selectedEntry = () => nav.value?.querySelector<HTMLElement>('.rz-entry[aria-current=page],.fly-trigger.sel')
watch(current, async (_, __, onCleanup) => {
 let stale = false
 onCleanup(() => { stale = true })
 const prior=selectedEntry()
 const previousBed=prior?.querySelector<HTMLElement>('.selection-bed')
 // 快速跨页面时从可见高亮的当前位置出发，避免上一条动画停留在旧菜单。
 const rect=(previousBed ?? prior)?.getBoundingClientRect()
 await nextTick()
 if(stale)return
 const entry=selectedEntry()
 if(prior!==entry)cancelSurface(previousBed)
 const pill=entry?.querySelector<HTMLElement>('.selection-bed')
 if(!entry || !rect || prior===entry || !pill || !rect.height) return
 const distance=rect.top-entry.getBoundingClientRect().top
 if(Math.abs(distance)<2)return
 animateSurface(pill,[
   {transform:'translateY('+distance+'px) scale(.98,.94)',opacity:.62},
   {transform:'translateY(0) scale(1)',opacity:1}
 ],Math.min(315,205+Math.abs(distance)*.28),'cubic-bezier(.2,.82,.25,1)')
})
let trigger:HTMLButtonElement|undefined
function close(restore=false){
 const old=trigger
 open.value='';ready.value=false;trigger=undefined
 if(restore)void nextTick(()=>old?.focus({preventScroll:true}))
}
function place(){
 const box=panel.value,anchor=trigger
 if(!box||!anchor||narrow.value||!open.value)return
 const r=anchor.getBoundingClientRect()
 const sidebar=nav.value?.closest('aside')?.getBoundingClientRect()
 const max=window.innerHeight-box.offsetHeight-12
 left.value=Math.round(Math.min((sidebar?.right??r.right)+8,window.innerWidth-box.offsetWidth-12))
 top.value=Math.round(Math.max(12,Math.min(max,r.top-46)))
 arrow.value=Math.max(24,Math.min(box.offsetHeight-24,r.top+r.height/2-top.value))
 ready.value=true
}
function focusAt(n:number){
 const options=panel.value?.querySelectorAll<HTMLButtonElement>('.fly-option')
 if(options?.length)options[(n+options.length)%options.length]?.focus()
}
function reveal(name:string,node:HTMLButtonElement,keyboard=false){
 if(open.value===name&&!keyboard){close();return}
 trigger=node
 ready.value=false;open.value=name
 void nextTick(()=>{
  if(trigger!==node||!open.value)return
  if(!narrow.value)place()
  else ready.value=true
  if(keyboard)void nextTick(()=>{if(ready.value && trigger===node)focusAt(0)})
 })
}
function choose(name:string){close();emit('navigate',name)}
function outside(e:Event){
 if(!open.value)return
 const target=e.target as Element|null
 if(target&&(target.closest('.fly-curtain')||(panel.value?.contains(target))||(nav.value?.contains(target)&&target.closest('.fly-trigger'))))return
 close()
}
function keys(e:KeyboardEvent){
 if(!open.value)return
 if(e.key==='Tab'&&!e.shiftKey&&e.target===panel.value?.querySelector('.fly-row:last-child .fly-pin')){
  e.preventDefault();close(true);return
 }
 if(e.key==='Escape'){e.preventDefault();e.stopPropagation();close(true);return}
 const list=Array.from(panel.value?.querySelectorAll('.fly-option')??[])
 const i=list.indexOf(e.target as Element)
 if(i<0)return
 const step=group.value&&group.value.items.length>=7&&!narrow.value?2:1
 if(e.key==='ArrowLeft'&&(step===1||i%2===0)){e.preventDefault();close(true);return}
 if(e.key==='Tab'&&((e.shiftKey&&i===0)||(!saved&&!e.shiftKey&&i===list.length-1))){e.preventDefault();close(true);return}
 if(step===2 && (e.key==='ArrowDown'||e.key==='ArrowUp')){
  e.preventDefault()
  const col=i%2, size=Math.ceil((list.length-col)/2)
  focusAt(((Math.floor(i/2)+(e.key==='ArrowDown'?1:-1)+size)%size)*2+col)
  return
 }
 const dest:Record<string,number>={Home:0,End:list.length-1,ArrowDown:i+step,ArrowUp:i-step,ArrowLeft:i-1,ArrowRight:i+1}
 if(e.key in dest){e.preventDefault();focusAt(dest[e.key])}
}
function resized(){
 const previous=narrow.value
 narrow.value=window.innerWidth<=900
 if(previous!==narrow.value)close()
 else if(open.value)void nextTick(place)
}
function lostFocus(){close()}
function clickGroup(g:string,e:MouseEvent){reveal(g,e.currentTarget as HTMLButtonElement)}
function groupKeys(g:string,e:KeyboardEvent){
 if(e.key==='ArrowRight'||e.key==='ArrowDown'){
  e.preventDefault();reveal(g,e.currentTarget as HTMLButtonElement,true)
 }
}
watch(()=>[route.fullPath,props.collapsed],()=>close())
watch(group,g=>{if(!g)close();else void nextTick(place)})
onMounted(()=>{
 narrow.value=window.innerWidth<=900
 document.addEventListener('pointerdown',outside,true);document.addEventListener('focusin',outside)
 document.addEventListener('keydown',keys,true)
 window.addEventListener('resize',resized);window.addEventListener('blur',lostFocus)
})
onBeforeUnmount(()=>{
 cancelSurface(selectedEntry()?.querySelector('.selection-bed'))
 document.removeEventListener('pointerdown',outside,true);document.removeEventListener('focusin',outside)
 document.removeEventListener('keydown',keys,true)
 window.removeEventListener('resize',resized);window.removeEventListener('blur',lostFocus)
})
</script>
<template>
<nav ref="nav" class="rz-nav" aria-label="工作区导航" @scroll.passive="!narrow&&close()">
 <div class="rz-caption">工作台</div>
 <button v-for="i in tree[0]?.items" :key="i.key" class="rz-entry" :title="i.key==='alerts'&&badges?.alerts?'待处理告警 '+badges.alerts+' 条':collapsed?i.title:undefined" :aria-label="i.title" :aria-current="i.key===current?'page':undefined" @click="choose(i.key)">
  <i class="selection-bed" aria-hidden="true"/><RIcon :name="i.icon"/><span>{{i.title}}</span><small v-if="badges?.[i.key]" :title="i.key==='alerts'?'待处理告警':undefined">{{badges[i.key]}}</small>
 </button>
 <section v-if="shortcuts.length" class="rz-saved" aria-label="常用功能">
  <div class="rz-caption bottom"><span>常用</span><RIcon name="pin" :size="13"/></div>
  <div v-for="i in shortcuts" :key="i.key" class="saved-tool">
    <button type="button" class="rz-entry" :aria-current="current===i.key?'page':undefined" :aria-label="i.title" :title="i.title" @click="choose(i.key)">
     <i class="selection-bed" aria-hidden="true"/><RIcon :name="i.icon"/><span>{{ i.title }}</span>
    </button>
    <button v-if="!collapsed" type="button" class="saved-remove" :aria-label="pinTip(i.key,i.title)" :title="pinTip(i.key,i.title)" @click="toggleShortcut(i.key)"><RIcon name="pin-off" :size="14"/></button>
  </div>
 </section>
 <div class="rz-caption bottom"><span>功能模块</span><button title="查找全部功能" aria-label="查找全部功能" @click="close();emit('search')"><RIcon name="grid-3x3" :size="15"/></button></div>
 <button v-for="g in tree.slice(1)" :key="g.name" class="rz-entry fly-trigger" :aria-label="g.name" :aria-expanded="open===g.name" :aria-controls="open===g.name?'zops-flyout':undefined" :class="{sel:!isSaved(current)&&g.items.some(i=>i.key===current)}" @keydown="groupKeys(g.name,$event)" @click="clickGroup(g.name,$event)">
  <i class="selection-bed" aria-hidden="true"/><RIcon :name="g.icon"/><span>{{g.name}}</span><RIcon name="chevron-right" :size="15"/>
 </button>
 <Teleport to="body">
  <button v-if="group && narrow" class="fly-curtain" type="button" tabindex="-1" aria-label="返回上一级导航" @click="close(true)"></button>
  <Transition name="sheet-dismiss">
  <section id="zops-flyout" v-if="group" ref="panel" class="module-fly" :class="{wide:group.items.length>=7,sheet:narrow,ready}" :aria-label="group.name+'子菜单'" :style="{top:top+'px',left:left+'px','--anchor':arrow+'px'}">
    <header><RIcon :name="group.icon" :size="17"/><b>{{group.name}}</b><button type="button" aria-label="关闭子菜单" @click="close(true)"><RIcon :size="15" name="x"/></button></header>
    <div class="fly-list">
     <div v-for="i in group.items" :key="i.key" class="fly-row">
     <button type="button" class="fly-option" :aria-current="i.key===current?'page':undefined" @click="choose(i.key)">
      <span class="fly-icon"><RIcon :name="i.icon" :size="18"/></span>
      <span class="fly-info"><b>{{i.title}}</b><small>{{tips[i.key]}}</small></span>
      <small v-if="badges?.[i.key]" class="fly-count">{{badges[i.key]}}</small>
      <RIcon v-else-if="i.key===current" name="check" :size="15"/>
     </button>
     <button v-if="saved" type="button" class="fly-pin" :aria-pressed="isSaved(i.key)" :title="pinTip(i.key,i.title)" :aria-label="pinTip(i.key,i.title)" @click="toggleShortcut(i.key)">
       <RIcon :name="isSaved(i.key)?'pin-off':'pin'" :size="15"/>
     </button>
     </div>
    </div>
    <small v-if="saved && !saved.persisted.value" class="save-note" role="status">浏览器存储不可用，常用入口仅在本次会话中保留。</small>
  </section>
  </Transition>
 </Teleport>
</nav>
</template>
