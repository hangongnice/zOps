import { defineStore } from 'pinia'
import { computed, onScopeDispose, ref } from 'vue'
import { workspaceBase, workspaceKey } from '@/utils/workspace'
import { deleteMyAvatar, getMyAvatar, uploadMyAvatar } from '@/api/user'
import { toErrorText } from '@/api/http'
import { clearDiagnoseHandoffs } from '@/utils/resourceChat'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
import { clearScheduleDraft } from '@/utils/scheduleDraft'

const USERNAME_KEY = 'aiops.username'
const NICKNAME_KEY = 'aiops.nickname'
const ADMIN_KEY = 'aiops.admin'
/**
 * 只记录"这个浏览器登录过"，不承载任何凭据。
 * 刷新页面后靠它把用户放进界面，真正的身份由服务端校验 HttpOnly Cookie。
 */
const SESSION_KEY = 'aiops.session'
const GENERATION_KEY = 'aiops.authGen'
const TERMINAL_QUICK_KEY = 'aiops.term.quick.session'
const authEvents = new EventTarget()
type AuthRevocation = 'local' | 'remote-logout' | 'remote-login'

export function onAuthRevoked(callback: (reason: AuthRevocation) => void) {
  const handle = (event: Event) => callback((event as CustomEvent<AuthRevocation>).detail)
  authEvents.addEventListener('revoked', handle)
  onScopeDispose(() => authEvents.removeEventListener('revoked', handle))
}

function revoke(reason: AuthRevocation) {
  authEvents.dispatchEvent(new CustomEvent<AuthRevocation>('revoked', { detail: reason }))
}

function advanceGeneration(scope = workspaceBase) {
  const generation = crypto.randomUUID?.() ?? `${Date.now()}-${Math.random()}`
  localStorage.setItem(workspaceKey(GENERATION_KEY, scope), generation)
  return generation
}

export function rememberLogin(username: string, nickname: string | undefined, admin: boolean, scope = workspaceBase) {
  if (scope === workspaceBase) {
    useActiveTeam().setActiveTeam(null)
  } else localStorage.removeItem(workspaceKey('aiops.activeTeamId', scope))
  clearScheduleDraft(scope)
  sessionStorage.removeItem(workspaceKey(TERMINAL_QUICK_KEY, scope))
  localStorage.removeItem(workspaceKey('aiops.openTabs', scope))
  localStorage.setItem(workspaceKey(USERNAME_KEY, scope), username)
  localStorage.setItem(workspaceKey(SESSION_KEY, scope), '1')
  localStorage.setItem(workspaceKey(ADMIN_KEY, scope), String(admin))
  localStorage.setItem(workspaceKey(NICKNAME_KEY, scope), nickname || username)
  return advanceGeneration(scope)
}

