import { http } from '@/api/http'
import { rememberLogin } from '@/stores/auth'
import { useEdition } from '@/composables/useEdition'

// 只替换 API 边界；运行真实入口、路由、侧栏与组件，不连接已有后端。
const params = new URLSearchParams(location.search)
const mode = params.get('mode') === 'enterprise' ? 'enterprise' : 'personal'
const admin = mode === 'enterprise'
const capabilities = { managedEnabled: false, releaseEnabled: false, mailEnabled: false, mailConfigured: false }
const provider = { id: 'custom', displayName: '自定义', usable: true, baseUrl: '', note: '' }
const model = { provider: 'custom', model: '', hasKey: false, keySource: 'none', maskedKey: '', customBaseUrl: '',
  providers: [provider], saved: {}, savedByUser: { provider: 'custom', saved: {} }, contextWindows: {}, efforts: {},
  contextWindow: 0, effort: '', webSearchEnabled: false, webSearchSupported: false, webSearchMasterEnabled: false, userConfigured: false }
const me = { id: 1, username: 'visual-preview', nickname: '界面预览', admin, email: 'preview@example.test' }
const fixture: Record<string, unknown> = {
  '/settings/public': { systemName: '智维', shortName: '智维', logoType: 'default', deploymentMode: mode, registrationEnabled: false },
  '/settings': { 'system.name': '智维', 'system.short_name': '智维', 'system.registration_enabled': 'false', 'agent.approval_mode': 'default', approvalModes: [], guardAsk: '', guardAllow: '', guardDeny: '' },
  '/settings/my': { isAdmin: admin, canWriteSharedSettings: !admin, platformCapabilities: capabilities, approvalMode: 'default', approvalModes: [] },
  '/system/mode': { mode, admin }, '/users/me': me, '/users/me/avatar': { username: me.username, image: null },
  '/hosts': [], '/host-groups': [], '/agent/sessions': [], '/workspaces': [],
  '/llm/my': model, '/llm/my/models': { ok: true, models: [] },
  '/llm/free': { config: { enabled: false, configured: false }, today: {}, users: [] },
  '/teams/my': [], '/teams/default': { teamId: null, teamName: null },
  '/teams/overview': { teamCount: 0, teams: [] },
  '/registration/onboarding': { required: false, teams: [], pendingTeam: null },
  '/mail/my': { enabled: false, address: '', defaultAddress: me.email, globalEnabled: false, events: [] },
  '/mail/config': { enabled: false, smtpHost: '', smtpPort: 465, smtpSsl: 'SSL', fromAddress: '', secretSet: false },
}
const requests: Array<{ method: string; path: string }> = []
http.defaults.adapter = async config => {
  const path = (config.url || '').split('?')[0]
  const method = (config.method || 'get').toUpperCase()
  requests.push({ method, path })
  const readonly = method === 'GET'
  const data = path.includes('unread') ? { count: 0 } : fixture[path]
  return { config, status: 200, statusText: 'OK', headers: {}, data: {
    code: readonly && data !== undefined ? 0 : 503,
    message: readonly ? '本地预览未模拟此接口' : '本地预览不执行真实写入',
    data: readonly ? data ?? null : null,
  } }
}
console.assert(Object.values(capabilities).every(v => v === false), '初始能力状态应全部未启用')
console.assert(!Object.keys(fixture).some(path => /^https?:/.test(path)), '预览数据不得包含外部接口')
Object.assign(window, { __experiencePreview: { requests, mode } })
window.fetch = async () => new Response(JSON.stringify({ code: 503, message: '本地预览禁止额外网络请求', data: null }), { status: 503 })
if (localStorage.getItem('aiops.username') && localStorage.getItem('aiops.username') !== me.username) {
  throw new Error('此预览端口已有其他账号数据，请换用空闲端口，不覆盖现有浏览器数据。')
}
rememberLogin(me.username, me.nickname, admin)
useEdition().setPlatformMode(mode)
history.replaceState(null, '', params.get('page') || '/welcome')
await import('@/main')
