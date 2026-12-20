import { http, type ApiResult } from './http'

export type DbEngine = 'mysql' | 'postgres' | 'redis' | 'mongodb'

export interface DbInstance {
  id: number
  name: string
  hostId: number
  hostName: string
  engine: DbEngine
  port: number
  dbUser: string
  note: string | null
  createdAt: string | null
}

export interface DbInstanceForm {
  name: string
  hostId: number | null
  engine: DbEngine
  port: number
  dbUser: string
  password?: string
  note?: string
}

export interface DetectedDatabase {
  engine: DbEngine
  vendor?: string
  name: string
  source: 'docker' | 'process' | 'systemd'
  port: number | null
  internalPort?: number | null
  local: boolean
  bindIp?: string
  status?: 'running' | 'stopped' | string
  statusDetail?: string
  version?: string
  containerId?: string
  containerName?: string
  image?: string
  unit?: string
  configPath?: string
  dataDir?: string
  pid?: number | null
}

export interface HostDbTarget {
  engine: DbEngine
  source: 'docker' | 'process' | 'systemd'
  name: string
  port?: number | null
  unit?: string
  instanceId?: number | null
}

export interface HostDbOverviewRow {
  name: string
  tables: number
  users: string[]
  owner?: string
  size?: string
  description: string | null
  createdAt: string | null
}

export interface HostDbOverview {
  connected: boolean
  authRequired: boolean
  authHint: string
  version: string
  remoteAccess: boolean
  hostAddress: string
  databases: HostDbOverviewRow[]
  redisSummary?: {
    uptime?: string
    connectedClients?: string
    usedMemoryHuman?: string
    role?: string
  } | null
}

export interface HostDbUser {
  user: string
  host: string
  databases: string[]
}

export interface HostDbConfig {
  revision?: string
  path: string
  content: string
  writable: boolean
  source: 'host' | 'container' | 'none'
}

export interface HostDbLogs {
  source: string
  content: string
}

export interface HostDbSlowLogs {
  enabled: boolean
  longQueryTime: number
  logFile: string
  content: string
}

export const detectDatabases = (hostId: number, signal?: AbortSignal) =>
  http.get<never, ApiResult<{ services: DetectedDatabase[]; warnings: string[] }>>(
    `/hosts/${hostId}/database-services`, { signal, timeout: 45000 },
  )

export const hostDbOverview = (hostId: number, target: HostDbTarget, signal?: AbortSignal) =>
  http.post<never, ApiResult<HostDbOverview>>(
    `/hosts/${hostId}/database-ops/overview`, { target }, { signal, timeout: 90000 },
  )

export const hostDbStatus = (hostId: number, target: HostDbTarget) =>
  http.post<never, ApiResult<Record<string, unknown>>>(
    `/hosts/${hostId}/database-ops/status`, { target }, { timeout: 60000 },
  )

export interface DbLoadSample {
  sampledAt: string
  connections: number | null
  active: number | null
  opsPerSec: number | null
  totalOperations: number | null
  uptimeSeconds: number | null
  memoryBytes: number | null
}

export const hostDbLoad = (hostId: number, target: HostDbTarget, signal: AbortSignal) =>
  http.post<never, ApiResult<DbLoadSample>>(
    `/hosts/${hostId}/database-ops/load`, { target }, { signal, timeout: 30000 },
  )

export interface DatabaseLoadRow {
  name: string
  connections?: number | null
  active?: number | null
  total?: number | null
  keys?: number
  expires?: number
  bytes?: number
  epoch?: string
}
export const databaseLoads = (hostId: number, target: HostDbTarget, signal: AbortSignal) =>
  http.post<never, ApiResult<{ sampledAt: string; databases: DatabaseLoadRow[] }>>(
    `/hosts/${hostId}/database-ops/database-loads`, { target }, { signal, timeout: 35000 },
  )

export const hostDbVariables = (hostId: number, target: HostDbTarget) =>
  http.post<never, ApiResult<Record<string, string>>>(
    `/hosts/${hostId}/database-ops/variables`, { target }, { timeout: 60000 },
  )

