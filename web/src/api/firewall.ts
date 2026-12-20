import { http, type ApiResult } from './http'

/** 一条 INPUT 规则。managed = 平台添加（带 aiops-managed 注释），只有这些能删。 */
export interface FirewallRule {
  num: number
  protocol: string
  source: string
  port: string
  action: string
  comment: string
  managed: boolean
  spec: string
}

export interface PortForward {
  srcPort: number
  protocol: string
  destIp: string
  destPort: number
  preSpec: string
  postSpec: string
}

export interface FirewallState {
  revision: string
  hostId: number
  hostName: string
  engine: string
  available: boolean
  policy: string
  rules: FirewallRule[]
  forwards: PortForward[]
  ipForward: boolean
  icmpDisabled: boolean
  dockerPresent: boolean
  ufwActive: boolean
  note: string
  dockerUserRules: string[]
  publishedPorts: string[]
}

export interface NewRule {
  action: 'ACCEPT' | 'DROP'
  protocol: 'tcp' | 'udp'
  port: number
  source: string
}

export const getFirewallRules = (hostId: number) =>
  http.get<never, ApiResult<FirewallState>>(`/hosts/${hostId}/firewall/rules`, { timeout: 60000 })

export const addFirewallRule = (hostId: number, rule: NewRule) =>
  http.post<never, ApiResult<FirewallState>>(`/hosts/${hostId}/firewall/rules`, rule, {
    timeout: 60000,
  })

export const deleteFirewallRule = (hostId: number, rule: FirewallRule, revision: string) =>
  http.delete<never, ApiResult<FirewallState>>(`/hosts/${hostId}/firewall/rules/${rule.num}`, {
    data: { revision, spec: rule.spec },
    timeout: 60000,
  })

export const setFirewallIcmp = (hostId: number, enabled: boolean) =>
  http.put<never, ApiResult<FirewallState>>(
    `/hosts/${hostId}/firewall/icmp`,
    null,
    { params: { enabled }, timeout: 60000 },
  )

export const addPortForward = (
  hostId: number,
  body: { protocol: 'tcp' | 'udp'; srcPort: number; destIp: string; destPort: number },
) =>
  http.post<never, ApiResult<FirewallState>>(`/hosts/${hostId}/firewall/forwards`, body, {
    timeout: 60000,
  })

export const deletePortForward = (hostId: number, forward: PortForward, revision: string) =>
  http.delete<never, ApiResult<FirewallState>>(`/hosts/${hostId}/firewall/forwards`, {
    params: { srcPort: forward.srcPort, protocol: forward.protocol },
    data: { revision, spec: forward.preSpec },
    timeout: 60000,
  })
