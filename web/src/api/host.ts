import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'

export interface Host {
  id: number
  name: string
  host: string
  port: number
  username: string
  osDesc: string | null
  hostKeyType: string | null
  hostKeyFp: string | null
  /** 旧服务端可能尚未提供这些认证状态字段。 */
  authType?: 'PASSWORD' | 'PRIVATE_KEY'
  hasPrivateKey?: boolean
  hasPassphrase?: boolean
  /** 当前连接配置真实 SSH 认证成功的时间；失败或配置变更后为空。 */
  sshVerifiedAt?: string | null
  note: string | null
  createdBy: string | null
  createdAt: string
  updatedAt: string
  /** 资产属性：环境 / 机房 / 标签 / 负责人，用于按环境分组与筛选。 */
  env: string | null
  room: string | null
  tags: string | null
  owner: string | null
  specCpu: number | null
  specMemMb: number | null
  specDiskGb: number | null
  /** 到期日（yyyy-MM-dd）。 */
  expireAt: string | null
  /** online / offline / unknown，由可达性探测回写。 */
  status: string | null
  lastCheckAt: string | null
  lastCheckError: string | null
  /** 企业版：所属团队（null = 个人主机）。 */
  teamId: number | null
  /** 当前账号是否拥有该主机的管理权（修改凭据、改密、SSH 管理、真交互终端）。 */
  canManage?: boolean | null
  /** 主机列表给出的托管写能力，各操作仍受服务端专门权限限制。 */
  canWriteManaged?: boolean | null
}

export interface HostForm {
  name: string
  host: string
  port: number | null
  username: string

  authType?: 'PASSWORD' | 'PRIVATE_KEY'
  password?: string
  privateKey?: string
  passphrase?: string
  clearPassphrase?: boolean
  hostKeyFp?: string
  note?: string
  env?: string
  room?: string
  tags?: string
  owner?: string
  specCpu?: number | null
  specMemMb?: number | null
  specDiskGb?: number | null
  expireAt?: string | null
  /** 企业版：所属团队（null = 个人主机）。 */
  teamId?: EntityId | null
}

export interface ProbeResult {
  online: boolean
  error: string | null
  checkedAt: string
}

export interface TestResult {
  connected: boolean
  hostKeyType: string
  hostKeyFp: string
  serverVersion: string
  osDesc: string
  durationMs: number
  errorMessage: string
  pinningActive: boolean
}

export const listHosts = () => http.get<never, ApiResult<Host[]>>('/hosts')

export const getHost = (id: number) => http.get<never, ApiResult<Host>>(`/hosts/${id}`)

export const createHost = (form: HostForm) =>
  http.post<never, ApiResult<Host>>('/hosts', form)

export const updateHost = (id: number, form: HostForm) =>
  http.put<never, ApiResult<Host>>(`/hosts/${id}`, form)

export const deleteHost = (id: number) =>
  http.delete<never, ApiResult<null>>(`/hosts/${id}`)

export const testHost = (id: number) =>
  http.post<never, ApiResult<TestResult>>(`/hosts/${id}/test`, null, { timeout: 60000 })

/** 手动探一次可达性，结果会回写到主机状态。 */
export const probeHost = (id: number) =>
  http.post<never, ApiResult<ProbeResult>>(`/hosts/${id}/probe`, null, { timeout: 60000 })

/** 只读主机指纹，不发送口令。首次登记时用它拿到指纹，再去可信渠道核对。 */
export interface FingerprintProbe {
  ok: boolean
  hostKeyType: string
  hostKeyFp: string
  serverVersion: string
  durationMs: number
  errorMessage: string
  /** 已经保存的指纹（可能是旧的） */
  savedFp: string
  /** 探测结果与已保存的是否一致；没保存过为 null */
  matchesSaved: boolean | null
}

export const probeHostFingerprint = (id: number) =>
  http.post<never, ApiResult<FingerprintProbe>>(`/hosts/${id}/fingerprint`, null, {
    timeout: 60000,
  })

/**
 * 保存用户核对过的主机指纹。
 *
 * <p>带上 observedFp（刚才探测到的值），后端会逐字比对，防止请求被改写成别的指纹。
 */
export const saveHostFingerprint = (
  id: number,
  payload: { hostKeyFp: string; observedFp: string; hostKeyType: string; expectedHost: string; expectedPort: number },
) =>
  http.post<never, ApiResult<{ hostKeyFp: string }>>(
    `/hosts/${id}/fingerprint/confirm`,
    payload,
  )
