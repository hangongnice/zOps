export const TEAM_WORKSPACE = '/team-edition'

const pathname = typeof window === 'undefined' ? '' : window.location.pathname
export const workspaceBase = pathname === TEAM_WORKSPACE || pathname.startsWith(`${TEAM_WORKSPACE}/`)
  ? TEAM_WORKSPACE : ''

export const workspacePath = (path: string) => `${workspaceBase}${path}`
export const workspaceKey = (key: string, scope = workspaceBase) => scope ? `team.${key}` : key

export function workspaceResource(url: string | undefined, scope = workspaceBase) {
  return url?.startsWith('/api/') ? `${scope}${url}` : url
}
