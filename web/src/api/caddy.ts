import { http, unwrapResult, type ApiResult } from './http'
export interface CaddySite {
  name: string
  domain: string
  upstream: string
  scheme: 'http' | 'https'
  revision: string
}
export interface CaddyState {
  installed: boolean
  version: string
  active: string
  ready: boolean
  reason: string
  sites: CaddySite[]
  unknownFiles: number
  canWrite: boolean
}
export type CaddyForm = Omit<CaddySite, 'revision'> & { revision?: string }
export function caddyState(host: number) {
  return unwrapResult(http.get<never, ApiResult<CaddyState>>(`/hosts/${host}/caddy`, { timeout: 65000 }))
}
export async function saveCaddy(host: number, input: CaddyForm, edit = false) {
  const path = `/hosts/${host}/caddy${edit ? `/${encodeURIComponent(input.name)}` : ''}`
  return unwrapResult(
    http.request<never, ApiResult<CaddyState>>({
      url: path,
      method: edit ? 'PUT' : 'POST',
      data: input,
      timeout: 110000,
    }),
  )
}
export function deleteCaddy(host: number, site: Pick<CaddySite, 'name' | 'revision'>) {
  return unwrapResult(
    http.delete<never, ApiResult<CaddyState>>(`/hosts/${host}/caddy/${encodeURIComponent(site.name)}`, {
      data: { revision: site.revision },
      timeout: 110000,
    }),
  )
}
