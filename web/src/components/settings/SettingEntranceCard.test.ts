import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
const api = vi.hoisted(() => ({ get: vi.fn(), save: vi.fn(), clear: vi.fn(), confirm: vi.fn(), error: vi.fn(), success: vi.fn(), warning: vi.fn() }))
vi.mock('@/api/settingsEntrance', () => ({ getSecurityEntrance: api.get, saveSecurityEntrance: api.save, clearSecurityEntrance: api.clear }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: api.error, success: api.success, warning: api.warning }, ElMessageBox: { confirm: api.confirm } }))
import SettingEntranceCard from './SettingEntranceCard.vue'
function deferred<T>() { let resolve!: (value: T) => void; const promise = new Promise<T>((yes) => { resolve = yes }); return { promise, resolve } }
beforeEach(() => {
  vi.clearAllMocks()
  api.get.mockResolvedValue({ code: 0, data: { enabled: true, path: '/panel-private7' } })
  api.save.mockImplementation(async (path: string) => ({ code: 0, data: { enabled: true, path: `/${path}` } }))
  api.clear.mockResolvedValue({ code: 0, data: { enabled: false, path: '' } })
})
type View = { save: () => Promise<void>; clear: () => Promise<void>; draft: string }
describe('安全入口设置的保存与隐私', () => {
  it('读取失败禁止保存，重试成功后才恢复操作', async () => {
    api.get.mockResolvedValueOnce({ code: 503, message: '入口配置读取失败' })
    const page = mount(SettingEntranceCard)
    await flushPromises()
    const view = page.vm as unknown as View
    view.draft = 'another-panel'
    await view.save()
    expect(api.save).not.toHaveBeenCalled()
    expect(page.text()).toContain('入口配置读取失败')
    await page.findAll('button').find((button) => button.text() === '重试')!.trigger('click')
    await flushPromises()
    expect(page.find('input').exists()).toBe(true)
    page.unmount()
  })
  it('隐藏状态也遮住编辑框；显示后可以手动选中完整地址', async () => {
    const page = mount(SettingEntranceCard)
    await flushPromises()
    expect(page.get('input').attributes('type')).toBe('password')
    expect(page.get('code').text()).not.toContain('panel-private7')
    await page.findAll('button').find((button) => button.text() === '显示')!.trigger('click')
    expect(page.get('input').attributes('type')).toBe('text')
    expect(page.get('code').text()).toContain(`${window.location.origin}/__entry/panel-private7`)
    page.unmount()
  })
  it('保存固定路径快照并防止重复提交', async () => {
    const response = deferred<unknown>()
    api.save.mockReturnValue(response.promise)
    const page = mount(SettingEntranceCard)
    await flushPromises()
    const view = page.vm as unknown as View
    view.draft = 'panel-new8'
    const first = view.save()
    view.draft = 'panel-other9'
    await view.save()
    expect(api.save).toHaveBeenCalledOnce()
    expect(api.save).toHaveBeenCalledWith('panel-new8')
    response.resolve({ code: 0, data: { enabled: true, path: '/panel-new8' } })
    await first
    expect(page.get('code').text()).toContain('/panel-new8')
    page.unmount()
  })
  it('取消清除确认不改变入口', async () => {
    api.confirm.mockRejectedValue('cancel')
    const page = mount(SettingEntranceCard)
    await flushPromises()
    await (page.vm as unknown as View).clear()
    expect(api.clear).not.toHaveBeenCalled()
    expect(page.text()).toContain('已启用')
    page.unmount()
  })
})
