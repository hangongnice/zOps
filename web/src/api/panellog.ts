import { http, type ApiResult } from './http'

/** 平台自身的运行日志文件（「系统日志」页签的数据源）。 */
export interface AiopsLogFile {
  name: string
  size: number
  modifiedAt: string
}

export interface AiopsLogLine {
  time: string
  level: string
  thread: string
  logger: string
  message: string
  raw: string
}

export interface AiopsLogPage {
  file: string
  total: number
  returned: number
  items: AiopsLogLine[]
}

export const listAiopsLogFiles = () =>
  http.get<never, ApiResult<AiopsLogFile[]>>('/admin/logs/files', { timeout: 30000 })

export const readAiopsLog = (opts: {
  file?: string
  keyword?: string
  level?: string
  from?: string
  to?: string
  limit?: number
  order?: 'tail' | 'head'
} = {}) =>
  http.get<never, ApiResult<AiopsLogPage>>('/admin/logs', {
    params: {
      file: opts.file || undefined,
      keyword: opts.keyword || undefined,
      level: opts.level || undefined,
      from: opts.from || undefined,
      to: opts.to || undefined,
      limit: opts.limit ?? 200,
      order: opts.order ?? 'tail',
    },
    timeout: 30000,
  })