export const useAuthStore = defineStore('auth', () => {
  // 旧版共享的明文命令无法判断归属，不迁移。
  localStorage.removeItem(workspaceKey('aiops.term.quick.v1'))
  const username = ref(localStorage.getItem(workspaceKey(USERNAME_KEY)) ?? '')
  const nickname = ref(localStorage.getItem(workspaceKey(NICKNAME_KEY)) ?? '')
  const admin = ref(localStorage.getItem(workspaceKey(ADMIN_KEY)) === 'true')
  const session = ref(localStorage.getItem(workspaceKey(SESSION_KEY)) === '1')
  let generation = localStorage.getItem(workspaceKey(GENERATION_KEY))
  const avatar = ref<string | null>(null)
  const avatarReadError = ref('')
  let avatarVersion = 0

  async function loadAvatar() {
    const version = avatarVersion
    if (!session.value || !username.value) return
    try {
      const r = await getMyAvatar()
      if (version !== avatarVersion) return
      if (r.code !== 0 || r.data?.username !== username.value) throw new Error(r.message || '读取当前账号头像失败')
      avatar.value = r.data.image
      avatarReadError.value = ''
    } catch (e) {
      if (version === avatarVersion) avatarReadError.value = toErrorText(e, '读取头像失败')
    }
  }

  async function saveAvatar(file: File | null) {
    const version = ++avatarVersion
    const r = file ? await uploadMyAvatar(file, username.value) : await deleteMyAvatar(username.value)
    if (version !== avatarVersion) return false
    if (r.code !== 0 || r.data?.username !== username.value) throw new Error(r.message || '头像保存失败')
    ++avatarVersion
    avatar.value = r.data.image
    avatarReadError.value = ''
    return true
  }

  function resetAvatar() {
    ++avatarVersion
    avatar.value = null
    avatarReadError.value = ''
  }

  /** 路由守卫仅用于导航，真正鉴权由服务端的 HttpOnly Cookie 完成。 */
  const loggedIn = computed(() => session.value)

  function setNickname(n: string) {
    nickname.value = n
    localStorage.setItem(workspaceKey(NICKNAME_KEY), n)
  }

  function setAdmin(isAdmin: boolean) {
    admin.value = isAdmin
    localStorage.setItem(workspaceKey(ADMIN_KEY), String(isAdmin))
  }

  function setLogin(u: string, n?: string, isAdmin = false) {
    resetAvatar()
    clearDiagnoseHandoffs()
    generation = rememberLogin(u, n, isAdmin)
    username.value = u
    session.value = true
    admin.value = isAdmin
    nickname.value = n || u
    revoke('local')
  }

  function clearState() {
    useEdition().setEdition('')
    useActiveTeam().setActiveTeam(null)
    clearScheduleDraft()
    resetAvatar()
    clearDiagnoseHandoffs()
    sessionStorage.removeItem(workspaceKey(TERMINAL_QUICK_KEY))
    username.value = ''
    nickname.value = ''
    admin.value = false
    session.value = false
  }

  function clear() {
    const current = localStorage.getItem(workspaceKey(GENERATION_KEY))
    if (current !== generation) {
      revokeFromStorage()
      return
    }
    clearState()
    localStorage.removeItem(workspaceKey(USERNAME_KEY))
    localStorage.removeItem(workspaceKey(NICKNAME_KEY))
    localStorage.removeItem(workspaceKey(ADMIN_KEY))
    // 旧版本留下的所有者标记：升级后统一清掉，不再有任何界面据它放行
    localStorage.removeItem(workspaceKey('aiops.owner'))
    localStorage.removeItem(workspaceKey(SESSION_KEY))
    // 跨账号不能串数据：会话标签里存着标题和会话 ID，
    // 不清的话下一个登录的人能在标签栏看到上一个账号的会话。
    localStorage.removeItem(workspaceKey('aiops.openTabs'))
    generation = advanceGeneration()
    revoke('local')
  }

  function revokeFromStorage() {
    if (!session.value) return
    const signedIn = localStorage.getItem(workspaceKey(SESSION_KEY)) === '1'
      && !!localStorage.getItem(workspaceKey(USERNAME_KEY))
    clearState()
    revoke(signedIn ? 'remote-login' : 'remote-logout')
  }

  function onStorage(event: StorageEvent) {
    if (event.storageArea !== localStorage) return
    const changed = (event.key === workspaceKey(GENERATION_KEY) && event.newValue !== generation)
      || (event.key === workspaceKey(USERNAME_KEY) && event.newValue !== username.value)
      || (event.key === workspaceKey(SESSION_KEY) && event.newValue !== '1')
    if (changed && event.key && event.newValue === localStorage.getItem(event.key)) revokeFromStorage()
  }

  window.addEventListener('storage', onStorage)
  onScopeDispose(() => window.removeEventListener('storage', onStorage))

  return { username, nickname, admin, session, loggedIn, setLogin, setAdmin, setNickname, clear,
    avatar, avatarReadError, loadAvatar, saveAvatar }
})
