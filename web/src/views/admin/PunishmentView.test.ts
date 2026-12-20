import { flushPromises, mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import PunishmentView from '@/views/admin/PunishmentView.vue'
import { punishUser } from '@/api/punishment'
import { ElMessageBox } from '@/plugins/element-plus'

vi.mock('@/api/user', () => ({
  listUsers: async () => ({ code: 0, data: [
    { id: 1, username: 'admin', role: 'ADMIN' },
    { id: 2, username: 'member', role: 'USER' },
  ] }),
}))
vi.mock('@/api/punishment', () => ({
  listPunishments: async () => ({ code: 0, data: [] }),
  punishUser: vi.fn().mockResolvedValue({ code: 0 }),
  revokePunishment: vi.fn(),
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm: vi.fn().mockRejectedValueOnce('cancel').mockResolvedValue('confirm') },
}))

it('管理员不进入限制候选，取消不提交，确认后按选定时长封禁组员', async () => {
  const page = mount(PunishmentView, { global: { stubs: {
    ElSelect: {
      props: ['modelValue'], emits: ['update:modelValue'],
      template: `<select :value="modelValue" @change="$emit('update:modelValue', Number($event.target.value))"><slot /></select>`,
    },
    ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  } } })
  await flushPromises()
  const account = page.get('select[placeholder="输入账号或昵称搜索"]')
  expect(account.findAll('option').map(option => option.attributes('value'))).toEqual(['2'])
  await account.setValue('2')
  await page.findAll('button').find(button => button.text() === '7 天')!.trigger('click')
  await page.get('input[maxlength="500"]').setValue('测试原因')
  const submit = page.findAll('button').find(button => button.text() === '执行限制')!
  await submit.trigger('click')
  await flushPromises()
  expect(ElMessageBox.confirm).toHaveBeenCalledOnce()
  expect(punishUser).not.toHaveBeenCalled()
  await submit.trigger('click')
  await flushPromises()
  expect(punishUser).toHaveBeenCalledExactlyOnceWith({ userId: 2, kind: 'BAN', hours: 168, reason: '测试原因' })
  expect(vi.mocked(ElMessageBox.confirm).mock.calls[1]?.[0]).toContain('168 小时')
  await account.setValue('2')
  await page.get('input[maxlength="500"]').setValue('验证边界')
  for (const invalid of ['', '0', '-1', '0.5', '9999999999']) {
    await page.get('input[type="number"]').setValue(invalid)
    await submit.trigger('click')
    await flushPromises()
  }
  expect(ElMessageBox.confirm).toHaveBeenCalledTimes(2)
  expect(punishUser).toHaveBeenCalledTimes(1)
  await page.findAll('button').find(b => b.text()==='永久')!.trigger('click')
  expect((page.get('#punishmentview-field-2').element as HTMLInputElement).value).toContain('不会自动解除')
  expect(page.text()).toContain('降权仅限制 AI 执行模式')
  await Promise.all([submit.trigger('click'), submit.trigger('click')])
  await flushPromises()
  expect(ElMessageBox.confirm).toHaveBeenCalledTimes(3)
  expect(vi.mocked(ElMessageBox.confirm).mock.calls[2]?.[0]).toContain('永久')
  expect(punishUser).toHaveBeenCalledTimes(2)
  expect(punishUser).toHaveBeenLastCalledWith({userId:2,kind:'BAN',permanent:true,reason:'验证边界'})
  page.unmount()
})
