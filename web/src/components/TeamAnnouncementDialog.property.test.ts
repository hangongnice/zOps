import { afterEach, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import type { Team } from '@/api/team'
import TeamAnnouncementDialog from './TeamAnnouncementDialog.vue'

const publish = vi.hoisted(() => vi.fn())
vi.mock('@/api/teamInbox', () => ({ publish }))
vi.mock('@/api/team', () => ({
  getTeamDetail: async () => ({ code: 0, data: { members: [1, 2, 3].map(userId => ({ userId, username: String(userId) })) } }),
}))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: vi.fn() } }))
vi.mock('@/api/http', () => ({ toErrorText: () => '结果未知' }))

afterEach(() => { vi.unstubAllGlobals() })

it.each([true, false])('发送结果未知时，成员刷新和重选不改变相同公告的请求编号，全员=%s', async all => {
  publish.mockReset().mockRejectedValue(new Error('timeout'))
  vi.stubGlobal('confirm', () => true)
  const wrapper = mount(TeamAnnouncementDialog, {
    props: { initial: 1, mode: 'write', teams: [{ id: 1, name: 'A' }, { id: 2, name: 'B' }] as Team[] },
  })
  const submit = async () => {
    const before = publish.mock.calls.length
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(publish.mock.calls).toHaveLength(before + 1)
    return publish.mock.lastCall![1].requestId as string
  }
  try {
    await flushPromises()
    await wrapper.get('[maxlength="120"]').setValue('窗口')
    await wrapper.get('textarea').setValue('升级')
    if (!all) {
      await wrapper.findAll('input[type=checkbox]')[0].setValue(false)
      for (const box of wrapper.findAll('.people input').slice(0, 2)) await box.setValue(true)
    }
    const key = await submit()
    expect(key).toBeTruthy()
    for (let i = 0; i < 3; i++) {
      await wrapper.get('[role=alert] button').trigger('click')
      await flushPromises()
      if (!all) for (const box of wrapper.findAll('.people input').slice(0, 2).reverse()) await box.setValue(true)
      expect(await submit()).toBe(key)
    }
    const keys = new Set([key])
    for (const text of ['升级2', '升级3', '升级4']) {
      await wrapper.get('textarea').setValue(text)
      keys.add(await submit())
    }
    await wrapper.findAll('input[type=checkbox]').at(-1)!.setValue(true)
    keys.add(await submit())
    if (!all) await wrapper.findAll('.people input')[2].setValue(true)
    else await wrapper.get('select').setValue('2')
    await flushPromises()
    keys.add(await submit())
    expect(keys.size).toBe(6)
  } finally { wrapper.unmount() }
})
