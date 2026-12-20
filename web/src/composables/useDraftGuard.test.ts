import { afterEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { defineComponent, reactive, ref } from 'vue'

const mocks = vi.hoisted(() => ({ guard: null as null | (() => Promise<boolean>), confirm: vi.fn() }))
vi.mock('vue-router', () => ({ onBeforeRouteLeave: (guard: () => Promise<boolean>) => { mocks.guard = guard } }))
vi.mock('@/plugins/element-plus', () => ({ ElMessageBox: { confirm: mocks.confirm } }))
import { useDraftGuard } from './useDraftGuard'

function setup() {
  const profile = reactive({ nickname: '' }), secret = ref(''), enabled = ref(true)
  let state!: ReturnType<typeof useDraftGuard<'profile' | 'secret'>>
  const wrapper = mount(defineComponent({ setup() {
    state = useDraftGuard({ profile: () => ({ ...profile }), secret: () => secret.value }, () => enabled.value)
    return () => null
  } }))
  return { wrapper, profile, secret, enabled, get state() { return state } }
}
afterEach(() => vi.clearAllMocks())
describe('settings draft protection', () => {
  it('tracks sections independently and clears only the saved section', () => {
    const t = setup()
    t.profile.nickname = 'loaded'; t.state.markSaved('profile')
    expect(t.state.dirty.value).toBe(false)
    t.profile.nickname = 'edited'; t.secret.value = 'unsaved credential'
    t.state.markSaved('profile')
    expect(t.state.dirty.value).toBe(true)
    t.secret.value = ''
    expect(t.state.dirty.value).toBe(false)
    t.wrapper.unmount()
  })
  it('keeps edits on cancellation and allows explicit discard', async () => {
    const t = setup(); t.profile.nickname = 'draft'
    mocks.confirm.mockRejectedValueOnce('cancel')
    expect(await mocks.guard!()).toBe(false)
    expect(t.profile.nickname).toBe('draft')
    mocks.confirm.mockResolvedValueOnce('confirm')
    expect(await mocks.guard!()).toBe(true)
    t.wrapper.unmount()
  })
  it('protects refresh, removes listeners, and never blocks a forced sign-out', async () => {
    const t = setup(); t.secret.value = 'draft'
    const event = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(event); expect(event.defaultPrevented).toBe(true)
    t.enabled.value = false
    expect(await mocks.guard!()).toBe(true)
    expect(mocks.confirm).not.toHaveBeenCalled()
    t.wrapper.unmount()
    const after = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(after); expect(after.defaultPrevented).toBe(false)
  })
})
