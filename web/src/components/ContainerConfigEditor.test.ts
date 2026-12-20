import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ContainerConfigEditor from './ContainerConfigEditor.vue'
import type { ContainerSetting } from '@/api/container'

const mocks = vi.hoisted(() => ({
  read: vi.fn(), save: vi.fn(), restart: vi.fn(), confirm: vi.fn(),
}))
vi.mock('@/api/container', () => ({
  getContainerDaemonConfig: mocks.read, saveContainerDaemonConfig: mocks.save, restartContainerDaemon: mocks.restart,
}))
vi.mock('@/plugins/element-plus', () => ({ ElMessageBox: { confirm: mocks.confirm } }))
vi.mock('@/composables/useDraftGuard', () => ({ useDraftGuard: () => ({ markAllSaved: vi.fn() }) }))

const original = {
  'debug': true, 'registry-mirrors': ['https://old.example'], 'log-opts': { 'max-size': '10m' },
  'ipv6': true, 'fixed-cidr-v6': 'fd00:1::/64', 'iptables': false, 'live-restore': true, 'log-driver': 'local',
  'exec-opts': ['native.cgroupdriver=systemd'],
}
const snapshot = {
  path: '/etc/docker/daemon.json', content: JSON.stringify(original), revision: 'a'.repeat(64),
  writable: true, pendingRestart: false, backupPath: '',
}
const runtime = { loggingDriver: 'json-file', cgroupDriver: 'systemd', version: '29.9.2', dataRoot: '/var/lib/docker' } as ContainerSetting
const stubs = {
  ElInput: {
    props: ['modelValue', 'type', 'disabled'],
    emits: ['update:modelValue'],
    template: '<textarea v-if="type === \'textarea\'" :value="modelValue" :disabled="disabled" @input="$emit(\'update:modelValue\', $event.target.value)" /><input v-else :value="modelValue" :disabled="disabled" @input="$emit(\'update:modelValue\', $event.target.value)" />',
  },
  ElRadioGroup: {
    props: ['modelValue', 'disabled'],
    emits: ['update:modelValue'],
    template: '<select :value="modelValue" :disabled="disabled" @change="$emit(\'update:modelValue\', $event.target.value)"><slot /></select>',
  },
  ElRadioButton: { props: ['value'], template: '<option :value="value"><slot /></option>' },
  ElRadio: { props: ['value'], template: '<option :value="value"><slot /></option>' },
}
const page = () => mount(ContainerConfigEditor, { props: { hostId: 3, runtime }, global: { stubs } })
beforeEach(() => {
  vi.clearAllMocks()
  mocks.read.mockResolvedValue({ code: 0, data: snapshot })
  mocks.save.mockImplementation((_host, content) => Promise.resolve({ code: 0, data: { ...snapshot, content, revision: 'b'.repeat(64), pendingRestart: true } }))
  mocks.confirm.mockResolvedValue(true)
})

describe('Docker 配置编辑', () => {
  it('基础配置移除四个控件，保留 Cgroup Driver 及关联说明', async () => {
    const wrapper = page()
    await flushPromises()
    expect(wrapper.findAll('#docker-ipv6, #docker-iptables, #docker-live-restore, #docker-log-driver')).toHaveLength(0)
    expect(wrapper.get('[aria-labelledby="docker-cgroup-label"]').attributes('aria-describedby')).toBe('docker-cgroup-help')
    expect(wrapper.get('#docker-cgroup-help').text()).toBe('决定 Docker 如何管理容器的 CPU、内存等资源，通常保持当前选项。')
    wrapper.unmount()
  })

  it('输入多行加速地址后保存，保留已有日志配置和其他未编辑字段', async () => {
    const wrapper = page()
    await flushPromises()
    await wrapper.get('#docker-mirrors').setValue('https://one.example\n')
    expect((wrapper.get('#docker-mirrors').element as HTMLTextAreaElement).value).toBe('https://one.example\n')
    await wrapper.get('#docker-mirrors').setValue('https://one.example\nhttps://two.example')
    await wrapper.get('#docker-config-form').trigger('submit')
    await flushPromises()
    expect(JSON.parse(mocks.save.mock.calls[0]![1])).toEqual({
      ...original, 'registry-mirrors': ['https://one.example', 'https://two.example'],
    })
    expect(mocks.save.mock.calls[0]![2]).toBe(snapshot.revision)
    expect(mocks.restart).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('等待重启 Docker 应用')
    wrapper.unmount()
  })

  it('JSON 格式错误留在编辑页，并显示具体反馈', async () => {
    const wrapper = page()
    await flushPromises()
    await wrapper.get('select[aria-label="配置视图"]').setValue('all')
    await wrapper.get('#docker-config-json').setValue('{ broken')
    await wrapper.get('#docker-config-form').trigger('submit')
    expect(wrapper.get('[role="alert"]').text()).toContain('有效的 JSON 对象')
    expect(mocks.save).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('冲突响应保留用户编辑内容', async () => {
    mocks.save.mockResolvedValue({ code: 502, message: 'Docker 配置已被其他操作修改，请重新读取' })
    const wrapper = page()
    await flushPromises()
    await wrapper.get('#docker-mirrors').setValue('https://new.example')
    await wrapper.get('#docker-config-form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('其他操作修改')
    expect((wrapper.get('#docker-mirrors').element as HTMLTextAreaElement).value).toBe('https://new.example')
    wrapper.unmount()
  })

  it('应用前确认，取消时不重启 Docker', async () => {
    mocks.read.mockResolvedValue({ code: 0, data: { ...snapshot, pendingRestart: true } })
    mocks.confirm.mockRejectedValue('cancel')
    const wrapper = page()
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '重启并应用')!.trigger('click')
    await flushPromises()
    expect(mocks.confirm).toHaveBeenCalled()
    expect(mocks.restart).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('已确认应用使用当前配置版本，成功后清除待应用提示', async () => {
    mocks.read.mockResolvedValue({ code: 0, data: { ...snapshot, pendingRestart: true } })
    mocks.restart.mockResolvedValue({ code: 0, data: snapshot })
    const wrapper = page()
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '重启并应用')!.trigger('click')
    await flushPromises()
    expect(mocks.restart).toHaveBeenCalledWith(3, snapshot.revision)
    expect(wrapper.text()).toContain('Docker 已重启，配置已应用')
    expect(wrapper.text()).not.toContain('等待重启 Docker 应用')
    wrapper.unmount()
  })
})
