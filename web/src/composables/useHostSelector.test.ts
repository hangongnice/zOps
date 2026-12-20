import { defineComponent, h } from 'vue'
import { mount, flushPromises } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { expect, it, vi } from 'vitest'
import { useHostSelector } from './useHostSelector'
vi.mock('@/api/host', () => ({ listHosts: async () => ({code:0, data:[{id:1},{id:2}]}) }))

it('同页复用时验证主机，失效链接可重选，冲突参数不回退首台', async () => {
  const targets: number[] = []
  let state!: ReturnType<typeof useHostSelector>
  const view = defineComponent({ setup() {
    state = useHostSelector(() => { targets.push(state.hostId.value!) }, {page:'versions'})
    return () => h('div')
  } })
  const router = createRouter({ history:createMemoryHistory(), routes:[{path:'/versions',name:'versions',component:view}] })
  await router.push('/versions?host=2')
  const wrapper = mount(view,{global:{plugins:[router]}})
  await flushPromises()
  await router.replace('/versions?host=1&hostId=2')
  await flushPromises()
  expect(state.hostId.value).toBeNull()
  await state.selectHost(1)
  await flushPromises()
  expect(router.currentRoute.value.query).toEqual({hostId:'1'})
  expect(targets).toEqual([2,1])
  wrapper.unmount()
})
