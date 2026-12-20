import { http, type ApiResult } from './http'

/**
 * 文件共享：SMB / WebDAV / FTP。
 *
 * <p>三类共享的「能管什么」不一样，接口完全一致只是形式统一：
 *   - SMB：平台只写 smb.conf 里带 aiops-managed 标记的区块
 *   - WebDAV：平台只建 aiops-managed-webdav-&lt;名字&gt;.service 这一个单元
 *   - FTP：只读 —— 平台不新建账号，只展示现有名单
 */
export type ShareKind = 'SMB' | 'WEBDAV' | 'FTP'

/** 一种共享类型的探测结果。 */
export interface ShareKindState {
  kind: ShareKind
  label: string
  installed: boolean
  running: boolean
  enabled: boolean
  entryCount: number
  serviceName: string
  /** 一句给人看的说明；不可用时必须写清原因 */
  note: string
  installHint: string
}

export interface ShareStatus {
  hostId: number
  hostName: string
  kinds: ShareKindState[]
  packageManager?: string
}

/** 一个共享项。managed=false 表示主机原有，只展示不可删。 */
export interface ShareEntry {
  name: string
  path: string
  readonly: boolean | null
  account: string
  managed: boolean
  /** 仅 WebDAV：单元的 active / inactive */
  state: string
  note: string
}

export interface ShareEntries {
  kind: ShareKind
  label: string
  installed: boolean
  running: boolean
  /** 这类共享的运作方式说明（FTP 的名单模式、WebDAV 的单元模型） */
  mode: string
  note: string
  items: ShareEntry[]
}

export interface ShareForm {
  name: string
  path: string
  readonly: boolean
  account?: string
  /** 仅 WebDAV 用 */
  port?: number | null
}

export const getShareStatus = (hostId: number) =>
  http.get<never, ApiResult<ShareStatus>>(`/hosts/${hostId}/shares`, { timeout: 90000 })

export const installShareComponent = (hostId: number, kind: ShareKind) =>
  http.post<never, ApiResult<ShareStatus>>(`/hosts/${hostId}/shares/${kind}/install`, null, { timeout: 420000 })

export const listShareEntries = (hostId: number, kind: ShareKind) =>
  http.get<never, ApiResult<ShareEntries>>(`/hosts/${hostId}/shares/${kind}/entries`, {
    timeout: 90000,
  })

export const createShareEntry = (hostId: number, kind: ShareKind, body: ShareForm) =>
  http.post<never, ApiResult<ShareEntries>>(`/hosts/${hostId}/shares/${kind}/entries`, body, {
    timeout: 150000,
  })

export const deleteShareEntry = (hostId: number, kind: ShareKind, name: string) =>
  http.delete<never, ApiResult<ShareEntries>>(
    `/hosts/${hostId}/shares/${kind}/entries/${encodeURIComponent(name)}`,
    { timeout: 150000 },
  )

/** 服务级启停：SMB / FTP 用这个；WebDAV 报错，要走单项接口。 */
export const shareService = (hostId: number, kind: ShareKind, action: 'start' | 'stop' | 'restart') =>
  http.post<never, ApiResult<ShareEntries>>(`/hosts/${hostId}/shares/${kind}/service/${action}`, null, {
    timeout: 150000,
  })

/** WebDAV 单个共享的启停。 */
export const shareEntryService = (
  hostId: number,
  name: string,
  action: 'start' | 'stop' | 'restart',
) =>
  http.post<never, ApiResult<ShareEntries>>(
    `/hosts/${hostId}/shares/WEBDAV/entries/${encodeURIComponent(name)}/service/${action}`,
    null,
    { timeout: 150000 },
  )
