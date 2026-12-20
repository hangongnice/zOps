import { http, type ApiResult } from './http'

/**
 * 网站（nginx）管理。
 *
 * <p>平台只写 `/etc/nginx/conf.d/aiops-{name}.conf`，绝不改主机上的 `nginx.conf`；
 * 建站/改站写完会做 `nginx -t`，校验通过也不自动 reload —— 重载是单独的动作。
 */
export type SiteType = 'static' | 'proxy'

/** 一个平台站点。enabled 看的是 `.conf` 还是 `.conf.disabled`。 */
export interface WebsiteSite {
  name: string
  domains: string[]
  type: SiteType
  rootPath: string
  upstream: string
  port: number
  ssl: boolean
  enabled: boolean
  managed: boolean
}

export interface WebsiteState {
  hostId: number
  hostName: string
  nginxInstalled: boolean
  nginxRunning: boolean
  nginxVersion: string
  /** 非空表示 nginx 由应用商店的容器提供，值是容器名 */
  nginxContainer?: string
  configDirPresent: boolean
  sites: WebsiteSite[]
  note: string
}

export interface WebsiteDetail {
  site: WebsiteSite
  config: string
  accessLog: string[]
  errorLog: string[]
}

export interface WebsiteLogs {
  access: string[]
  error: string[]
}

export interface WebsiteForm {
  name: string
  domains: string
  type: SiteType
  rootPath: string
  upstream: string
  port: number
}

export const listWebsites = (hostId: number) =>
  http.get<never, ApiResult<WebsiteState>>(`/hosts/${hostId}/websites`, { timeout: 60000 })

export const createWebsite = (hostId: number, body: WebsiteForm) =>
  http.post<never, ApiResult<WebsiteState>>(`/hosts/${hostId}/websites`, body, {
    timeout: 120000,
  })

export const getWebsite = (hostId: number, name: string) =>
  http.get<never, ApiResult<WebsiteDetail>>(
    `/hosts/${hostId}/websites/${encodeURIComponent(name)}`,
    { timeout: 60000 },
  )

export const updateWebsite = (hostId: number, name: string, body: WebsiteForm) =>
  http.put<never, ApiResult<WebsiteState>>(
    `/hosts/${hostId}/websites/${encodeURIComponent(name)}`,
    body,
    { timeout: 120000 },
  )

export const deleteWebsite = (hostId: number, name: string) =>
  http.delete<never, ApiResult<WebsiteState>>(
    `/hosts/${hostId}/websites/${encodeURIComponent(name)}`,
    { timeout: 120000 },
  )

export const enableWebsite = (hostId: number, name: string) =>
  http.post<never, ApiResult<WebsiteState>>(
    `/hosts/${hostId}/websites/${encodeURIComponent(name)}/enable`,
    null,
    { timeout: 120000 },
  )

export const disableWebsite = (hostId: number, name: string) =>
  http.post<never, ApiResult<WebsiteState>>(
    `/hosts/${hostId}/websites/${encodeURIComponent(name)}/disable`,
    null,
    { timeout: 120000 },
  )

export const getWebsiteLogs = (hostId: number, name: string, lines = 100) =>
  http.get<never, ApiResult<WebsiteLogs>>(
    `/hosts/${hostId}/websites/${encodeURIComponent(name)}/logs`,
    { params: { lines }, timeout: 60000 },
  )

/** 自签证书：平台只做自签，不做 Let's Encrypt（需要 ACME 客户端与公网可达）。 */
export const issueWebsiteCertificate = (hostId: number, name: string) =>
  http.post<never, ApiResult<WebsiteState>>(
    `/hosts/${hostId}/websites/${encodeURIComponent(name)}/certificate`,
    null,
    { timeout: 180000 },
  )

export const reloadNginx = (hostId: number) =>
  http.post<never, ApiResult<void>>(`/hosts/${hostId}/websites/reload`, null, {
    timeout: 120000,
  })

export interface WebsiteCertificateInfo {
  subject: string; issuer: string; notBefore: string; notAfter: string
  domains: string[]; fingerprint: string; selfSigned: boolean; pem: string
}
export const getWebsiteCertificate = (hostId: number, name: string) =>
  http.get<never, ApiResult<WebsiteCertificateInfo>>(`/hosts/${hostId}/websites/${encodeURIComponent(name)}/certificate`, { timeout: 60000 })
export const importWebsiteCertificate = (hostId: number, name: string, body: { certificate: string; privateKey: string }) =>
  http.put<never, ApiResult<WebsiteState>>(`/hosts/${hostId}/websites/${encodeURIComponent(name)}/certificate`, body, { timeout: 180000 })
