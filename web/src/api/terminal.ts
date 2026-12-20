import { http, type ApiResult } from './http'

export const terminalTicket = (hostId: number) =>
  http.post<never, ApiResult<{
    ticket: string
    expiresIn: number
    allowInteractive?: boolean
    mode?: 'interactive' | 'guarded'
  }>>(
    '/ops/terminal/ticket',
    { hostId },
  )

/** 受控命令拦截配置及当前账号的编辑能力。 */
export const getBlockedCommandSettings = () =>
  http.get<never, ApiResult<{ items: string[]; canEdit: boolean }>>('/terminal/blocked-commands/settings', { timeout: 30000 })

/** 仅服务端受控命令模式匹配；PTY 交互终端不适用。 */
export const getBlockedCommands = () =>
  http.get<never, ApiResult<string[]>>('/terminal/blocked-commands', { timeout: 30000 })

export const saveBlockedCommands = (items: string[]) =>
  http.post<never, ApiResult<string[]>>('/terminal/blocked-commands', { items }, { timeout: 30000 })

/** 终端 AI 助手设置：开关、触发前缀、风险命令清单。 */
export interface TerminalAiSettings {
  canEdit: boolean
  enabled: boolean
  prefix: string
  riskCommands: string[]
  defaultRiskCommands: string[]
  prefixes: string[]
}

export const getTerminalAiSettings = () =>
  http.get<never, ApiResult<TerminalAiSettings>>('/terminal/ai', { timeout: 30000 })

export const saveTerminalAiSettings = (body: {
  enabled: boolean
  prefix: string
  riskCommands: string[]
}) =>
  http.post<never, ApiResult<TerminalAiSettings>>('/terminal/ai', body, { timeout: 30000 })
