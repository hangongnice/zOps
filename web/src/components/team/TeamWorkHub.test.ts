import { beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'
import TeamWorkHub from './TeamWorkHub.vue'
import KnowledgeQueue from './KnowledgeQueue.vue'
import ChangeTimeline from './ChangeTimeline.vue'
import { getBoard, openChange, getChange, listProposals, decideProposal, updateChange } from '@/api/teamWork'

const currentRoute=ref({fullPath:'/team-overview',query:{panel:'alerts'}})
const push=vi.fn()
vi.mock('vue-router',()=>({useRouter:()=>({currentRoute,push,replace:vi.fn()})}))
vi.mock('@/api/teamWork',async importActual=>({
  ...(await importActual<typeof import('@/api/teamWork')>()),
  getBoard:vi.fn(),openChange:vi.fn(),getChange:vi.fn(),listProposals:vi.fn(),decideProposal:vi.fn(),updateChange:vi.fn()
}))
const global={stubs:{
  'el-dialog':{props:['modelValue'],template:'<div v-if="modelValue"><slot/></div>'},
  HandoffDetailDialog:true,
}}
const card={id:17,hostId:6,hostName:'边缘节点',alertId:8,state:'OPEN' as const,title:'磁盘告警',ownerId:9,ownerName:'张三',updatedAt:'',revision:3}
const board={role:'OPERATOR' as const,me:9,people:[],alerts:[{id:8,hostId:6,hostName:'边缘节点',rule:'磁盘告警',priority:'P1',status:'open',lastAt:''}],changes:[]}
const draft={authorId:9,author:'张三',state:'PENDING' as const,symptom:'空间不足',verification:'核对容量',rootCause:'临时文件未清理',id:4,revision:1,changeId:17,previousId:null,reviewer:null,memoryId:null,reviewNote:null,createdAt:'',reviewedAt:null}
const ok=<T,>(data:T)=>({code:0,data,message:''})
beforeEach(()=>{
  vi.clearAllMocks()
  vi.mocked(getBoard).mockResolvedValue(ok(board))
  vi.mocked(openChange).mockResolvedValue(ok(card))
  vi.mocked(listProposals).mockResolvedValue(ok([draft]))
  vi.mocked(getChange).mockResolvedValue(ok({change:card,steps:[],alertStatus:'open'}))
})
it('从本组告警认领，只提交目标主机和告警，不发起执行',async()=>{
  const w=mount(TeamWorkHub,{props:{teamId:1,hosts:[],role:'OPERATOR'},global})
  await flushPromises()
  await w.get('.work-row button').trigger('click')
  await flushPromises()
  expect(openChange).toHaveBeenCalledWith(1,{hostId:6,alertId:8})
  expect(push).toHaveBeenCalledWith({name:'team-overview',query:{panel:'changes',change:'17'}})
  w.unmount()
})
it('只读成员不能认领或进入投稿队列',async()=>{
  vi.mocked(getBoard).mockResolvedValueOnce(ok({...board,role:'READONLY'}))
  const w=mount(TeamWorkHub,{props:{teamId:1,hosts:[],role:'READONLY'},global})
  await flushPromises()
  expect(w.find('.work-row button').exists()).toBe(false)
  expect(w.text()).not.toContain('我的投稿')
  w.unmount()
})
it('负责人提交进展时带上读到的版本，告警未恢复时不能直接关单',async()=>{
  vi.mocked(updateChange).mockResolvedValue(ok(card))
  const w=mount(ChangeTimeline,{props:{teamId:1,board,id:17},global})
  await flushPromises()
  expect(w.text()).not.toContain('完成变更')
  await w.findAll('button').find(b=>b.text()==='记录进展')!.trigger('click')
  await w.get('textarea').setValue('已核对容量')
  await w.get('form').trigger('submit')
  expect(updateChange).toHaveBeenCalledWith(1,card,'NOTE','已核对容量',undefined)
  w.unmount()
})
it('组长不能审核自己的投稿，其他组长退回时必须填写理由',async()=>{
  const w=mount(KnowledgeQueue,{props:{teamId:1,board:{...board,role:'ADMIN'}},global})
  await flushPromises()
  expect(w.text()).not.toContain('通过并发布')
  expect(w.text()).toContain('撤回投稿')
  await w.setProps({board:{...board,role:'ADMIN',me:22}})
  await w.findAll('button').find(b=>b.text()==='退回修订')!.trigger('click')
  expect(w.get('form .sk-btn-primary').attributes('disabled')).toBeDefined()
  vi.mocked(decideProposal).mockResolvedValue(ok({...draft,state:'RETURNED'}))
  await w.get('textarea').setValue('补充验证日期')
  await w.get('form').trigger('submit')
  expect(decideProposal).toHaveBeenCalledWith(1,4,'RETURN','补充验证日期')
  w.unmount()
})
