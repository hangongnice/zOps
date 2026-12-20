import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'

const state=vi.hoisted(()=>({personal:true, admin:false, capability:vi.fn(), all:vi.fn(), update:vi.fn(), loadMail:vi.fn()}))
vi.mock('@/api/setting',()=>({getMySetting:state.capability,getFullSetting:state.all,updateSetting:state.update}))
vi.mock('@/stores/auth',()=>({useAuthStore:()=>({username:'alice',nickname:'Alice',loggedIn:true,admin:state.admin,setAdmin:vi.fn(),setNickname:vi.fn()})}))
vi.mock('@/composables/useEdition',async()=>{const {computed}=await import('vue');return {useEdition:()=>({personal:computed(()=>state.personal),enterprise:computed(()=>!state.personal),edition:computed(()=>state.personal?'personal':'enterprise')})}})
vi.mock('@/plugins/element-plus',()=>({ElMessage:{error:vi.fn(),success:vi.fn(),warning:vi.fn()},ElMessageBox:{}}))
vi.mock('@/composables/useDraftGuard',()=>({useDraftGuard:()=>({markSaved:vi.fn(),markAllSaved:vi.fn()})}))
vi.mock('@/composables/useSettingsProfile',()=>({useSettingsProfile:()=>({me:{username:'alice',email:'alice@example.com'},profileForm:{},profileSaving:false,loadMe:async()=>state.admin,snapshot:()=>({})})}))
vi.mock('@/composables/useSettingsPassword',()=>({useSettingsPassword:()=>({passwordForm:{},passwordSaving:false,snapshot:()=>({})})}))
vi.mock('@/composables/useSettingsMail',()=>({useSettingsMail:()=>({myMail:{},adminSnapshot:()=>({}),mySnapshot:()=>({}),loadMyMail:async()=>{},loadMail:state.loadMail})}))
vi.mock('@/composables/useSettingsLlm',()=>({useSettingsLlm:()=>({snapshot:()=>({}),myWebSearchKey:'',loadMyLlm:async()=>{},loadMyModels:async()=>{}})}))
import router from '@/router'
import SettingView from '@/views/team/SettingView.vue'
import { ElMessage } from '@/plugins/element-plus'

async function page(){
  await router.push('/settings');await router.isReady()
  const wrapper=shallowMount(SettingView,{attachTo:document.body,global:{plugins:[router],stubs:{
    PanelCard:{template:'<section><slot /></section>'},
    ModuleTabs: false,
    PageHeader: false,
    ResourceHeading: false,
    SettingRegistrationCard: false,
    SettingGlobalApprovalCard:{template:'<div>全局默认审批模式</div>'},
  }}})
  await flushPromises();return wrapper
}
beforeEach(()=>{
  vi.clearAllMocks();state.personal=true;state.admin=false
  state.capability.mockReset().mockResolvedValue({code:0,data:{canWriteSharedSettings:true,platformCapabilities:{managedEnabled:false,releaseEnabled:false,mailEnabled:true,mailConfigured:true}}})
  state.all.mockReset().mockResolvedValue({code:0,data:{'agent.approval_mode':'default',approvalModes:[],guardAsk:'ask-rule',guardAllow:'',guardDeny:'deny-rule'}})
  state.update.mockReset().mockResolvedValue({code:0,data:{}})
  state.loadMail.mockReset().mockResolvedValue(undefined)
})
it('同一设置页切走后，个人信息链接可以再次直达账号安全', async () => {
  const w = await page()
  const tab = (label: string) => w.findAll('.p-tab').find(button => button.text() === label)!
  await router.push('/settings?section=account')
  expect(tab('账号安全').classes()).toContain('is-on')
  await tab('外观设置').trigger('click')
  await flushPromises()
  expect(tab('外观设置').classes()).toContain('is-on')
  expect(router.currentRoute.value.query.section).toBeUndefined()
  await router.push('/settings?section=account')
  expect(tab('账号安全').classes()).toContain('is-on')
  w.unmount()
})

it('外观快捷入口和窄屏分类共用选择状态，切换时清除旧定位', async()=>{
  const w=await page()
  await router.push('/settings?section=appearance')
  await flushPromises()
  const selector=w.get<HTMLSelectElement>('.settings-compact select')
  expect(selector.element.value).toBe('appearance')
  expect(selector.element.options).toHaveLength(7)
  await selector.setValue('shared-safety')
  await flushPromises()
  expect(w.get('.p-tab.is-on').text()).toBe('共享安全')
  expect(w.get('#shared-guard-form').isVisible()).toBe(true)
  expect(router.currentRoute.value.query.section).toBeUndefined()
  w.unmount()
})

