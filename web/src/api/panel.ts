import { http, type ApiResult } from './http'

export interface PanelRole {
  key: string
  name: string
  description: string
  canLead?: boolean
  taskMode: 'DIAGNOSE' | 'DEPLOY'
  color: string
  model: string
  maxTurns: number
  tools: string[]
  disallowedTools: string[]
  prompt: string
}

export const listPanelRoles = () =>
  http.get<never, ApiResult<PanelRole[]>>('/agent/panel/roles')
