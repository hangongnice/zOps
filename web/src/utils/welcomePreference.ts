import { onScopeDispose, ref, watch } from 'vue'
import { workspaceKey } from './workspace'


function preferenceKey() {
  const username = localStorage.getItem(workspaceKey('aiops.username'))
  return username ? workspaceKey('aiops.welcome.hidden.' + encodeURIComponent(username)) : null
}


export function welcomeHidden() {
  try {
    const key = preferenceKey()
    return key !== null && localStorage.getItem(key) === '1'
  } catch {
    return false
  }
}


export function setWelcomeHidden(hidden: boolean) {
  try {
    const key = preferenceKey()
    if (!key) return false
    if (hidden) localStorage.setItem(key, '1')
    else localStorage.removeItem(key)
    window.dispatchEvent(new Event('welcome-preference-change'))
    return true
  } catch {
    return false
  }
}


// storage 同步其它标签，本机事件同步当前页面的侧栏和设置。

export function useWelcomeHidden(username?: () => string) {
  const hidden = ref(welcomeHidden())
  const sync = () => { hidden.value = welcomeHidden() }
  window.addEventListener('storage', sync)
  window.addEventListener('welcome-preference-change', sync)
  if (username) watch(username, sync, { flush: 'sync' })
  onScopeDispose(() => {
    window.removeEventListener('storage', sync)
    window.removeEventListener('welcome-preference-change', sync)
  })
  return hidden
}
