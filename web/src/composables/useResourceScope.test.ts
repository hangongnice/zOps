import { expect, it, vi } from 'vitest'
import { ref } from 'vue'
import { useActiveTeam } from './useActiveTeam'
import { useEdition } from './useEdition'
import { useResourceScope } from './useResourceScope'
import { teamKnowledgeDraft, takeTeamKnowledgeDraft } from '@/utils/resourceChat'

const currentRoute = ref({query: {scope: 'team'}})
vi.mock('vue-router', () => ({useRouter: () => ({currentRoute})}))

it('团队范围不能回退到全部，内置、个人与本组分开，个人版忽略团队参数', () => {
  const {setPlatformMode} = useEdition()
  setPlatformMode('enterprise')
  const {setActiveTeam} = useActiveTeam()
  const {within} = useResourceScope(true)
  const data = [{teamId:1},{teamId:2},{teamId:null},{teamId:null,isSystem:true}]
  setActiveTeam(null)
  expect(data.filter(within)).toEqual([])
  setActiveTeam(2)
  expect(data.filter(within)).toEqual([data[1]])
  setActiveTeam(1)
  expect(data.filter(within)).toEqual([data[0]])
  currentRoute.value.query.scope = 'private'
  expect(data.filter(within)).toEqual([data[2]])
  currentRoute.value.query.scope = 'builtin'
  expect(data.filter(within)).toEqual([data[3]])
  setPlatformMode('personal')
  expect(data.filter(within)).toEqual(data)
})

it('巡检经验仅供来源团队一次性领取，不把正文写进地址', () => {
  const issue = () => (teamKnowledgeDraft(9, '示例摘要') as {query:{fromInspection:string}}).query.fromInspection
  const id = issue()
  expect(id).not.toContain('示例摘要')
  expect(takeTeamKnowledgeDraft(id, 8)).toBeNull()
  expect(takeTeamKnowledgeDraft(id, 9)).toBe('示例摘要')
    expect(takeTeamKnowledgeDraft(id, 9)).toBeNull()
  const next = issue()
  expect(takeTeamKnowledgeDraft(next, 9)).toBe('示例摘要')
  expect(takeTeamKnowledgeDraft(next, 9)).toBeNull()
})
