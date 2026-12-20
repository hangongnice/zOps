import { http, type ApiResult } from './http'

export interface PlatformUser {
  id: number
  username: string
  nickname: string
  role: 'ADMIN' | 'USER'
  status: number
  activeBan?: boolean
  lastLoginAt: string | null
  mustChangePassword: number
  createdAt: string
  /** 审批模式上限。 */
  maxPermissionMode?: string
  /** 是否允许使用文件管理（浏览/上传/下载/压缩/解压）。 */
  fileAccess?: boolean
  /** 具体文件权限集，逗号分隔：list,upload,download,compress,extract */
  filePerms?: string
  /** 绑定邮箱。 */
  email?: string | null
}

export interface MeInfo {
  id: number
  username: string
  nickname: string
  role: string
  admin: boolean
  mustChangePassword: boolean
  email?: string | null
  teamSelectionRequired?: boolean
}

export const getMe = () => http.get<never, ApiResult<MeInfo>>('/users/me')

export interface MyAvatar { username: string; image: string | null }
const avatarEndpoint = '/users/me/avatar'
export const getMyAvatar = () => http.get<never, ApiResult<MyAvatar>>(avatarEndpoint)
export const uploadMyAvatar = (file: File, expectedAccount: string) => http.put<never, ApiResult<MyAvatar>>(avatarEndpoint, file, {
  params: { expectedAccount },
  headers: { 'Content-Type': file.type },
})
export const deleteMyAvatar = (expectedAccount: string) => http.delete<never, ApiResult<MyAvatar>>(avatarEndpoint, { params: { expectedAccount } })

export const updateMyProfile = (nickname: string) =>
  http.put<never, ApiResult<MeInfo>>('/users/me', { nickname })

export const changeOwnEmail = (email: string, password: string) =>
  http.put<never, ApiResult<MeInfo>>('/users/me/email', { email, password })

export const listUsers = () => http.get<never, ApiResult<PlatformUser[]>>('/users')

export const createUser = (body: {
  username: string
  nickname?: string
  password: string
  role: string
}) => http.post<never, ApiResult<PlatformUser>>('/users', body)

export const updateUser = (
  id: number,
  body: {
    username?: string
    nickname?: string
    role?: string
    status?: number
    maxPermissionMode?: string
    /** 是否允许使用文件管理；不传表示不改。 */
    fileAccess?: boolean
    /** 具体文件权限集；不传表示不改。 */
    filePerms?: string
    /** 绑定邮箱；传空字符串表示解绑。 */
    email?: string
  }
) =>
  http.put<
    never,
    ApiResult<{ user: PlatformUser; selfRenamed: boolean }>
  >(`/users/${id}`, body)

export const resetUserPassword = (id: number, newPassword: string) =>
  http.post<never, ApiResult<null>>(`/users/${id}/password`, { newPassword })

export const deleteUser = (id: number) =>
  http.delete<never, ApiResult<null>>(`/users/${id}`)

export const changeOwnPassword = (oldPassword: string, newPassword: string) =>
  http.post<never, ApiResult<null>>('/users/me/password', { oldPassword, newPassword })
