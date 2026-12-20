import { http, type ApiResult } from './http'

/** 被管主机的系统日志。type: syslog / auth / ssh */
export interface HostLogView {
  type: string
  lines: number
  text: string
}

/** 结构化的一行主机日志。 */
export interface HostLogLine {
  time: string
  priority: string
  priorityLabel: string
  priorityTone: 'danger' | 'warning' | 'info' | string
  service: string
  message: string
  raw: string
}

export interface HostLogParsed {
  type: string
  count: number
  items: HostLogLine[]
  services: string[]
}

export const getHostLogs = (hostId: number, type: string, lines = 200) =>
  http.get<never, ApiResult<HostLogView>>(`/hosts/${hostId}/host-logs`, {
    params: { type, lines },
    timeout: 60000,
  })

/**
 * 结构化日志：服务端已经把文本拆成「时间/优先级/服务/消息」。
 *
 * <p>筛选也在服务端做 —— 前端只需要把条件传过去，不用自己再解析一遍文本。
 */
export const getHostLogsParsed = (
  hostId: number,
  opts: { type?: string; lines?: number; keyword?: string; priority?: string; serviceName?: string } = {},
) =>
  http.get<never, ApiResult<HostLogParsed>>(`/hosts/${hostId}/host-logs/parsed`, {
    params: {
      type: opts.type ?? 'syslog',
      lines: opts.lines ?? 200,
      keyword: opts.keyword || undefined,
      priority: opts.priority || undefined,
      serviceName: opts.serviceName || undefined,
    },
    timeout: 60000,
  })
