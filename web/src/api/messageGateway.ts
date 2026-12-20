import { http, type ApiResult } from './http'

export type GatewayProvider = 'weixin' | 'feishu' | 'qq'
export type GatewayTransportMode = 'polling' | 'webhook' | 'websocket'
export interface GatewayChannel {
  id: string
  provider: GatewayProvider
  appId: string
  enabled: boolean
  configured: boolean
  allowedSender: string
  status: string
  transportMode?: GatewayTransportMode
  notifyEvents?: string
}
export interface GatewayForm {
  appId: string
  secret: string
  verification: string
  encryptKey: string
  allowedSender: string
  enabled: boolean
  transportMode?: GatewayTransportMode
  notifyEvents?: string
}
export interface BindingQr {
  ticket: string
  qrUrl: string
  status: 'wait' | 'scanned' | 'need_pin' | 'expired' | 'confirmed' | 'already_bound'
}
const base = '/message-gateway'
export interface GatewayDelivery {
  id: number; provider: GatewayProvider; recipient: string; category: 'inspection' | 'schedule' | 'approval'
  eventKey: string; state: string; reason: string; attempts: number; updatedAt: number
}
export const recentGatewayDeliveries = () => http.get<never, ApiResult<GatewayDelivery[]>>(base + '/deliveries')
export const listChannels = () => http.get<never, ApiResult<GatewayChannel[]>>(base)
export const saveChannel = (provider: GatewayProvider, form: GatewayForm) =>
  http.put<never, ApiResult<GatewayChannel>>(base + '/' + provider, form)
export const unlinkChannel = (provider: GatewayProvider) =>
  http.delete<never, ApiResult<unknown>>(base + '/' + provider)
export const createBindingQr = (signal: AbortSignal) =>
  http.post<never, ApiResult<BindingQr>>(base + '/weixin/qr', null, {signal,timeout:45000})
export const checkBindingQr = (ticket: string, signal: AbortSignal) =>
  http.get<never, ApiResult<BindingQr>>(base + '/weixin/qr/' + encodeURIComponent(ticket), {signal,timeout:45000})
export const submitBindingPin = (ticket: string, pin: string, signal: AbortSignal) =>
  http.post<never, ApiResult<BindingQr>>(base + '/weixin/qr/' + encodeURIComponent(ticket) + '/pin', {pin}, {signal,timeout:45000})
