import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'

const api = vi.hoisted(() => ({
  listScripts: vi.fn(),
  getScript: vi.fn(),
  getMySetting: vi.fn(),
  restoreBuiltinScripts: vi.fn(),
  createScript: vi.fn(),
  updateScript: vi.fn(),
  deleteScript: vi.fn(),
  cloneScript: vi.fn(),
  importScripts: vi.fn(),
  runScript: vi.fn(),
  listHosts: vi.fn(),
  push: vi.fn(),
  confirm: vi.fn(),
  prompt: vi.fn(),
  error: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
  alert: vi.fn(),
}))

vi.mock('@/api/script', () => ({
  listScripts: api.listScripts,
  getScript: api.getScript,
  createScript: api.createScript,
  updateScript: api.updateScript,
  deleteScript: api.deleteScript,
  cloneScript: api.cloneScript,
  importScripts: api.importScripts,
  runScript: api.runScript,
  restoreBuiltinScripts: api.restoreBuiltinScripts,
}))
vi.mock('@/api/team', () => ({ getMyTeams: async () => ({code: 0, data: [{id: 32, name: '平台组', myRole: 'ADMIN'}]}) }))
vi.mock('@/api/setting', () => ({ getMySetting: api.getMySetting }))
vi.mock('@/api/host', () => ({ listHosts: api.listHosts }))
vi.mock('@/api/hostGroup', () => ({ listHostGroups: async () => ({ code: 0, data: [] }) }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: api.push }), useRoute: () => ({ query: {} }) }))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { error: api.error, success: api.success, warning: api.warning },
  ElMessageBox: { confirm: api.confirm, prompt: api.prompt, alert: api.alert },
}))

import ScriptLibraryView from '@/views/deploy/ScriptLibraryView.vue'
import ScriptPreview from './ScriptPreview.vue'
import { takeResourceChat } from '@/utils/resourceChat'

const SCRIPTS = [
  {
    id: 1,
    name: '检查磁盘',
    description: '',
    groupName: null,
    isSystem: false, canEdit: true, canShare: true,
    script: 'df -h',
    createdBy: 'admin',
    createdAt: '2026-11-01T00:00:00Z',
    updatedAt: null,
  },
  {
    id: 2,
    name: '检查内存',
    description: '',
    groupName: null,
    isSystem: false, canEdit: true, canShare: true,
    script: 'free -m',
    createdBy: 'admin',
    createdAt: '2026-11-01T00:00:00Z',
    updatedAt: null,
  },
]

const HOSTS = [
  { id: 7, name: 'host-a' },
  { id: 8, name: 'host-b' },
]

const stubs = {
  ElDropdown: { template: '<div><slot /><slot name="dropdown" /></div>' },
  ElDropdownMenu: { template: '<div><slot /></div>' },
  ElDropdownItem: { template: '<button><slot /></button>' },
  ModuleTabs: { template: '<div><slot /></div>' },
  PanelCard: { props: ['title', 'hint'], template: '<section class="card"><h2>{{ title }}</h2><slot /><slot name="actions" /></section>' },
  PanelState: {
    props: ['kind', 'title', 'message'],
    emits: ['retry'],
    template: '<div class="state" :class="kind"><span>{{ title }} {{ message }}</span><button @click="$emit(\'retry\')">重试</button></div>',
  },
  PanelPager: { template: '<div />' },
  PanelSearch: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />',
  },
  ElSelect: {
    props: ['modelValue', 'disabled', 'placeholder'],
    emits: ['update:modelValue'],
    template: '<select :value="modelValue" :disabled="disabled" @change="$emit(\'update:modelValue\', Number($event.target.value))"><slot /></select>',
  },
  ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  ElTag: { template: '<span><slot /></span>' },
  ElDialog: {
    props: ['modelValue', 'title'],
    emits: ['update:modelValue'],
    template: '<section v-if="modelValue" class="dialog"><h3>{{ title }}</h3><button class="dialog-header-close" @click="$emit(\'update:modelValue\', false)">×</button><slot /><slot name="footer" /></section>',
  },
  ElTable: defineComponent({
    props: { data: { type: Array, default: () => [] } },
    setup(props, { slots }) {
      provide('tableRows', () => props.data as unknown[])
      return () => h('div', { class: 'table' }, slots.default?.())
    },
  }),
  ElTableColumn: defineComponent({
    setup(_, { slots }) {
      const rows = inject<() => unknown[]>('tableRows', () => [])
      return () =>
        h(
          'div',
          { class: 'column' },
          rows().map((row, i) => h('div', { class: 'cell' }, slots.default?.({ row, $index: i }))),
        )
    },
  }),
}

