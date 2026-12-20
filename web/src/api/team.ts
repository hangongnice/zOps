import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'

// ==================== 类型定义 ====================
export interface Team {
  id: number
  name: string
  description: string
  ownerId: number
  createdAt: string
  updatedAt: string
  /** 当前登录人在团队中的角色（后端 /teams/my 返回）。 */
  myRole?: 'ADMIN' | 'OPERATOR' | 'READONLY' | null
}

export interface TeamMember {
  id: number
  userId: number
  username: string
  nickname: string | null
  role: 'ADMIN' | 'OPERATOR' | 'READONLY'
  joinedAt: string
}

export interface TeamDetail extends Team {
  members: TeamMember[]
}

export interface CreateTeamRequest {
  name: string
  description?: string
}

export interface InviteMemberRequest {
  userId: number
  role: 'ADMIN' | 'OPERATOR' | 'READONLY'
}

export interface UpdateRoleRequest {
  role: 'ADMIN' | 'OPERATOR' | 'READONLY'
  successorId?: number
}

export interface InvitableUser {
  id: number
  username: string
  nickname: string | null
}

export interface TeamInvitation {
  id: number
  teamId: number
  teamName: string
  inviterId: number
  inviterName: string
  inviteeId: number
  inviteeName: string
  role: 'ADMIN' | 'OPERATOR' | 'READONLY'
  status: string
  createdAt: string
}

export interface TeamSummary {
  id: number
  name: string
  myRole: 'ADMIN' | 'OPERATOR' | 'READONLY' | null
  memberCount: number
  hostCount: number
  occupiedCount: number
  /** 本团队中最近 15 分钟登录过的人数（不是全平台汇总）。 */
  recentLoginCount: number
}

export interface TeamOverview {
  teamCount: number
  memberCount: number
  hostCount: number
  occupiedCount: number
  onlineCount: number
  teams: TeamSummary[]
}

// ==================== API 接口 ====================

/**
 * 创建团队
 */
export const createTeam = (body: CreateTeamRequest) =>
  http.post<never, ApiResult<Team>>('/teams', body)

/**
 * 获取我参与的所有团队
 */
export const getMyTeams = () =>
  http.get<never, ApiResult<Team[]>>('/teams/my')

/** 解散时仍在组内的成员可按原角色查看历史。 */
export const getArchivedTeams = () =>
  http.get<never, ApiResult<Team[]>>('/teams/archived')

export const getDissolutionDependencies = (teamId: number) =>
  http.get<never, ApiResult<{ hosts: number; unfinishedApprovals: number;
    hostItems?: Array<{ id: number; name: string }>;
    approvalItems?: Array<{ id: number; hostName: string; applicant: string; status: string }> }>>(`/teams/${teamId}/dissolution`)

export const listInvitationHistory = (teamId: number) =>
  http.get<never, ApiResult<TeamInvitation[]>>(`/teams/${teamId}/invitations/history`)

/**
 * 获取团队详情
 */
export const getTeamDetail = (teamId: EntityId) =>
  http.get<never, ApiResult<TeamDetail>>(`/teams/${teamId}`)

/**
 * 可邀请的用户列表
 */
export const getInvitableUsers = () =>
  http.get<never, ApiResult<InvitableUser[]>>('/teams/invitable-users')

/** 我收到的待处理团队邀请 */
export const listMyInvitations = () =>
  http.get<never, ApiResult<TeamInvitation[]>>('/teams/invitations/my')

/** 团队管理员查看本团队待处理的邀请 */
export const listTeamInvitations = (teamId: number) =>
  http.get<never, ApiResult<TeamInvitation[]>>(`/teams/${teamId}/invitations`)

/** 接受团队邀请 */
export const acceptInvitation = (invitationId: number) =>
  http.post<never, ApiResult<{ teamId: number }>>(
    `/teams/invitations/${invitationId}/accept`,
    {},
  )

/** 拒绝团队邀请 */
export const rejectInvitation = (invitationId: number) =>
  http.post<never, ApiResult<void>>(`/teams/invitations/${invitationId}/reject`, {})

/** 撤回邀请（团队管理员） */
export const cancelInvitation = (invitationId: number) =>
  http.delete<never, ApiResult<void>>(`/teams/invitations/${invitationId}`)

/** 我的团队总览 */
export const getTeamOverview = () =>
  http.get<never, ApiResult<TeamOverview>>('/teams/overview')

/** 我的默认团队 */
export const getDefaultTeam = () =>
  http.get<never, ApiResult<{ teamId: number | null; teamName: string | null }>>('/teams/default')

/** 设置默认团队（传 null 清除） */
export const setDefaultTeam = (teamId: number | null) =>
  http.put<never, ApiResult<void>>('/teams/default', { teamId })

/**
 * 邀请成员加入团队
 */
export const inviteMember = (teamId: number, body: InviteMemberRequest) =>
  http.post<never, ApiResult<void>>(`/teams/${teamId}/members`, body)

/**
 * 移除团队成员
 */
export const removeMember = (teamId: number, userId: number, successorId?: number) =>
  http.delete<never, ApiResult<void>>(`/teams/${teamId}/members/${userId}`, { params: { successorId } })

/**
 * 修改成员角色
 */
export const updateMemberRole = (teamId: number, userId: number, body: UpdateRoleRequest) =>
  http.put<never, ApiResult<void>>(`/teams/${teamId}/members/${userId}/role`, body)

/**
 * 解散团队
 */
export const deleteTeam = (teamId: number) =>
  http.delete<never, ApiResult<void>>(`/teams/${teamId}`)

/**
 * 退出团队
 */
export const leaveTeam = (teamId: number, successorId?: number) =>
  http.post<never, ApiResult<void>>(`/teams/${teamId}/leave`, {}, { params: { successorId } })
