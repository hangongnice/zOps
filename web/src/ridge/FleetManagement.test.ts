import { afterEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, mount, RouterLinkStub } from '@vue/test-utils'
import type { Host } from '@/api/host'
import type { HostGroup } from '@/api/hostGroup'
import type { HostSummary } from '@/api/monitor'
import Fleet from './Fleet.vue'

vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ username: 'host-list-test' }) }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))
enableAutoUnmount(afterEach)

const global = { stubs: { RouterLink: RouterLinkStub } }
const rows = Array.from({ length: 10 }, (_, index) => ({
  hostId: index + 1, name: 'node-' + (index + 1), address: 'node-' + index + '.example.test:2222',
  status: index === 1 ? 'offline' : 'online', openAlerts: index === 0 ? 2 : 0, cpu: index, mem: null, disk: 18,
} as HostSummary))
const assets = rows.map(({hostId}) => ({
  id: hostId, owner: hostId <= 2 ? '林澈' : '苏言', env: hostId === 1 ? '生产' : '测试',
  tags: hostId === 2 ? 'backup,west' : '', hostKeyFp: 'test-only',
} as Host))

it('资源组内状态计数独立于搜索，指纹与告警变更后重新计算', async () => {
  const groups = [{id:1,name:'测试组',hostIds:[1,2]}] as HostGroup[]
  const page = mount(Fleet, {props:{rows,assets,groups},global})
  const totals = () => page.findAll('.fleet-filters strong').map(node => Number(node.text()))
  await page.get('[aria-label="选择资源组"]').setValue('1')
  expect(totals()).toEqual([2,1,1,1,0])
  await page.get('input[type=search]').setValue('node-2')
  expect(totals()).toEqual([2,1,1,1,0])
  await page.setProps({assets:assets.map(h=>h.id===1?{...h,hostKeyFp:''}:h)})
  expect(totals()).toEqual([2,0,1,1,1])
  await page.setProps({rows:rows.map(h=>({...h,openAlerts:0}))})
  expect(totals()).toEqual([2,0,0,1,1])
  await page.get('.fleet-filters .unknown').trigger('click')
  expect(page.findAll('.record')).toHaveLength(0)
  await page.get('input[type=search]').setValue('')
  expect(page.get('.record').text()).toContain('node-1')
})

it('名称按中文数字排序并在第三次点击后恢复原始顺序', async () => {
  const names=['主机10','主机2','主机02','主机1']
  const input=names.map((name,i)=>({...rows[i],name}))
  const page=mount(Fleet,{props:{rows:input},global})
  const displayed=()=>page.findAll('.host-name').map(node=>node.text())
  const sort=page.get('.heading button')
  await sort.trigger('click')
  expect(displayed()).toEqual(['主机1','主机2','主机02','主机10'])
  await sort.trigger('click')
  expect(displayed()).toEqual(['主机10','主机2','主机02','主机1'])
  await sort.trigger('click')
  expect(displayed()).toEqual(names)
  expect(input.map(h=>h.name)).toEqual(names)
})

it('按负责人、环境、标签搜索，支持告警组合和再次点击取消', async () => {
  const page = mount(Fleet, { props: { rows, assets }, global })
  const search = page.get('input[type=search]')
  const alarm = page.get('.fleet-filters .alarm')
  await search.setValue('林澈')
  expect(page.findAll('.record')).toHaveLength(2)
  await alarm.trigger('click')
  expect(page.get('.fleet-match').text()).toContain('匹配 1 台，共 10 台')
  expect(page.get('.record').text()).toContain('告警 2')
  await alarm.trigger('click')
  expect(alarm.attributes('aria-pressed')).toBe('false')
  await search.setValue('生产')
  expect(page.get('.record').text()).toContain('node-1')
  await search.setValue('WEST')
  expect(page.get('.record').text()).toContain('node-2')
  await page.get('.fleet-match button').trigger('click')
  expect(page.findAll('.record')).toHaveLength(8)
  expect(page.find('.fleet-match').exists()).toBe(false)
})

it('跳页后按状态筛选，回到首屏且保留正确端口和零值', async () => {
  const page = mount(Fleet, { props: { rows, assets }, global })
  await page.get('.fleet-page select').setValue('2')
  expect(page.findAll('.record')).toHaveLength(2)
  await page.get('.fleet-filters .online').trigger('click')
  expect(page.get('.fleet-page').text()).toContain('1 / 2')
  expect(page.get('.metric-number').text()).toBe('0.0%')
  expect(page.get('.fleet-endpoint span:last-child').text()).toBe(':2222')
})

it('无监控数据时保留资产语义，过期的采集时间单独标识', async () => {
  const page = mount(Fleet, { props: { rows: [], assets }, global })
  expect(page.text()).toContain('尚无监控数据')
  expect(page.text()).not.toContain('暂无可管理的主机')
  await page.setProps({ rows: [{ ...rows[0]!, stale: true, collectedAt: '2026-12-26T00:00:00Z' }] })
  expect(page.get('time').text()).toContain('数据过期')
  await page.setProps({ rows: [{ ...rows[0]!, collectedAt: 'invalid' }] })
  expect(page.get('time').text()).toBe('—')
})

it('总览保留全部主机供滚动浏览，隐藏主机管理专属工具栏和翻页', () => {
  const page = mount(Fleet, { props: { rows, short: true }, global })
  expect(page.findAll('.fleet-table .rz-hrow.record')).toHaveLength(rows.length)
  expect(page.findAll('.record').at(-1)?.text()).toContain(rows.at(-1)!.name)
  expect(page.find('.fleet-filters').exists()).toBe(false)
  expect(page.find('.fleet-page').exists()).toBe(false)
  expect(page.text()).toContain('查看全部')
})