function deferred<T>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => {
    resolve = r
  })
  return { promise, resolve }
}

/**
 * 表格行不方便从插槽里取（列很多），这里直接用表格数据渲染出每行的「执行」按钮：
 * 给 ElTable 提供一个默认插槽 + 由页面自己提供的行模板，改成先点名称再点执行。
 */
async function openRunFor(wrapper: ReturnType<typeof mount>, name: string) {
  // 名称链接 → 详情弹窗 → 执行
  const link = wrapper.findAll('.name-link').find((b) => b.text() === name)
  expect(link, '找不到脚本 ' + name).toBeTruthy()
  await link!.trigger('click')
  await flushPromises()
  const dialogBtn = wrapper.findAll('.dialog button').find((b) => b.text() === '执行')
  await dialogBtn!.trigger('click')
  await flushPromises()
}

function runDialog(wrapper: ReturnType<typeof mount>) {
  return wrapper.findAll('.dialog').find((d) => d.text().includes('执行 · '))!
}

beforeEach(() => {
  vi.clearAllMocks()
  api.listScripts.mockResolvedValue({ code: 0, data: SCRIPTS })
  api.getScript.mockImplementation(async id => ({ code: 0, data: SCRIPTS.find(s => s.id === id) }))
  api.listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  api.confirm.mockResolvedValue('confirm')
  api.getMySetting.mockResolvedValue({ code: 0, data: { canWriteSharedSettings: false } })
})

afterEach(() => vi.clearAllMocks())

async function mountPage() {
  const wrapper = mount(ScriptLibraryView, { global: { stubs } })
  await flushPromises()
  // 行操作按钮都在表格列插槽里；stub 不给 row，这里单独补一份可点的行
  return wrapper
}

it('新脚本默认私有，显式选择团队后才发布', async () => {
  const w = await mountPage()
  api.createScript.mockResolvedValue({ code: 0 })
  await w.findAll('button').find(b => b.text() === '新建脚本')!.trigger('click')
  await flushPromises()
  const form = w.get('.script-form')
  await form.get('input[maxlength="100"]').setValue('共享巡检')
  const scope = form.get('select[aria-label="可见范围"]')
  expect((scope.element as HTMLSelectElement).selectedIndex).toBe(0)
  await scope.setValue('32')
  await w.findAll('.dialog button').find(b => b.text() === '保存')!.trigger('click')
  await flushPromises()
  expect(api.createScript).toHaveBeenCalledWith(expect.objectContaining({ visibility: 'TEAM', teamId: 32 }))
  w.unmount()
})
it('撤权后的缓存行无法再打开脚本正文', async () => {
  const w = await mountPage()
  api.getScript.mockResolvedValueOnce({ code: 404, message: '脚本不可见' })
  await w.find('.name-link').trigger('click'); await flushPromises()
  expect(api.error).toHaveBeenCalledWith('脚本不可见')
  expect(w.find('.dialog .console').exists()).toBe(false)
  w.unmount()
})

it('切换预览后丢弃旧响应，权限失效也不显示缓存的脚本正文', async () => {
  const pending = deferred<unknown>()
  api.getScript.mockReturnValueOnce(pending.promise)
  const w = mount(ScriptPreview, { props: { row: SCRIPTS[0] } })
  await w.setProps({ row: SCRIPTS[1] })
  await flushPromises()
  expect(w.get('code').text()).toBe('free -m')
  pending.resolve({ code: 0, data: SCRIPTS[0] })
  await flushPromises()
  expect(w.get('code').text()).toBe('free -m')
  api.getScript.mockResolvedValueOnce({ code: 403, message: '已撤权' })
  await w.setProps({ row: SCRIPTS[0] })
  await flushPromises()
  expect(w.find('code').exists()).toBe(false)
  expect(w.get('[role=alert]').text()).toContain('已撤权')
  expect(api.runScript).not.toHaveBeenCalled()
  w.unmount()
})

