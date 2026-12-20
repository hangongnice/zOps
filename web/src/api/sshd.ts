import { http, type ApiResult } from './http'

/**
 * SSH 托管配置：平台只写一个带标记的 drop-in 片段，
 * 不直接改 sshd_config —— 改错主配置会把平台自己锁在门外。
 */
export interface SshdManagedState {
  hostId: number
  hostName: string
  /** 主配置是否启用了 Include /etc/ssh/sshd_config.d/*.conf */
  includeEnabled: boolean
  /** 平台托管片段是否已存在 */
  managed: boolean
  /** 托管片段原文（没有就是空串） */
  dropInContent: string
  port: string
  permitRootLogin: string
  passwordAuthentication: string
  pubkeyAuthentication: string
  permitEmptyPasswords: string
  sshdBin: string
}

export interface SshdManagedForm {
  port: number | null
  permitRootLogin: string
  passwordAuthentication: string
  pubkeyAuthentication: string
}

export const getSshdManaged = (hostId: number) =>
  http.get<never, ApiResult<SshdManagedState>>(`/hosts/${hostId}/ssh-managed`, { timeout: 60000 })

export const saveSshdManaged = (hostId: number, body: SshdManagedForm) =>
  http.put<never, ApiResult<SshdManagedState>>(`/hosts/${hostId}/ssh-managed`, body, {
    timeout: 120000,
  })

export const clearSshdManaged = (hostId: number) =>
  http.delete<never, ApiResult<SshdManagedState>>(`/hosts/${hostId}/ssh-managed`, {
    timeout: 120000,
  })

export const reloadSshd = (hostId: number) =>
  http.post<never, ApiResult<void>>(`/hosts/${hostId}/ssh-managed/reload`, null, {
    timeout: 120000,
  })

export interface SshManagementState {
  active: string
  enabled: string
  config: { key: string; value: string }[]
  user: string
}
export interface SshFile { content: string; revision: string; user?: string }
export interface SshKey {
  name: string
  algorithm: string
  fingerprint: string
  publicKey: string
  managed: boolean
}
export interface SshKeys { user: string; items: SshKey[] }
export interface SshSession {
  user: string
  terminal: string
  address: string
  loginTime: string
  pid: number
  identity: string
}
export type SshServiceOperation = 'start' | 'stop' | 'restart' | 'enable' | 'disable' | 'reload'
const management = (id: number) => `/hosts/${id}/ssh-management`
export const getSshManagementState = (id: number) =>
  http.get<never, ApiResult<SshManagementState>>(`${management(id)}/state`, { timeout: 60000 })
export const operateSshService = (id: number, operation: SshServiceOperation) =>
  http.post<never, ApiResult<{ scheduled: boolean }>>(`${management(id)}/service`, { operation }, { timeout: 60000 })
export const updateSshSetting = (id: number, key: string, value: string) =>
  http.post<never, ApiResult<{ needsReload: boolean }>>(`${management(id)}/setting`, { key, value }, { timeout: 60000 })
export const getSshConfig = (id: number) =>
  http.get<never, ApiResult<SshFile>>(`${management(id)}/config`, { timeout: 60000 })
export const saveSshConfig = (id: number, file: SshFile) =>
  http.post<never, ApiResult<{ needsReload: boolean }>>(`${management(id)}/save-config`, file, { timeout: 60000 })
export const listSshKeys = (id: number) =>
  http.get<never, ApiResult<SshKeys>>(`${management(id)}/keys`, { timeout: 60000 })
export const createSshKey = (id: number, form: { name: string; algorithm: string; passphrase: string }) =>
  http.post<never, ApiResult<SshKeys>>(`${management(id)}/create-key`, form, { timeout: 60000 })
export const deleteSshKey = (id: number, name: string) =>
  http.post<never, ApiResult<SshKeys>>(`${management(id)}/delete-key`, { name }, { timeout: 60000 })
export const getSshPrivateKey = (id: number, name: string) =>
  http.post<never, ApiResult<{ content: string }>>(`${management(id)}/private-key`, { name }, { timeout: 60000 })
export const getSshAuthorizedKeys = (id: number) =>
  http.get<never, ApiResult<SshFile>>(`${management(id)}/authorized-keys`, { timeout: 60000 })
export const saveSshAuthorizedKeys = (id: number, file: SshFile) =>
  http.post<never, ApiResult<{ saved: boolean }>>(`${management(id)}/save-authorized-keys`, file, { timeout: 60000 })
export const listSshSessions = (id: number) =>
  http.get<never, ApiResult<{ items: SshSession[] }>>(`${management(id)}/sessions`, { timeout: 60000 })
export const disconnectSshSession = (id: number, session: SshSession) =>
  http.post<never, ApiResult<{ submitted: boolean }>>(`${management(id)}/disconnect`,
    { pid: session.pid, identity: session.identity }, { timeout: 60000 })
