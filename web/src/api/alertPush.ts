import { http, type ApiResult } from './http'
import type { GatewayProvider } from './messageGateway'

export type PushPriority = 'P0' | 'P1' | 'P2' | 'P3'
export interface PushRoute { priority: PushPriority; channelId: string; recipient: string }
export interface PushChannel {
  id: string
  provider: GatewayProvider
  enabled: boolean
  configured: boolean
  supported: boolean
  recipients: string[]
  reason?: string | null
}
export interface PushDelivery {
  id: number
  alertId: number
  priority: PushPriority
  provider: GatewayProvider
  recipient: string
  status: string
  updatedAt: string
  reason?: string | null
}
export interface PushSettings { channels: PushChannel[]; routes: PushRoute[]; deliveries: PushDelivery[] }

const url = '/alerts/push-settings'
export const getAlertPush = (signal?: AbortSignal) => http.get<never, ApiResult<PushSettings>>(url, {signal})
export const saveAlertPush = (routes: PushRoute[]) => http.put<never, ApiResult<PushSettings>>(url, {routes})
