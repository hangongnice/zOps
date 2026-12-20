import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import { ref } from 'vue'
import type { PublicSetting } from '@/api/setting'
import { useEdition } from '@/composables/useEdition'
import LoginView from '@/views/auth/LoginView.vue'

const state = vi.hoisted(() => ({ reload:vi.fn(), setting: {} as PublicSetting, replace: vi.fn(), login: vi.fn(), getSetting: vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ replace: state.replace }) }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ setLogin: vi.fn() }) }))
vi.mock('@/api/auth', () => ({ loginApi: state.login }))
vi.mock('@/api/setting', () => ({ getSetting: state.getSetting }))
vi.mock('@/components/auth/AuthShell.vue', () => ({ default: { template: '<main><slot /></main>' } }))
vi.mock('@/composables/useAuthPageSettings', () => ({ useAuthPageSettings: () => ({ setting: ref(state.setting), loadingSettings: ref(false), loadSettings:state.reload }) }))
const view = () => mount(LoginView, { global: { stubs: {
  AuthShell: { template: '<main><slot /></main>' },
  RouterLink: { props: ['to'], template: '<a :href="typeof to === \'string\' ? to : to.path"><slot /></a>' },
} } })

beforeEach(() => {
  vi.clearAllMocks()
  localStorage.clear()
  useEdition().setPlatformMode('')
  state.setting = { systemName: '智维', shortName: '智维', logoEmoji: '' }
})

it('显示当前个人版，团队版不可用，注册只在服务端开放时出现', () => {
  state.setting = { ...state.setting, deploymentMode: 'personal', registrationEnabled: true }
  const page = view()
  expect(page.get('[data-edition="personal"]').attributes('aria-current')).toBe('true')
  expect(page.get('[data-edition="enterprise"]').text()).toContain('未启用')
  expect(page.get('a[href="/register"]').text()).toBe('注册账号')
  page.unmount()
  state.setting.registrationEnabled = false
  const closed = view()
  expect(closed.find('a[href="/register"]').exists()).toBe(false)
  closed.unmount()
})

it('全新站点在登录入口让部署者选择版本，不跳过凭据页面', async () => {
  state.setting = { ...state.setting, initialSetupRequired: true, registrationEnabled: true, setupMode: 'enterprise' }
  const page = view()
  await flushPromises()
  expect(state.replace).not.toHaveBeenCalled()
  expect(page.find('form').exists()).toBe(false)
  expect(page.get('a[data-edition="enterprise"]').attributes('href')).toBe('/register')
  expect(page.find('a[data-edition="personal"]').exists()).toBe(false)
  page.unmount()
})

it('团队版入口开启时链接到独立团队站点', () => {
  state.setting = { ...state.setting, deploymentMode: 'personal', teamLoginUrl: 'https://team.example.test/login' }
  const page = view()
  expect(page.get('a[data-edition="enterprise"]').attributes('href')).toBe(state.setting.teamLoginUrl)
  expect(page.get('[data-edition="personal"]').attributes('aria-current')).toBe('true')
  page.unmount()
})

it('公开设置不可用时保留登录但不开放注册', () => {
  const page = view()
  expect(page.find('form').exists()).toBe(true)
  expect(page.find('a[href="/register"]').exists()).toBe(false)
  page.unmount()
})

it('在当前登录页选择同站团队版，并把账号提交到团队版接口', async () => {
  state.setting = { ...state.setting, deploymentMode: 'personal', localTeamAvailable: true }
  state.getSetting.mockResolvedValue({ code: 0, data: { ...state.setting, deploymentMode: 'enterprise' } })
  state.login.mockResolvedValue({ code: 401, message: '账号或密码错误' })
  const page = view()
  await page.get('button[data-edition="enterprise"]').trigger('click')
  await flushPromises()
  expect(state.getSetting).toHaveBeenCalledWith('/team-edition')
  expect(page.get('[data-edition="enterprise"]').attributes('aria-pressed')).toBe('true')
  expect(state.replace).not.toHaveBeenCalled()
  await page.get('input[name="username"]').setValue('team-user')
  await page.get('input[name="password"]').setValue('test-password')
  await page.get('form').trigger('submit')
  expect(page.find('[role="slider"]').exists()).toBe(false)
  expect(state.login).toHaveBeenCalledTimes(1)
  await flushPromises()
  expect(state.login).toHaveBeenCalledWith('team-user', 'test-password', '/team-edition')
  await page.get('[data-edition="personal"]').trigger('click')
  expect(page.get('[data-edition="personal"]').attributes('aria-pressed')).toBe('true')
  expect(page.get<HTMLInputElement>('input[name="password"]').element.value).toBe('')
  page.unmount()
})

