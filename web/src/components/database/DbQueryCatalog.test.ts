import { mount } from '@vue/test-utils'
import { expect, it } from 'vitest'
import DbQueryCatalog from './DbQueryCatalog.vue'

it('切换数据库清空筛选，点击数据表仅请求预览，查询中不可覆盖当前草稿', async () => {
  const view = mount(DbQueryCatalog, { props:{
    databases:['demo','next'], currentDb:'demo', tables:['Example','Other'],
    tablesLoading:false, tablesError:'', querying:false,
  } })
  await view.get('input').setValue('exam')
  expect(view.findAll('.table-chip')).toHaveLength(1)
  await view.get('.table-chip').trigger('click')
  expect(view.emitted('preview')).toEqual([['Example']])
  await view.get('select').setValue('next')
  expect(view.emitted('select')).toEqual([['next']])
  await view.setProps({ currentDb:'next', querying:true })
  expect(view.findAll('.table-chip')).toHaveLength(2)
  expect(view.get('.table-chip').attributes('disabled')).toBeDefined()
  view.unmount()
})