it('筛选后清除旧勾选，批量操作只针对当前可管理的脚本', async () => {
  api.listScripts.mockResolvedValue({code:0, data:[SCRIPTS[0], {...SCRIPTS[1],isSystem:true}]})
  const w = await mountPage()
  await w.get('.lib-columns input').setValue(true)
  expect(w.get('.lib-batch').text()).toContain('已选 1 项')
  await w.get('.lib-search input').setValue('内存')
  expect(w.find('.lib-batch').exists()).toBe(false)
  expect(w.findAll('.lib-row')).toHaveLength(1)
  await w.get('.lib-search input').setValue('未匹配')
  await w.get('.lib-empty button').trigger('click')
  expect(w.findAll('.lib-row')).toHaveLength(2)
  expect(api.deleteScript).not.toHaveBeenCalled()
  w.unmount()
})

it('解释和改写只生成草稿，排查必须显式选定主机', async () => {
  api.listHosts.mockResolvedValue({ code: 0, data: [HOSTS[0]] })
  const w = await mountPage()
  const open = () => w.findAll('button').find(button => button.text() === 'AI 脚本助手')!.trigger('click')
  await open()
  await flushPromises()
  expect(w.get<HTMLButtonElement>('.script-ai-controls button').element.disabled).toBe(true)
  await w.get('.script-ai-option button').trigger('click')
  const draft = takeResourceChat(api.push.mock.calls[0]?.[0].query.resource)
  expect(draft).toMatchObject({ target: { scriptOnly: true }, prompt: expect.stringContaining('df -h'), start: false })

  await open()
  await w.get('select[aria-label="排查目标"]').setValue('h:7')
  await w.get('.script-ai-controls button').trigger('click')
  const check = takeResourceChat(api.push.mock.calls[1]?.[0].query.resource)
  expect(check).toMatchObject({ target: { hostId: 7 }, prompt: expect.stringContaining('检查「host-a」'), start: true })
  expect(api.runScript).not.toHaveBeenCalled()
  w.unmount()
})

it.each([true, false])('系统内置脚本的删除和恢复入口跟随共享管理权限 %s', async canManage => {
  const builtin = { ...SCRIPTS[0], isSystem: true }
  api.listScripts.mockResolvedValue({ code: 0, data: [builtin] })
  api.getMySetting.mockResolvedValue({ code: 0, data: { canWriteSharedSettings: canManage } })
  api.deleteScript.mockResolvedValue({ code: 0 })
  api.restoreBuiltinScripts.mockResolvedValue({ code: 0, data: 1 })
  const w = await mountPage()
  const restore = w.findAll('button').find(b => b.text() === '恢复默认内置脚本')
  const remove = w.find('.row-acts .danger')
  expect(w.get('.script-name').text()).toContain('系统内置')
  expect(w.get('.row-acts').text()).not.toContain('编辑')
  expect(remove.exists()).toBe(canManage)
  expect(Boolean(restore)).toBe(canManage)
  if (canManage) {
    api.listScripts.mockResolvedValueOnce({ code: 0, data: [] })
    await remove.trigger('click')
    await flushPromises()
    expect(api.confirm).toHaveBeenCalledWith(expect.stringContaining('所有账号'), '确认删除', expect.anything())
    expect(api.deleteScript).toHaveBeenCalledExactlyOnceWith(builtin.id)
    expect(w.find('.script-name').exists()).toBe(false)
    await restore!.trigger('click')
    await flushPromises()
    expect(api.restoreBuiltinScripts).toHaveBeenCalledTimes(1)
    expect(w.get('.script-name').text()).toContain('系统内置')
  }
  w.unmount()
})