describe('品牌与注册的保存入口', () => {
  it('邮件未就绪时不能开启需要验证的注册，并可直接进入邮件服务', async () => {
    state.capability.mockResolvedValue({code:0,data:{canWriteSharedSettings:true,platformCapabilities:{managedEnabled:false,releaseEnabled:false,mailEnabled:false,mailConfigured:false}}})
    const w=await page()
    await w.findAll('.p-tab').find(b=>b.text()==='品牌与注册')!.trigger('click')
    const registration=w.get('section[data-settings-category="system"]')
    await registration.get('input[type="checkbox"]').setValue(true)
    expect(registration.get('.registration-save').attributes('disabled')).toBeDefined()
    expect(registration.text()).toContain('邮件服务未就绪')
    await registration.findAll('button').find(b=>b.text()==='配置邮件服务')!.trigger('click')
    await flushPromises()
    expect(w.findAll('.p-tab').find(b=>b.text()==='邮件服务')!.classes()).toContain('is-on')
    expect(state.update).not.toHaveBeenCalled()
    w.unmount()
  })
  it('在注册开关下方保存草稿，其他分类不显示这个按钮', async () => {
    const w = await page()
    const tab = (label: string) => w.findAll('.p-tab').find(button => button.text() === label)!
    await tab('品牌与注册').trigger('click')
    const registration = w.get('section[data-settings-category="system"]')
    const checkbox = registration.get<HTMLInputElement>('input[type="checkbox"]')
    await checkbox.setValue(true)
    expect(state.update).not.toHaveBeenCalled()

    const save = registration.get('.registration-save')
    expect(save.text()).toBe('保存品牌与注册')
    expect(w.findAll('button').filter(button => button.text() === save.text())).toHaveLength(1)
    await save.trigger('click')
    await flushPromises()
    expect(state.update).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ registrationEnabled: true }))
    expect(ElMessage.success).toHaveBeenCalledWith('已保存')

    await tab('运行模式').trigger('click')
    expect(save.isVisible()).toBe(false)
    w.unmount()
  })
})

describe('个人版共享设置能力',()=>{
  it('可信账号直达设置页可修改共享护栏，不获得账号管理入口',async()=>{
    const w=await page();const setup=(w.vm as any).$.setupState
    expect(router.currentRoute.value.name).toBe('settings')
    expect(setup.canWriteShared).toBe(true)
    setup.settingsCategory='shared-safety';await flushPromises()
    expect(w.get('form[aria-label="共享命令护栏"]').isVisible()).toBe(true)
    expect(w.text()).toContain('全局默认审批模式')
    expect(w.text()).not.toContain('账号权限')
    await w.get('textarea[name="guardAsk"]').setValue('new-rule')
    await w.get('form[aria-label="共享命令护栏"]').trigger('submit');await flushPromises()
    expect(state.update).toHaveBeenCalledWith({guardAsk:'new-rule',guardAllow:'',guardDeny:'deny-rule'})
    await router.push('/permissions');expect(router.currentRoute.value.name).not.toBe('permissions')
    w.unmount()
  })
  it('无能力的个人账号不加载共享编辑与 SMTP，保留自己的通知设置',async()=>{
    state.capability.mockResolvedValue({code:0,data:{canWriteSharedSettings:false}})
    const w=await page();const setup=(w.vm as any).$.setupState
    expect(setup.canWriteShared).toBe(false)
    expect(w.findAll('.p-tab').map(button => button.text())).not.toContain('品牌与注册')
    expect(w.find('section[data-settings-category="system"]').exists()).toBe(false)
    expect(w.find('form[aria-label="共享命令护栏"]').exists()).toBe(false)
    expect(state.all).not.toHaveBeenCalled();expect(state.loadMail).not.toHaveBeenCalled()
    expect(w.find('setting-my-mail-card-stub').exists()).toBe(true);w.unmount()
  })
  it('团队普通账号不能进入账号权限页，平台管理员仍可进入',async()=>{
    state.personal=false;state.admin=false
    const w=await page()
    expect(w.find('form[aria-label="共享命令护栏"]').exists()).toBe(false)
    await router.push('/permissions');expect(router.currentRoute.value.name).not.toBe('permissions')
    state.admin=true
    await router.push('/permissions');expect(router.currentRoute.value.name).toBe('permissions')
    w.unmount()
  })
  it('能力读取失败时关闭编辑并可重试',async()=>{
    state.capability.mockRejectedValueOnce(new Error('网络错误')).mockResolvedValueOnce({code:0,data:{canWriteSharedSettings:true}})
    const w=await page();const setup=(w.vm as any).$.setupState
    setup.settingsCategory='shared-safety';await flushPromises()
    expect(w.get('[role="alert"]').text()).toContain('网络错误')
    expect(w.find('form[aria-label="共享命令护栏"]').exists()).toBe(false)
    await w.get('[role="alert"] button').trigger('click');await flushPromises()
    expect(w.find('form[aria-label="共享命令护栏"]').exists()).toBe(true)
    w.unmount()
  })
})