it('独立团队版不提供个人版切换，管理员直接进入平台看板', async () => {
  state.setting = { ...state.setting, deploymentMode: 'enterprise', localTeamAvailable: false }
  const page = view()
  expect(page.get('[data-edition="enterprise"]').classes()).toContain('current')
  expect(page.get('[data-edition="enterprise"]').attributes('aria-current')).toBe('true')
  expect(page.get('[data-edition="personal"]').text()).toContain('未启用')
  expect(page.find('button[data-edition]').exists()).toBe(false)
  expect(page.find('a[data-edition="personal"]').exists()).toBe(false)

  state.login.mockResolvedValueOnce({ code: 0, data: { username: 'admin', admin: true } })
  await page.get('input[name="username"]').setValue('admin')
  await page.get('input[name="password"]').setValue('pass1234')
  await page.get('form').trigger('submit')
  expect(page.find('[role="slider"]').exists()).toBe(false)
  expect(state.login).toHaveBeenCalledTimes(1)
  await flushPromises()
  expect(state.login).toHaveBeenCalledWith('admin', 'pass1234')
  expect(state.replace).toHaveBeenCalledWith('/platform')
  expect(localStorage.getItem('aiops.loginEdition')).toBeNull()
  page.unmount()
})

it('个人版通过表单校验后直接登录，重复提交只请求一次', async () => {
  state.setting = { ...state.setting, deploymentMode: 'personal' }
  const page = view()
  await page.get('form').trigger('submit')
  expect(state.login).not.toHaveBeenCalled()
  await page.get('input[name="username"]').setValue('  local-user  ')
  await page.get('input[name="password"]').setValue('fixture-only')
  let finish!: (value: unknown) => void
  state.login.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  await page.get('form').trigger('submit')
  await page.get('form').trigger('submit')
  expect(page.find('[role="slider"]').exists()).toBe(false)
  expect(page.get('button.login-submit').attributes('disabled')).toBeDefined()
  expect(state.login).toHaveBeenCalledTimes(1)
  expect(state.login).toHaveBeenCalledWith('local-user', 'fixture-only')
  finish({ code: 0, data: { username: 'local-user', nickname:'', admin: false } })
  await flushPromises()
  expect(state.replace).toHaveBeenCalledWith('/overview')
  page.unmount()
})

it('团队服务没启动时有明确提示并可重新检测，不误报为入口未启用', async()=>{
  state.setting = { ...state.setting, deploymentMode:'personal', desktopTeam:{phase:'offline', url:'', registrationEnabled:false} }
  const page=view()
  expect(page.text()).toContain('启动团队版.cmd')
  expect(page.get('[data-edition="enterprise"]').text()).toContain('未连接')
  await page.get('button[data-edition="enterprise"]').trigger('click')
  expect(state.reload).toHaveBeenCalledOnce()
  expect(state.login).not.toHaveBeenCalled()
  page.unmount()
})
it('独立本机团队版尚未初始化时提供初始化链接',()=>{
  const url='http://localhost:48082/register?edition=enterprise'
  state.setting={ ...state.setting, deploymentMode:'personal',teamLoginUrl:url,desktopTeam:{phase:'setup',url,registrationEnabled:false} }
  const page=view()
  expect(page.get('a[data-edition="enterprise"]').attributes('href')).toBe(url)
  expect(page.get('a[data-edition="enterprise"]').text()).toContain('初始化')
  expect(page.find('form').exists()).toBe(true)
  page.unmount()
})
it('团队版关闭自助注册时登录表单仍可用',()=>{
  state.setting={ ...state.setting, deploymentMode:'enterprise',registrationEnabled:false }
  const page=view()
  expect(page.text()).toContain('已有团队账号可直接登录')
  expect(page.find('button.login-submit').exists()).toBe(true)
  expect(page.find('a[href="/register"]').exists()).toBe(false)
  page.unmount()
})

it.each([['personal','/overview'], ['enterprise','/platform']] as const)('管理员登录 %s 直接进入对应首页', async (deploymentMode, destination) => {
  state.setting = { ...state.setting, deploymentMode }
  const page = view()
  state.login.mockResolvedValueOnce({ code:0, data:{username:'test', nickname:'', admin:true} })
  await page.get('input[name="username"]').setValue('test')
  await page.get('input[name="password"]').setValue('fixture-only')
  await page.get('form').trigger('submit')
  await flushPromises()
  expect(state.replace).toHaveBeenCalledWith(destination)
  page.unmount()
})
