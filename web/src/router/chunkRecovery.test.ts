import { createPinia, setActivePinia } from 'pinia'
import { ElMessageBox } from '@/plugins/element-plus'
import { afterEach, expect, it, vi } from 'vitest'
import { h } from 'vue'
import { mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter, isNavigationFailure, NavigationFailureType, RouterView } from 'vue-router'
import { installChunkRecovery } from './chunkRecovery'

const confirm = vi.fn()
vi.mock('@/views/auth/LoginView.vue', () => ({ default: {} }))

afterEach(() => {
  confirm.mockReset()
  vi.restoreAllMocks()
})

function setup(base = '/') {
  vi.spyOn(ElMessageBox, 'confirm').mockImplementation(confirm)
  const reload = vi.spyOn(window.location, 'reload').mockImplementation(() => {})
  const load = vi.fn(async () => ({ render: () => h('main') }))
  const router = createRouter({
    history: createMemoryHistory(base),
    routes: [
      { path: '/edit', component: { render: () => h('input') } },
      { path: '/target', component: load },
    ],
  })
  return { router, load, reload }
}

it.each(['/', '/team-edition/'])('%s 分包失败保留输入，提示去重，仅确认后刷新', async base => {
  const { router, load, reload } = setup(base)
  await router.push('/edit?tab=1')
  const page = mount(RouterView, { global: { plugins: [router] } })
  await page.get('input').setValue('未提交的输入')
  installChunkRecovery(router)
  let cancel!: () => void
  confirm.mockReturnValueOnce(new Promise((_, reject) => { cancel = () => reject('cancel') }))
  load.mockRejectedValue(new TypeError('Failed to fetch dynamically imported module: ' + base + 'assets/old.js'))
  for (let i = 0; i < 2; i++) {
    expect(isNavigationFailure(await router.push('/target'), NavigationFailureType.aborted)).toBe(true)
  }
  expect(confirm).toHaveBeenCalledOnce()
  expect(reload).not.toHaveBeenCalled()
  cancel()
  await Promise.resolve()
  expect(router.resolve(router.currentRoute.value.fullPath).href).toBe(base + 'edit?tab=1')
  expect(page.get('input').element.value).toBe('未提交的输入')
  expect(reload).not.toHaveBeenCalled()
  confirm.mockResolvedValueOnce('confirm')
  await router.push('/target')
  expect(reload).toHaveBeenCalledOnce()
  page.unmount()
})

it.each(['Importing a module script failed.', 'error loading dynamically imported module: /assets/x.js',
  'Unable to preload CSS for /assets/x.css'])('识别 %s，关闭后允许重新导航', async message => {
  const { router, load, reload } = setup()
  await router.push('/edit')
  installChunkRecovery(router)
  confirm.mockRejectedValueOnce('close')
  load.mockRejectedValueOnce(new Error(message))
  await router.push('/target')
  expect(confirm).toHaveBeenCalledOnce()
  await router.push('/target')
  expect(router.currentRoute.value.path).toBe('/target')
  expect(reload).not.toHaveBeenCalled()
})

it('保留前置守卫及普通异常的处理路径', async () => {
  const { router, load, reload } = setup()
  await router.push('/edit')
  const removeGuard = router.beforeEach(() => false)
  installChunkRecovery(router)
  await router.push('/target')
  expect(load).not.toHaveBeenCalled()
  removeGuard()
  const report = vi.fn()
  router.onError(report)
  const error = new TypeError('Failed to fetch')
  load.mockRejectedValueOnce(error)
  await expect(router.push('/target')).rejects.toBe(error)
  expect(report).toHaveBeenCalledOnce()
  expect(confirm).not.toHaveBeenCalled()
  expect(reload).not.toHaveBeenCalled()
})

it('启动完成后才接管分包失败，实际确认按钮触发一次刷新', async () => {
  setActivePinia(createPinia())
  const router = (await import('./index')).default
  await router.push('/login')
  const reload = vi.spyOn(window.location, 'reload').mockImplementation(() => {})
  const error = new TypeError('Failed to fetch dynamically imported module: /assets/old.js')
  const remove = router.addRoute({ path: '/old-chunk', component: () => Promise.reject(error) })
  const stop = router.onError(vi.fn())
  try {
    await expect(router.push('/old-chunk')).rejects.toBe(error)
    expect(document.querySelector('.el-message-box')).toBeNull()
    window.dispatchEvent(new Event('zops:started'))
    await router.push('/old-chunk')
    const box = document.querySelector('.el-message-box')!
    expect(box.textContent).toContain('刷新会丢失未保存的输入')
    expect(router.currentRoute.value.name).toBe('login')
    expect(reload).not.toHaveBeenCalled()
    const buttons = Array.from(box.querySelectorAll('button'))
    buttons.find(button => button.textContent?.trim() === '刷新当前页')!.click()
    await vi.waitFor(() => expect(reload).toHaveBeenCalledOnce())
  } finally {
    remove()
    stop()
    reload.mockRestore()
  }
})
