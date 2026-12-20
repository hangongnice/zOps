// @vitest-environment jsdom
import { expect, it } from 'vitest'
import { takeWebsiteDraft, websiteDraft } from './websiteDraft'

it('建站参数只在当前窗口消费一次并保留目标主机', () => {
  const form = {name:'demo', domains:'demo.local', type:'static', rootPath:'/var/www/demo', upstream:'', port:8080}
  const route = websiteDraft(7, 'json', JSON.stringify(form))
  expect(JSON.stringify(route)).not.toContain('demo.local')
  expect(takeWebsiteDraft(route.query.draft)).toMatchObject({hostId:7, draft:{form}})
  expect(takeWebsiteDraft(route.query.draft)).toBeNull()
  expect(() => websiteDraft(7, 'json','{}')).toThrow('请核对')
})

it('网页预览保留内嵌样式，移除脚本、跳转与表单，并限制外部加载', () => {
  const route = websiteDraft(3,'html','<html><head><style>p{color:red}</style><meta http-equiv="refresh" content="0"></head><body><script>42</script><form></form><p>页面草稿</p></body></html>')
  const item = takeWebsiteDraft(route.query.draft)!
  expect('html' in item.draft).toBe(true)
  if (!('html' in item.draft)) throw Error('缺少预览')
  expect(item.draft.html).toContain('Content-Security-Policy')
  expect(item.draft.html).toContain('页面草稿')
  expect(item.draft.html).toContain('p{color:red}')
  expect(item.draft.html).not.toMatch(/<script|<form|http-equiv="refresh"/i)
})
