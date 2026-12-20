import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import MdContent from './MdContent.vue'
import { takeLibraryDraft, takeQueryDraft, type SqlContext } from '@/utils/resourceChat'

const push = vi.hoisted(() => vi.fn())
vi.mock('vue-router', () => ({ useRouter: () => ({push}) }))
const scope: SqlContext = { hostId:14, instanceId:8, database:'catalog', engine:'mysql' }
const inspection = { sessionId:1, hosts:[{id:14,name:'数据主机'}], busy:false }
const fence = (lang: string, body: string) => ['```' + lang, body, '```'].join('\n')
const page = (lang: string, body: string, props: Partial<InstanceType<typeof MdContent>['$props']> = {}) =>
  mount(MdContent, { props: { text:fence(lang, body), interactive:true, materialOnly:true, sqlContext:scope, inspectionContext:inspection, ...props } })
const returnButton = (p: ReturnType<typeof page>) => p.findAll('button').find(b => b.text().includes('带回查询编辑器'))

afterEach(() => { push.mockClear() })

describe('材料解读回复的操作', () => {
  it('脚本材料中的 Shell 代码可预填脚本库，路由不携带正文', async () => {
    const w = page('bash', 'df -h', {sqlContext:undefined, scriptMaterial:true})
    await w.findAll('button').find(b => b.text() === '存为脚本')!.trigger('click')
    const [route] = push.mock.calls[0]
    expect(route).toEqual({name:'script-library', query:{draft:expect.any(String)}})
    expect(takeLibraryDraft(route.query.draft)).toBe('df -h')
    w.unmount()
  })
  it.each([
    ['sql','select id from services limit 5'],
    ['mysql','SHOW TABLES'],
    ['postgres','SELECT 8'],
  ])('SQL 来源允许带回 %s 代码块，路由不携带正文且草稿不能重复消费', async (lang, body) => {
    const w = page(lang,body)
    expect(w.get('pre code').text()).toBe(body)
    await returnButton(w)!.trigger('click')
    expect(push).toHaveBeenCalledOnce()
    const [route] = push.mock.calls[0]
    expect(route).toEqual({name:'databases', query:{draft:expect.any(String)}})
    expect(takeQueryDraft(route.query.draft)).toEqual({context:scope, text:body})
    expect(takeQueryDraft(route.query.draft)).toBeNull()
    w.unmount()
  })

  it.each([
    ['缺少 SQL 来源','sql','SELECT 2',{ sqlContext:undefined }],
    ['常规运维对话','sql','SELECT 2',{ materialOnly:false }],
    ['只读回放','sql','SELECT 2',{ interactive:false }],
    ['回复正在生成','sql','SELECT 2',{ inspectionContext:{...inspection,busy:true} }],
    ['JSON 代码块','json','SELECT 2',{}],
    ['写语句','sql','UPDATE services SET enabled = 0',{}],
    ['空语句','sql',' ',{}],
  ] as const)('%s 时不会带回草稿', async (_why,lang,body,props) => {
    const w = page(lang,body,props)
    const action = returnButton(w)
    if (action) {
      expect(action.attributes('disabled')).toBeDefined()
      await action.trigger('click')
    }
    expect(push).not.toHaveBeenCalled()
    w.unmount()
  })

  it('日志/SQL 材料里的 Shell 片段不出现共享脚本保存按钮，常规对话仍支持保存', () => {
    for (const sqlContext of [scope,undefined]) {
      const w = page('bash','df -h',{sqlContext})
      expect(w.get('pre code').text()).toBe('df -h')
      expect(w.findAll('button').some(b => b.text().includes('存为脚本'))).toBe(false)
      expect(returnButton(w)).toBeUndefined()
      w.unmount()
    }
    const normal = page('bash','df -h',{sqlContext:undefined,materialOnly:false})
    expect(normal.findAll('button').some(b=>b.text().includes('存为脚本'))).toBe(true)
    normal.unmount()
  })
})
