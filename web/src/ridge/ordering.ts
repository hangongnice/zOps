import type {HostSummary} from '@/api/monitor'
export type Column='cpu'|'mem'|'disk'|'name'
export type SortRule={column:Column;asc:boolean}
const compareNames = new Intl.Collator('zh', {numeric:true}).compare
export function cycle(list:SortRule[],column:Column){
 const previous=list.find(r=>r.column===column)
 const remaining=list.filter(r=>r.column!==column)
 const first=column==='name'
 if(previous&&list[0]===previous&&previous.asc!==first)return remaining
 const asc=previous&&list[0]===previous?!previous.asc:first
 return [{column,asc},...remaining]
}
export function compareHosts(a:HostSummary,b:HostSummary,order:SortRule[]){
 for(const rule of order){
  const left=a[rule.column],right=b[rule.column]
  if(left===right)continue
  if(left==null||right==null)return left==null?1:-1
  const diff=typeof left==='string'?compareNames(left,String(right)):left-Number(right)
  if(diff)return (rule.asc?1:-1)*diff
 }
 return 0
}

export function searchScope(value:string){
 const match=/^\s*(host|主机|page|功能)[:：]\s*(.*)$/i.exec(value)
 if(!match)return null
 return {scope:/^(host|主机)$/i.test(match[1])?2:1,text:match[2]}
}