describe('团队版设置分区隔离', () => {
  it('平台管理员在面板设置与个人账号设置间彻底隔离，不混排团队与个人页签', async () => {
    state.personal = false
    state.admin = true
    const w = await page()

    expect(w.get('h1').text()).toBe('面板设置')
    expect(w.findAll('.p-tab').map(button => button.text())).toEqual([
      '品牌与注册',
      '执行与插件',
      '邮件服务',
      '团队设置',
      '运行模式',
    ])

    await w.get('[data-settings-scope="personal"]').trigger('click')
    await flushPromises()
    expect(w.get('h1').text()).toBe('账号设置')
    expect(w.findAll('.p-tab').map(button => button.text())).toEqual([
      '账号安全',
      '通知偏好',
      '外观设置',
    ])

    await router.push('/settings?section=platform')
    await flushPromises()
    expect(w.get('h1').text()).toBe('面板设置')
    expect(w.findAll('.p-tab').map(button => button.text())).toContain('团队设置')

    await router.push('/settings?section=account')
    await flushPromises()
    expect(w.get('h1').text()).toBe('账号设置')
    expect(w.findAll('.p-tab').map(button => button.text())).toEqual([
      '账号安全',
      '通知偏好',
      '外观设置',
    ])
    w.unmount()
  })

  it('团队普通成员默认进入个人账号设置，团队设置独立成区且看不到平台管理页签', async () => {
    state.personal = false
    state.admin = false
    const w = await page()

    expect(w.get('h1').text()).toBe('账号设置')
    expect(w.findAll('.p-tab').map(button => button.text())).toEqual([
      '账号安全',
      '通知偏好',
      '外观设置',
    ])
    expect(w.get('[data-settings-scope="platform"]').text()).toBe('团队设置')

    await w.get('[data-settings-scope="platform"]').trigger('click')
    await flushPromises()
    expect(w.get('h1').text()).toBe('团队设置')
    expect(w.findAll('.p-tab').map(button => button.text())).toEqual(['团队设置'])
    w.unmount()
  })

})

it('账号安全可恢复已隐藏的快速上手入口，不写服务器设置', async () => {
  localStorage.setItem('aiops.username', 'alice')
  localStorage.setItem('aiops.welcome.hidden.alice', '1')
  const w = await page()
  const restore = w.findAll('button').find(button => button.text() === '恢复快速上手入口')!
  expect(restore.isVisible()).toBe(true)
  await restore.trigger('click')
  expect(localStorage.getItem('aiops.welcome.hidden.alice')).toBeNull()
  expect(w.findAll('button').some(button => button.text() === '恢复快速上手入口')).toBe(false)
  expect(state.update).not.toHaveBeenCalled()
  w.unmount()
  localStorage.removeItem('aiops.username')
})


it('团队版共用分类图标和窄屏选择器，两处分区切换后保持同步', async () => {
  state.personal=false
  state.admin=true
  const w=await page()
  const selector=w.get<HTMLSelectElement>('.settings-compact select')
  expect(selector.element.value).toBe('system')
  expect(w.findAll('.p-tab r-icon-stub')).toHaveLength(5)
  await selector.setValue('team')
  expect(w.get('.p-tab.is-on').text()).toBe('团队设置')
  expect(w.get('.resource-meta').text()).toContain('默认选中')
  await w.get('[data-settings-scope="personal"]').trigger('click')
  expect(selector.element.value).toBe('account')
  expect(w.findAll('.p-tab')).toHaveLength(3)
  await router.push('/settings?section=execution')
  await flushPromises()
  expect(selector.element.value).toBe('execution')
  await selector.setValue('mail')
  await flushPromises()
  expect(router.currentRoute.value.query.section).toBeUndefined()
  expect(w.get('.p-tab.is-on').text()).toBe('邮件服务')
  w.unmount()
})

it.each([true, false])('设置分类使用纵向键盘导航，切换后下拉框也同步，个人版 %s', async personal => {
  state.personal = personal
  state.admin = true
  const w = await page()
  try {
    const tabs = w.findAll('.p-tab')
    expect(tabs.length).toBeGreaterThan(2)
    const first = tabs[0]
    const second = tabs[1]
    ;(first.element as HTMLButtonElement).focus()
    await first.trigger('keydown', { key: 'ArrowDown' })
    expect(document.activeElement).toBe(second.element)
    await second.trigger('click')
    expect(w.get<HTMLSelectElement>('.settings-compact select').element.value).toBe(personal ? 'mode' : 'execution')
    await second.trigger('keydown', { key: 'ArrowUp' })
    expect(document.activeElement).toBe(first.element)
    await first.trigger('keydown', { key: 'ArrowUp' })
    expect(document.activeElement).toBe(tabs.at(-1)!.element)
  } finally {
    w.unmount()
  }
})
