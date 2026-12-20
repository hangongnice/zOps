import { workspaceKey } from '@/utils/workspace'
import { computed, ref } from 'vue'

export type Edition = '' | 'personal' | 'enterprise'
const STORAGE_KEY = workspaceKey('aiops.mode')

// 清理旧版会话偏好；版本只由服务端决定。
try { localStorage.removeItem(workspaceKey('aiops.loginEdition')) } catch { }
const platformMode = ref<Edition>('')
const edition = computed(() => platformMode.value)

export function useEdition() {
  const personal = computed(() => edition.value === 'personal')
  const enterprise = computed(() => edition.value === 'enterprise')
  const platformPersonal = computed(() => platformMode.value === 'personal')

  function setEdition(value: Edition) {
    platformMode.value = value
    try { localStorage.setItem(STORAGE_KEY, value) } catch { }
  }

  function setPlatformMode(value: Edition) {
    setEdition(value)
  }

  return { edition, personal, enterprise, platformPersonal, setEdition, setPlatformMode }
}
