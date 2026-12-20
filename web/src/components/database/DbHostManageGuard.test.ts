import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { installElementPlus } from '@/plugins/element-plus'

const mocks = vi.hoisted(() => ({
  terminalTicket: vi.fn(),
  hostDbRemoteAccess: vi.fn(),
  hostDbRootPassword: vi.fn(),
}))

vi.mock('@/api/terminal', () => ({ terminalTicket: mocks.terminalTicket }))
vi.mock('@/api/database', () => ({
  hostDbRemoteAccess: mocks.hostDbRemoteAccess,
  hostDbRootPassword: mocks.hostDbRootPassword,
}))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))

import DbConnDrawer from './DbConnDrawer.vue'
import DbTerminalDrawer from './DbTerminalDrawer.vue'

describe('数据库主机管理权隔离（团队普通成员）', () => {
  it('DbConnDrawer 在 canManage=false 时隐藏重置 root 密码与远程访问开关', async () => {
    const wrapper = mount(DbConnDrawer, {
      props: {
        modelValue: true,
        engine: 'mysql',
        from: 'local',
        hostId: 7,
        hostAddress: '10.0.0.7',
        hostName: 'team-prod-01',
        port: 3306,
        running: true,
        remoteAccess: false,
        target: { engine: 'mysql', source: 'docker', name: 'mysql', port: 3306 },
        canManage: false,
      },
      global: { plugins: [{ install: installElementPlus }], stubs: { teleport: true } },
    })
    await flushPromises()
    expect(wrapper.text()).not.toContain('重置 root 密码')
    expect(wrapper.text()).toContain('仅限团队管理员操作')
    wrapper.unmount()
  })

  it('DbTerminalDrawer 在 canManage=false 时不请求终端票据并提示仅限团队管理员', async () => {
    mocks.terminalTicket.mockReset()
    const wrapper = mount(DbTerminalDrawer, {
      props: {
        modelValue: false,
        hostId: 7,
        engine: 'mysql',
        serviceName: 'mysql',
        target: { engine: 'mysql', source: 'docker', name: 'mysql', port: 3306 },
        canManage: false,
      },
      global: { plugins: [{ install: installElementPlus }], stubs: { teleport: true } },
    })
    await wrapper.setProps({ modelValue: true })
    await flushPromises()
    expect(mocks.terminalTicket).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('团队共享主机仅限团队管理员使用')
    wrapper.unmount()
  })
})
