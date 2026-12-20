import type { WorkspaceNavGroup } from '@/components/layout/WorkspaceNav.vue'
export type Destination={key:string;title:string;icon:string}
const sections=[
 ['工作台','layout-grid','overview:layout-grid diagnose:sparkles hosts:server alerts:bell-ring terminal:square-terminal host-exec:folder-open'],
 ['团队协作','users-round','team-overview:layout-dashboard teams:users-round approvals:clipboard-check terminal-sessions:monitor-play notifications:bell'],
 ['AI 运维','sparkles','experts:users-round memory:book-open versions:file-clock model-settings:settings-2'],
 ['主机与系统','monitor','groups:folder-tree monitor:activity monitor-wall:monitor-play processes:cpu disks:hard-drive firewall:brick-wall ssh-management:key-round file-share:link-2 toolbox:wrench'],
 ['网站与环境','globe','websites:globe website-caddy:cloud website-certificates:file-key website-templates:layout-template website-runtimes:code-xml website-clusters:network'],
 ['容器与资源','boxes','containers:container k8s:hexagon vms:monitor databases:database database-wall:chart-column-big'],
 ['应用与发布','rocket','apps:store releases:rocket'],
 ['自动化','workflow','schedules:calendar-clock script-library:file-code inspection:clipboard-check automation-runs:history'],
 ['日志与消息','scroll-text','audit:scroll-text notices:mail message-gateway:messages-square'],
 ['平台管理','shield-check','platform:panels-top-left security:shield-check analytics:chart-column-big models:bot permissions:key-round users:user-cog punishments:ban']
]
export const pageSymbols = new Map<string,{icon:string;area:string}>()
for (const [area,,entries] of sections){
 for(const pair of entries.split(' ')){
   const [name,icon]=pair.split(':')
   pageSymbols.set(name,{icon,area})
 }
}
for (const [name,icon] of [['settings','settings-2'],['welcome','book-open'],['host-detail','server']]){
 pageSymbols.set(name,{icon,area:'工作台'})
}
export function menuGroups(groups: WorkspaceNavGroup[],pinned:string[][]=[]){
 const names=new Map<string,string>()
 function add([k,n]:string[]){if(k)names.set(k,n)}
 function read(g:WorkspaceNavGroup){g.items.forEach(add);g.children?.forEach(read)}
 groups.forEach(read);pinned.forEach(add)
 if(names.has('overview'))names.set('overview','运维总览')
 if(names.has('hosts')){names.set('groups','主机分组');names.set('website-clusters','网站集群');names.set('monitor-wall','主机监控大屏')}
 if(names.has('containers'))names.set('containers','容器管理')
 if(names.has('monitor'))names.set('monitor','资源监控')
 if(names.has('databases'))names.set('database-wall','数据库负载大屏')
 if(names.has('schedules')){
   names.set('script-library','脚本执行')
   names.set('inspection','AI 巡检')
   names.set('automation-runs','执行记录')
 }
 const teamInbox=names.has('notices') && names.has('teams')
 names.set('notices','消息中心')
 if(names.has('model-settings'))names.set('message-gateway','消息网关')
 return sections.map(([name,icon,items])=>({name,icon,items:items.split(' ').flatMap(item=>{
  const [route,ic]=item.split(':')
  if(teamInbox && route==='notices') return []
  const key=teamInbox && route==='notifications'?'notices':route
  const title=names.get(key)
  return title?[{key,title,icon:ic}]:[]
 })})).filter(s=>s.items.length)
}


export function navTarget(name:string) {
 return name==='message-gateway' ? { name:'model-settings',query:{tab:'gateway'} } : { name }
}
export function navSelection(route:{name?:unknown;query?:Record<string, unknown>}) {
 if(route.name==='model-settings' && route.query?.tab==='gateway')return 'message-gateway'
 return route.name==='host-detail'?'hosts':String(route.name)
}