export const hostDbSaveVariables = (
  hostId: number,
  target: HostDbTarget,
  variables: Array<{ param: string; value: string | number }>,
  restart = false,
) =>
  http.post<never, ApiResult<{ applied: number; persisted: boolean }>>(
    `/hosts/${hostId}/database-ops/variables/save`, { target, variables, restart }, { timeout: 120000 },
  )

export const hostDbReadConfig = (hostId: number, target: HostDbTarget) =>
  http.post<never, ApiResult<HostDbConfig>>(
    `/hosts/${hostId}/database-ops/config`, { target }, { timeout: 60000 },
  )

export const hostDbSaveConfig = (
  hostId: number,
  target: HostDbTarget,
  content: string,
  revision: string,
  restart = true,
) =>
  http.post<never, ApiResult<{ path: string; backup: string; restarted: boolean }>>(
    `/hosts/${hostId}/database-ops/config/save`, { target, content, restart, revision }, { timeout: 120000 },
  )

export const hostDbLogs = (hostId: number, target: HostDbTarget, tail = 100, timestamps = false) =>
  http.post<never, ApiResult<HostDbLogs>>(
    `/hosts/${hostId}/database-ops/logs`, { target, tail, timestamps }, { timeout: 60000 },
  )

export const hostDbSlowLogs = (hostId: number, target: HostDbTarget, tail = 200) =>
  http.post<never, ApiResult<HostDbSlowLogs>>(
    `/hosts/${hostId}/database-ops/slow-logs`, { target, tail }, { timeout: 60000 },
  )

export const hostDbUsers = (hostId: number, target: HostDbTarget) =>
  http.post<never, ApiResult<HostDbUser[]>>(
    `/hosts/${hostId}/database-ops/users`, { target }, { timeout: 60000 },
  )

export const hostDbCreateUser = (
  hostId: number,
  body: {
    target: HostDbTarget
    user: string
    host: string
    password: string
    databases: string[]
    privilege?: string
  },
) =>
  http.post<never, ApiResult<HostDbUser[]>>(
    `/hosts/${hostId}/database-ops/users/create`, body, { timeout: 60000 },
  )

export const hostDbUpdateUser = (
  hostId: number,
  body: {
    target: HostDbTarget
    user: string
    host: string
    password?: string
    databases?: string[]
  },
) =>
  http.post<never, ApiResult<HostDbUser[]>>(
    `/hosts/${hostId}/database-ops/users/update`, body, { timeout: 60000 },
  )

export const hostDbDropUser = (hostId: number, target: HostDbTarget, user: string, host: string) =>
  http.post<never, ApiResult<HostDbUser[]>>(
    `/hosts/${hostId}/database-ops/users/drop`, { target, user, host }, { timeout: 60000 },
  )

export const hostDbAddGrant = (
  hostId: number,
  target: HostDbTarget,
  user: string,
  host: string,
  database: string,
) =>
  http.post<never, ApiResult<void>>(
    `/hosts/${hostId}/database-ops/grants/add`, { target, user, host, database }, { timeout: 60000 },
  )

export const hostDbRevokeGrant = (
  hostId: number,
  target: HostDbTarget,
  user: string,
  host: string,
  database: string,
) =>
  http.post<never, ApiResult<void>>(
    `/hosts/${hostId}/database-ops/grants/revoke`, { target, user, host, database }, { timeout: 60000 },
  )

export const hostDbCreateDatabase = (
  hostId: number,
  body: {
    target: HostDbTarget
    name: string
    charset?: string
    collation?: string
    userMode?: 'none' | 'select' | 'create'
    username?: string
    host?: string
    password?: string
    description?: string
  },
) =>
  http.post<never, ApiResult<void>>(
    `/hosts/${hostId}/database-ops/databases/create`, body, { timeout: 60000 },
  )

export const hostDbDropDatabase = (hostId: number, target: HostDbTarget, name: string) =>
  http.post<never, ApiResult<void>>(
    `/hosts/${hostId}/database-ops/databases/drop`, { target, name }, { timeout: 60000 },
  )

