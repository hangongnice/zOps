import { mount, flushPromises } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { expect, it } from 'vitest'
import View from './ReleaseWorkspaceView.vue'

it('在部署与 Jenkins 之间切换，保留所选主机且只挂载当前分区', async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/releases', name: 'releases', component: View }] })
  await router.push('/releases?tab=sites&groupId=8&host=1')
  const page = mount(View, { global: { plugins: [router], stubs: {
    ReleaseView: { template: '<section data-test="release"><slot name="tabs" :host-id="2" /></section>' },
    ManagedServiceView: { name: 'ManagedServiceView', props: ['service'], template: '<section data-test="service"><slot name="tabs" :host-id="2" /></section>' },
  } } })
  await page.findAll('button').find(b => b.text() === 'Jenkins 构建')!.trigger('click'); await flushPromises()
  expect(router.currentRoute.value.query).toEqual({ tab: 'jenkins', host: '2' })
  expect(page.find('[data-test="release"]').exists()).toBe(false)
  expect(page.getComponent({ name: 'ManagedServiceView' }).props('service')).toBe('jenkins')
  await page.findAll('button').find(b => b.text() === '部署与版本')!.trigger('click'); await flushPromises()
  expect(router.currentRoute.value.query).toEqual({ host: '2' })
  expect(page.find('[data-test="service"]').exists()).toBe(false)
  expect(page.find('[data-test="release"]').exists()).toBe(true)
  page.unmount()
})
