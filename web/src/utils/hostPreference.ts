import { workspaceKey } from './workspace'

type Page = 'overview' | 'vms'

function key(page: Page) {
  const user = localStorage.getItem(workspaceKey('aiops.username'))
  return user ? workspaceKey(`aiops.host.${page}.${user}`) : null
}

export function lastHost(page: Page) {
  try {
    const k = key(page)
    return k ? localStorage.getItem(k) : null
  } catch { return null }
}

export function rememberHost(page: Page, id: number | 'all') {
  try {
    const k = key(page)
    if (k) localStorage.setItem(k, String(id))
  } catch { /* 存储不可用时仍允许切换主机。 */ }
}