export const hostDbUpdateDescription = (
  hostId: number,
  target: HostDbTarget,
  name: string,
  description: string,
) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/database-ops/databases/description`, { target, name, description }, { timeout: 60000 },
  )

export const hostDbRemoteAccess = (
  hostId: number,
  target: HostDbTarget,
  enable: boolean,
  password?: string,
) =>
  http.post<never, ApiResult<{ remoteAccess: boolean }>>(
    `/hosts/${hostId}/database-ops/remote-access`, { target, enable, password }, { timeout: 60000 },
  )

export const hostDbRootPassword = (hostId: number, target: HostDbTarget, password: string) =>
  http.post<never, ApiResult<void>>(
    `/hosts/${hostId}/database-ops/root-password`, { target, password }, { timeout: 60000 },
  )

export const hostDbControlService = (
  hostId: number,
  target: HostDbTarget,
  operation: 'start' | 'stop' | 'restart',
) =>
  http.post<never, ApiResult<DbServiceState>>(
    `/hosts/${hostId}/database-ops/service`, { target, operation }, { timeout: 180000 },
  )

export const hostDbListBackups = (hostId: number, target: HostDbTarget, database = '') =>
  http.post<never, ApiResult<BackupFile[]>>(
    `/hosts/${hostId}/database-ops/backups`, { target, database }, { timeout: 60000 },
  )

export const hostDbCreateBackup = (hostId: number, target: HostDbTarget, database: string) =>
  http.post<never, ApiResult<BackupFile[]>>(
    `/hosts/${hostId}/database-ops/backups/create`, { target, database }, { timeout: 600000 },
  )

export const hostDbRestoreBackup = (
  hostId: number,
  target: HostDbTarget,
  file: string,
  database: string,
  filterDatabase = '',
) =>
  http.post<never, ApiResult<BackupFile[]>>(
    `/hosts/${hostId}/database-ops/backups/restore`,
    { target, file, database, filterDatabase },
    { timeout: 600000 },
  )

export const hostDbDeleteBackup = (
  hostId: number,
  target: HostDbTarget,
  file: string,
  filterDatabase = '',
) =>
  http.post<never, ApiResult<BackupFile[]>>(
    `/hosts/${hostId}/database-ops/backups/delete`, { target, file, filterDatabase }, { timeout: 60000 },
  )

export const hostDbRedisExec = (hostId: number, target: HostDbTarget, command: string) =>
  http.post<never, ApiResult<{ output: string }>>(
    `/hosts/${hostId}/database-ops/redis-exec`, { target, command }, { timeout: 45000 },
  )

export const hostDbTables = (hostId: number, target: HostDbTarget, database: string) =>
  http.post<never, ApiResult<string[]>>(
    `/hosts/${hostId}/database-ops/tables`, { target, database }, { timeout: 60000 },
  )

export const hostDbQuery = (
  hostId: number,
  target: HostDbTarget,
  database: string | null,
  sql: string,
) =>
  http.post<never, ApiResult<QueryResult>>(
    `/hosts/${hostId}/database-ops/query`, { target, database, sql }, { timeout: 60000 },
  )

export interface QueryResult {
  engine: string
  columns: string[]
  rows: string[][]
  rowCount: number
  truncated: boolean
  raw: string
}

export const listDbInstances = () =>
  http.get<never, ApiResult<DbInstance[]>>('/db-instances')

export const createDbInstance = (body: DbInstanceForm) =>
  http.post<never, ApiResult<DbInstance>>('/db-instances', body)

export const updateDbInstance = (id: number, body: DbInstanceForm) =>
  http.put<never, ApiResult<DbInstance>>(`/db-instances/${id}`, body)

export const deleteDbInstance = (id: number) =>
  http.delete<never, ApiResult<void>>(`/db-instances/${id}`)

export const testDbInstance = (id: number) =>
  http.post<never, ApiResult<{ ok: boolean; tookMs: number }>>(`/db-instances/${id}/test`, null, {
    timeout: 60000,
  })

export const listDatabases = (id: number) =>
  http.get<never, ApiResult<string[]>>(`/db-instances/${id}/databases`, { timeout: 60000 })

export const listTables = (id: number, database: string) =>
  http.get<never, ApiResult<string[]>>(`/db-instances/${id}/tables`, {
    params: { database },
    timeout: 60000,
  })

export const runQuery = (id: number, database: string | null, sql: string) =>
  http.post<never, ApiResult<QueryResult>>(
    `/db-instances/${id}/query`,
    { database, sql },
    { timeout: 60000 },
  )

export interface DbSummary {
  name: string
  /** -1 表示没权限统计 */
  tables: number
}

export const listDbSummaries = (id: number) =>
  http.get<never, ApiResult<DbSummary[]>>(`/db-instances/${id}/databases/summary`, {
    timeout: 60000,
  })

export const createDatabase = (id: number, name: string, charset: string) =>
  http.post<never, ApiResult<void>>(`/db-instances/${id}/databases`, { name, charset }, {
    timeout: 60000,
  })

export const dropDatabase = (id: number, name: string) =>
  http.delete<never, ApiResult<void>>(`/db-instances/${id}/databases/${encodeURIComponent(name)}`, {
    timeout: 60000,
  })

export interface DbUser {
  user: string
  host: string
}

export interface BackupFile {
  name: string
  size: number
  mtime: number
}

export interface DbServiceState {
  mode: 'docker' | 'systemd' | 'none'
  name: string
  status: string
}

export const listDbUsers = (id: number) =>
  http.get<never, ApiResult<DbUser[]>>(`/db-instances/${id}/admin/users`, { timeout: 60000 })

export const createDbUser = (
  id: number,
  body: { user: string; host: string; password: string; database: string; privilege: string },
) =>
  http.post<never, ApiResult<DbUser[]>>(`/db-instances/${id}/admin/users`, body, {
    timeout: 60000,
  })

export const dropDbUser = (id: number, user: string, host: string) =>
  http.delete<never, ApiResult<DbUser[]>>(`/db-instances/${id}/admin/users`, {
    params: { user, host },
    timeout: 60000,
  })

export const listBackups = (id: number) =>
  http.get<never, ApiResult<BackupFile[]>>(`/db-instances/${id}/admin/backups`, {
    timeout: 60000,
  })

export const createBackup = (id: number, database: string) =>
  http.post<never, ApiResult<BackupFile[]>>(`/db-instances/${id}/admin/backups`, { database }, {
    timeout: 600000,
  })

export const restoreBackup = (id: number, file: string, database: string) =>
  http.post<never, ApiResult<BackupFile[]>>(`/db-instances/${id}/admin/backups/restore`, { file, database }, {
    timeout: 600000,
  })

export const deleteBackup = (id: number, file: string) =>
  http.delete<never, ApiResult<BackupFile[]>>(`/db-instances/${id}/admin/backups`, {
    params: { file },
    timeout: 60000,
  })

export const getDbService = (id: number) =>
  http.get<never, ApiResult<DbServiceState>>(`/db-instances/${id}/admin/service`, {
    timeout: 60000,
  })

export const controlDbService = (id: number, action: 'start' | 'stop' | 'restart') =>
  http.post<never, ApiResult<DbServiceState>>(`/db-instances/${id}/admin/service/${action}`, null, {
    timeout: 180000,
  })

export interface DbOverviewRow {
  name: string
  tables: number
  users: string[]
  description: string | null
  createdAt: string | null
}

export interface DbOverview {
  version: string
  databases: DbOverviewRow[]
}

export const getDbOverview = (id: number) =>
  http.get<never, ApiResult<DbOverview>>(`/db-instances/${id}/admin/overview`, { timeout: 90000 })

export const updateDbDescription = (id: number, name: string, description: string) =>
  http.post<never, ApiResult<string>>(`/db-instances/${id}/admin/description`, { name, description }, {
    timeout: 60000,
  })