describe('脚本库 · 执行结果归属', () => {
  it('右上角关闭也会作废旧请求，重新打开后可以执行新脚本', async () => {
    const slow = deferred<unknown>()
    api.runScript.mockImplementation((_hostId: number, id: number) => id === 1 ? slow.promise : Promise.resolve({
      code: 0,
      data: { success: true, exitCode: 0, stdout: 'new-result', stderr: '', durationMs: 1, runAt: '' },
    }))
    const wrapper = await mountPage()
    try {
      await openRunFor(wrapper, '检查磁盘')
      await runDialog(wrapper).findAll('button').find((b) => b.text() === '执行')!.trigger('click')
      await runDialog(wrapper).get('.dialog-header-close').trigger('click')
      await openRunFor(wrapper, '检查内存')
      const execute = runDialog(wrapper).get('.sk-btn-primary')
      expect((execute.element as HTMLButtonElement).disabled).toBe(false)
      await execute.trigger('click')
      await flushPromises()
      expect(api.runScript).toHaveBeenCalledWith(7, 2)
      slow.resolve({ code: 0, data: { success: true, stdout: 'stale-result' } })
      await flushPromises()
      expect(runDialog(wrapper).text()).toContain('new-result')
      expect(runDialog(wrapper).text()).not.toContain('stale-result')
    } finally {
      slow.resolve({ code: 0, data: null })
      wrapper.unmount()
    }
  })

  it('关掉弹窗再执行另一个脚本时，旧结果不会出现在新脚本下', async () => {
    const slow = deferred<unknown>()
    api.runScript.mockImplementation((_hostId: number, id: number) => {
      if (id === 1) return slow.promise
      return Promise.resolve({
        code: 0,
        data: { success: true, exitCode: 0, stdout: 'second-output', stderr: '', durationMs: 5, runAt: '' },
      })
    })

    const wrapper = await mountPage()

    await openRunFor(wrapper, '检查磁盘')
    const firstDialog = runDialog(wrapper)
    await firstDialog.findAll('button').find((b) => b.text() === '执行')!.trigger('click')
    await flushPromises()
    expect(api.runScript).toHaveBeenCalledWith(7, 1)
    // 执行中不允许改主机
    expect((firstDialog.find('select').element as HTMLSelectElement).disabled).toBe(true)

    // 关掉（不取消后端执行），再执行另一个脚本
    await firstDialog.findAll('button').find((b) => b.text() === '关闭')!.trigger('click')
    await flushPromises()
    await openRunFor(wrapper, '检查内存')
    const secondDialog = runDialog(wrapper)
    await secondDialog.findAll('button').find((b) => b.text() === '执行')!.trigger('click')
    await flushPromises()
    expect(secondDialog.text()).toContain('second-output')

    // 旧脚本的响应晚到：不能写到新脚本窗口里
    slow.resolve({
      code: 0,
      data: { success: true, exitCode: 0, stdout: 'first-output-stale', stderr: '', durationMs: 9, runAt: '' },
    })
    await flushPromises()

    expect(runDialog(wrapper).text()).toContain('second-output')
    expect(runDialog(wrapper).text()).not.toContain('first-output-stale')
    wrapper.unmount()
  })

  it('执行期间改主机不会改变已提交的目标', async () => {
    const slow = deferred<unknown>()
    api.runScript.mockReturnValue(slow.promise)

    const wrapper = await mountPage()
    await openRunFor(wrapper, '检查磁盘')
    const dialog = runDialog(wrapper)
    await dialog.findAll('button').find((b) => b.text() === '执行')!.trigger('click')
    await flushPromises()

    // 下拉已禁用，直接改状态模拟"别处改了主机"也不能影响这次提交
    const vm = wrapper.vm as unknown as { runHostId: number }
    vm.runHostId = 8
    slow.resolve({
      code: 0,
      data: { success: true, exitCode: 0, stdout: 'ok', stderr: '', durationMs: 5, runAt: '' },
    })
    await flushPromises()

    expect(api.runScript).toHaveBeenCalledTimes(1)
    expect(api.runScript).toHaveBeenCalledWith(7, 1)
    wrapper.unmount()
  })

  it('后端返回 error 时展示具体原因，而不是只说「无输出」', async () => {
    api.runScript.mockResolvedValue({
      code: 0,
      data: {
        success: false,
        exitCode: 126,
        stdout: '',
        stderr: '',
        durationMs: 3,
        runAt: '',
        error: '命令被只读护栏拒绝：rm 不在允许列表内',
      },
    })

    const wrapper = await mountPage()
    await openRunFor(wrapper, '检查磁盘')
    await runDialog(wrapper).findAll('button').find((b) => b.text() === '执行')!.trigger('click')
    await flushPromises()

    const text = runDialog(wrapper).text()
    expect(text).toContain('命令被只读护栏拒绝')
    expect(text).not.toContain('（无输出）')
    wrapper.unmount()
  })

  it('已结束的执行结果不会出现在另一个目标主机下', async () => {
    api.runScript.mockResolvedValue({code:0,data:{success:true,exitCode:0,stdout:'仅甲机结果',stderr:'',durationMs:1}})
    const w=await mountPage(); await openRunFor(w,'检查磁盘')
    await runDialog(w).findAll('button').find(b=>b.text()==='执行')!.trigger('click'); await flushPromises()
    expect(runDialog(w).text()).toContain('仅甲机结果')
    ;(w.vm as unknown as {runHostId:number}).runHostId=8; await flushPromises()
    expect(runDialog(w).text()).not.toContain('仅甲机结果')
    w.unmount()
  })
})
