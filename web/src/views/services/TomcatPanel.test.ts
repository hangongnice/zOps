import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import TomcatPanel from './TomcatPanel.vue'
import { probeTomcat, operateTomcat } from '@/api/tomcat'
import { ElMessageBox } from '@/plugins/element-plus'
import type { Host } from '@/api/host'
vi.mock('@/api/tomcat', () => ({ probeTomcat: vi.fn(), operateTomcat: vi.fn() }))
vi.mock('@/plugins/element-plus', () => ({ ElMessageBox: { confirm: vi.fn() } }))
const instance = {
  unit: 'tomcat.service',
  identity: 'a'.repeat(64),
  base: '/opt/tomcat',
  home: '/opt/tomcat',
  version: 'Apache Tomcat/10',
  state: 'active',
  subState: 'running',
  pid: '20',
  managerDetail: 'Manager 未授权',
  apps: [{ name: 'ROOT', path: '/opt/tomcat/webapps/ROOT', state: 'UNKNOWN', source: '部署目录' }],
}
beforeEach(() => {
  vi.clearAllMocks()
  vi.mocked(probeTomcat).mockResolvedValue({ instances: [instance], detail: '已检测', canOperate: true })
  vi.mocked(ElMessageBox.confirm).mockResolvedValue('confirm' as never)
})
describe('Tomcat 实例', () => {
  it('部署目录不冒充应用已运行', async () => {
    const wrapper = mount(TomcatPanel, { props: { host: { id: 1, name: '主机' } as Host } })
    await flushPromises()
    expect(wrapper.text()).toContain('未验证')
    expect(wrapper.text()).not.toContain('运行中')
    wrapper.unmount()
  })
  it('确认操作提交实例指纹并展示回读状态', async () => {
    vi.mocked(operateTomcat).mockResolvedValue({
      instances: [{ ...instance, state: 'inactive', subState: 'dead', pid: '0' }],
      detail: '已检测',
      canOperate: true,
    })
    const wrapper = mount(TomcatPanel, { props: { host: { id: 1, name: '主机' } as Host } })
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((x) => x.text() === '停止实例')!
      .trigger('click')
    await flushPromises()
    expect(operateTomcat).toHaveBeenCalledWith(1, 'tomcat.service', instance.identity, 'stop')
    expect(wrapper.text()).toContain('inactive / dead')
    wrapper.unmount()
  })
  it('等待用户确认时切换主机不会发送旧目标操作', async () => {
    let resolve!: (value: { action: 'confirm' }) => void
    vi.mocked(ElMessageBox.confirm).mockReturnValue(
      new Promise<{ action: 'confirm' }>((r) => {
        resolve = r
      }) as ReturnType<typeof ElMessageBox.confirm>,
    )
    const wrapper = mount(TomcatPanel, { props: { host: { id: 1, name: '主机' } as Host } })
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((x) => x.text() === '重启实例')!
      .trigger('click')
    await wrapper.setProps({ host: { id: 2, name: '其他' } as Host })
    resolve({ action: 'confirm' })
    await flushPromises()
    expect(operateTomcat).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
