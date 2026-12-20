import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { useEdition } from '@/composables/useEdition'

const api = vi.hoisted(() => ({ get: vi.fn(), save: vi.fn(), getPortal: vi.fn(), savePortal: vi.fn(), error: vi.fn(), success: vi.fn() }))
vi.mock('@/api/system', () => ({ getDeploymentMode: api.get, saveDeploymentMode: api.save }))
vi.mock('@/api/setting', () => ({ getTeamPortal: api.getPortal, saveTeamPortal: api.savePortal }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: api.error, success: api.success } }))
import SettingDeploymentModeCard from './SettingDeploymentModeCard.vue'

describe('全平台运行模式', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    setActivePinia(createPinia())
    useEdition().setPlatformMode('')
  })

  it('普通成员没有切换按钮，旧个人偏好不能覆盖平台模式', async () => {
    localStorage.setItem('aiops.mode', 'personal')
    api.get.mockResolvedValue({ code: 0, data: { mode: 'enterprise', admin: false } })
    const page = mount(SettingDeploymentModeCard)
    await flushPromises()
    expect(page.findAll('button')).toHaveLength(0)
    expect(useEdition().enterprise.value).toBe(true)
    expect(api.save).not.toHaveBeenCalled()
  })

  it.each(['personal', 'enterprise'] as const)('已部署的 %s 只展示版本，不允许跨版本写入', async (mode) => {
    api.get.mockResolvedValue({ code: 0, data: { mode, admin: mode === 'enterprise' } })
    const page = mount(SettingDeploymentModeCard)
    await flushPromises()
    expect(page.findAll('button')).toHaveLength(0)
    expect(page.get('.mode-chip').text()).toBe(mode === 'personal' ? '个人版' : '团队版')
    expect(api.getPortal).not.toHaveBeenCalled()
    expect(api.save).not.toHaveBeenCalled()
  })

  it('个人版管理人保存团队版入口，当前版本仍为个人版', async () => {
    api.get.mockResolvedValue({ code: 0, data: { mode: 'personal', admin: false } })
    api.getPortal.mockResolvedValue({ code: 0, data: { enabled: false, url: '', fallbackConfigured: true } })
    api.savePortal.mockResolvedValue({ code: 0, data: { enabled: true, url: 'https://custom.example.test/login', fallbackConfigured: true } })
    const page = mount(SettingDeploymentModeCard, { props: { canManageTeamPortal: true } })
    await flushPromises()
    await page.get('input[role="switch"]').setValue(true)
    await page.get('input[type="url"]').setValue('https://custom.example.test')
    await page.get('form').trigger('submit')
    await flushPromises()
    expect(api.savePortal).toHaveBeenCalledWith({ enabled: true, url: 'https://custom.example.test' })
    expect(page.get('.mode-chip').text()).toBe('个人版')
    expect(api.save).not.toHaveBeenCalled()
  })

  it('没有部署地址时也可以开启并保存空地址', async () => {
    api.get.mockResolvedValue({ code: 0, data: { mode: 'personal', admin: false } })
    api.getPortal.mockResolvedValue({ code: 0, data: { enabled: false, url: '', fallbackConfigured: false } })
    api.savePortal.mockResolvedValue({ code: 0, data: { enabled: true, url: '', fallbackConfigured: false } })
    const page = mount(SettingDeploymentModeCard, { props: { canManageTeamPortal: true } })
    await flushPromises()
    expect(page.get('input[type="url"]').attributes('required')).toBeUndefined()
    expect(page.get('input[role="switch"]').attributes('disabled')).toBeUndefined()
    await page.get('input[role="switch"]').setValue(true)
    expect(page.get('button[type="submit"]').attributes('disabled')).toBeUndefined()
    await page.get('form').trigger('submit')
    await flushPromises()
    expect(api.savePortal).toHaveBeenCalledWith({ enabled: true, url: '' })
    expect(page.get('.portal-status').text()).toBe('开关已开启，登录入口待配置地址')
  })

  it('已开启且地址为空时，刷新后仍可再次保存', async () => {
    const saved = { code: 0, data: { enabled: true, url: '', fallbackConfigured: false } }
    api.get.mockResolvedValue({ code: 0, data: { mode: 'personal', admin: false } })
    api.getPortal.mockResolvedValue(saved)
    api.savePortal.mockResolvedValue(saved)
    const page = mount(SettingDeploymentModeCard, { props: { canManageTeamPortal: true } })
    await flushPromises()
    expect(page.get('button[type="submit"]').attributes('disabled')).toBeUndefined()
    await page.get('form').trigger('submit')
    await flushPromises()
    expect(api.savePortal).toHaveBeenCalledWith({ enabled: true, url: '' })
    expect(api.success).toHaveBeenCalledWith('团队版入口设置已保存')
  })
  it('重新检测反映真实团队状态，保留地址草稿',async()=>{
    api.get.mockResolvedValue({code:0,data:{mode:'personal',admin:false}})
    const value={ enabled:true, url:'', fallbackConfigured:true }
    api.getPortal.mockResolvedValueOnce({code:0,data:{...value,desktopTeam:{phase:'offline',url:'',registrationEnabled:false}}})
      .mockResolvedValueOnce({code:0,data:{...value,desktopTeam:{phase:'setup',url:'http://localhost:48082/register?edition=enterprise',registrationEnabled:false}}})
    const page=mount(SettingDeploymentModeCard,{props:{canManageTeamPortal:true}})
    await flushPromises()
    expect(page.text()).toContain('服务未连接')
    await page.get('.portal-links button').trigger('click')
    await flushPromises()
    expect(page.get('.portal-links a').attributes('href')).toBe('http://localhost:48082/register?edition=enterprise')
    expect(page.text()).toContain('等待初始化')
    await page.get('input[type="url"]').setValue('https://custom.example.test/login')
    expect(page.find('.portal-links').exists()).toBe(false)
    expect(api.savePortal).not.toHaveBeenCalled()
    page.unmount()
  })
})
