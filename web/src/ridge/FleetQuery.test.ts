import { expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import type { HostSummary } from '@/api/monitor'
import Fleet from './Fleet.vue'

vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({username:'fleet_test'}) }))

it('从链接恢复筛选、排序及页码，搜索重置分页，后退恢复原列表且不覆盖入口参数', async () => {
  const router = createRouter({ history:createMemoryHistory(), routes:[
    { path:'/hosts', name:'hosts', component:Fleet },
    { path:'/other', name:'other', component:{template:'<div/>'} },
  ] })
  await router.push('/hosts?state=online&sort=-cpu&page=2&source=home#list')
  const rows = Array.from({length:12}, (_,i) => ({
    hostId:i+1, name:'server-' + (i+1), address:'demo', cpu:i, status:'online', openAlerts:0,
  } as HostSummary))
  const page = mount(Fleet, { props:{rows:[]}, global:{plugins:[router]} })
  try {
    await page.setProps({ rows })
  await flushPromises()
  const input = page.get<HTMLInputElement>('input[type=search]')
    expect(page.text()).toContain('server-4')
    expect(page.text()).not.toContain('server-12')
    await input.setValue('server-11')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({state:'online', sort:'-cpu', q:'server-11', source:'home'})
    expect(router.currentRoute.value.hash).toBe('#list')
    await router.push('/hosts?state=offline&page=bad&sort=invalid')
    await flushPromises()
    expect(input.element.value).toBe('')
    expect(page.text()).toContain('没有符合条件的主机')
    router.back()
    await flushPromises()
    expect(input.element.value).toBe('server-11')
    await router.push('/other')
    await input.setValue('hidden')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/other')
  } finally { page.unmount() }
})
