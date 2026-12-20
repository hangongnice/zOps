import { inject, provide, ref, shallowRef, type InjectionKey } from 'vue'
import { getRegistrationOnboarding, type OnboardingState } from '@/api/registration'
import { toErrorText } from '@/api/http'

// 生命周期跟随登录后的布局。全局选组弹窗与快速上手共用同一份申请状态。
function createTeamOnboarding() {
  const state = shallowRef<OnboardingState>()
  const error = ref('')
  const loading = ref(false)
  let request: Promise<void> | undefined

  function load() {
    if (request) return request
    loading.value = true
    request = getRegistrationOnboarding().then(r => {
      if (r.code !== 0 || !r.data) throw new Error(r.message || '入组设置读取失败')
      error.value = ''
      state.value = r.data
    }).catch(e => {
      error.value = toErrorText(e, '入组设置读取失败')
    }).finally(() => {
      loading.value = false
      request = undefined
    })
    return request
  }

  function submitted(name: string) {
    state.value = { required: false, pendingTeam: name, teams: [] }
    error.value = ''
  }
  return { state, error, loading, load, submitted }
}

const key: InjectionKey<ReturnType<typeof createTeamOnboarding>> = Symbol('team-onboarding')
export function provideTeamOnboarding() {
  provide(key, createTeamOnboarding())
}
export function useTeamOnboarding() {
  return inject(key, createTeamOnboarding, true)
}
