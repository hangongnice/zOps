import { workspacePath } from '@/utils/workspace'
import { http, type ApiResult } from './http'

export interface RemoteEntry {
  name: string
  backupIssue?: string
  dir: boolean
  size: number
  perms: string
  mtime: number
  /** 八进制权限串，如 0755 */
  mode?: string
  /** 属主 uid / gid 数字 */
  uid?: number
  gid?: number
  /** 属主用户名 / 组名；查不到时为空串，界面回退显示数字 */
  user?: string
  group?: string
  /** 命中上传/下载黑名单：浏览可以，但不能拿它做上传、下载、压缩、解压 */
  restricted?: boolean
  /** 目录总大小（点了「计算」之后才有） */
  dirSize?: number
  /** 正在算大小 */
  sizeLoading?: boolean
}

/** 文件树的节点（懒加载：展开某一层才请求它的子项）。 */
export interface TreeNode {
  path: string
  name: string
  dir: boolean
  size: number
  mtime: number
  children: TreeNode[] | null
  loading: boolean
  /** 子项是否已经请求过：决定点箭头时是「加载」还是「切换」 */
  loaded: boolean
  /** 当前是否展开显示。与 loaded 分开：收起后再展开不需要重新请求 */
  expanded: boolean
  /** 受保护路径（系统目录等）：树上画成灰色，不能作为上传/下载/压缩/解压目标 */
  restricted: boolean
}

/** 浏览远端目录（轻堡垒机 · 文件管理）。 */
export const listHostFiles = (hostId: number, path: string, forBackup = false) =>
  http.get<never, ApiResult<RemoteEntry[]>>('/ops/files/list', {
    params: { hostId, path, ...(forBackup ? { forBackup: true } : {}) },
    timeout: 120_000,
  })

/** 压缩：把若干远端路径打成一个包（远端执行 tar/zip）。 */
export const compressHostFiles = (
  hostId: number,
  format: 'tar.gz' | 'zip',
  output: string,
  sources: string[],
) => {
  const fd = new FormData()
  fd.append('hostId', String(hostId))
  fd.append('format', format)
  fd.append('output', output)
  sources.forEach((s) => fd.append('sources', s))
  return http.post<never, ApiResult<{ path: string; format: string; output: string }>>(
    '/ops/files/compress',
    fd,
    { timeout: 300_000 },
  )
}

/** 解压：把远端压缩包解到指定目录。 */
export const extractHostArchive = (
  hostId: number,
  archive: string,
  target: string,
) => {
  const fd = new FormData()
  fd.append('hostId', String(hostId))
  fd.append('archive', archive)
  fd.append('target', target)
  return http.post<never, ApiResult<{ target: string; output: string }>>(
    '/ops/files/extract',
    fd,
    { timeout: 300_000 },
  )
}

/** 大文件下载准备：后端先把远端文件拉到缓存，返回 downloadId 供 Range 分片拉取。 */
export const prepareHostDownload = (hostId: number, path: string) =>
  http.post<never, ApiResult<{ downloadId: string; status: string; size: number }>>(
    '/ops/files/download/prepare',
    null,
    { params: { hostId, path }, timeout: 30_000 },
  )

export const hostDownloadStatus = (downloadId: string, signal?: AbortSignal) =>
  http.get<never, ApiResult<{ status: string; size: number; error: string | null }>>(
    `/ops/files/download/${downloadId}/status`,
    { signal },
  )

/** 直接用浏览器请求缓存文件的 Range 接口（cookie 鉴权，fetch 需 credentials: include）。 */
export const hostDownloadUrl = (downloadId: string) =>
  workspacePath(`/api/ops/files/download/${downloadId}`)

/** 新建目录（写入规则与上传一致）。 */
export const mkdirHostPath = (hostId: number, path: string) =>
  http.post<never, ApiResult<{ path: string }>>('/ops/files/mkdir', null, {
    params: { hostId, path },
    timeout: 60000,
  })

export const renameHostPath = (hostId: number, from: string, to: string) =>
  http.post<never, ApiResult<{ path: string }>>('/ops/files/rename', null, {
    params: { hostId, from, to },
    timeout: 60000,
  })

export const deleteHostPath = (hostId: number, path: string, permanent = false) =>
  http.delete<never, ApiResult<{ path: string; trashed?: boolean; token?: string }>>('/ops/files', {
    params: { hostId, path, permanent },
    timeout: 120000,
  })

/** 目录总大小。列表里文件夹那一格默认显示「计算」，点了才真去统计。 */
export const getHostDirSize = (hostId: number, path: string) =>
  http.get<never, ApiResult<{ path: string; bytes: number; failed: boolean; message?: string | null }>>('/ops/files/size', {
    params: { hostId, path },
    timeout: 180000,
  })

/** 批量解析 uid/gid → 用户名/组名。 */
export const getHostOwners = (hostId: number, uids: number[], gids: number[]) =>
  http.get<never, ApiResult<{ users: Record<string, string>; groups: Record<string, string> }>>(
    '/ops/files/owners',
    {
      params: { hostId, uids: uids.join(','), gids: gids.join(',') },
      timeout: 60000,
    },
  )

/** 回收站条目。 */
export interface TrashEntry {
  token: string
  name: string
  origin: string
  size: number
  deletedAt: number
  mode: string
}

export const listTrash = (hostId: number) =>
  http.get<never, ApiResult<TrashEntry[]>>('/ops/files/trash', { params: { hostId }, timeout: 120000 })

export const restoreTrash = (hostId: number, token: string) =>
  http.post<never, ApiResult<{ restored: string }>>(
    '/ops/files/trash/restore',
    null,
    { params: { hostId, token }, timeout: 180000 },
  )

/** token 为空表示清空整个回收站。 */
export const purgeTrash = (hostId: number, token?: string) =>
  http.post<never, ApiResult<{ purged: string }>>(
    '/ops/files/trash/purge',
    null,
    { params: { hostId, token: token || undefined }, timeout: 180000 },
  )

/**
 * 移动 / 复制到别的目录。
 *
 * <p>{@code overwrite=false} 时目标已存在会失败而不是覆盖 —— 覆盖不可撤销，
 * 必须由用户显式勾选才做。
 */
export const moveHostPath = (
  hostId: number,
  from: string,
  to: string,
  opts: { copy?: boolean; overwrite?: boolean } = {},
) =>
  http.post<never, ApiResult<{ path: string }>>('/ops/files/move', null, {
    params: { hostId, from, to, copy: opts.copy === true, overwrite: opts.overwrite === true },
    timeout: 300000,
  })

/**
 * 文件备注：路径 → 备注。备注按主机共享，所有有文件权限的人看到同一份。
 *
 * <p>备注只是平台侧的标签，不写回目标机。
 */
export const listFileRemarks = (hostId: number) =>
  http.get<never, ApiResult<Record<string, string>>>('/ops/files/remarks', {
    params: { hostId },
    timeout: 60000,
  })

/** 保存备注；传空字符串即删除。 */
export const saveFileRemark = (hostId: number, path: string, remark: string) =>
  http.post<never, ApiResult<{ path: string; remark: string }>>('/ops/files/remarks', null, {
    params: { hostId, path, remark },
    timeout: 60000,
  })

/** 收藏的目录。只返回当前账号自己的收藏。 */
export interface FileFavorite {
  id: number
  path: string
  name: string
  createdAt: string | null
}

export const listFileFavorites = (hostId: number) =>
  http.get<never, ApiResult<FileFavorite[]>>('/ops/files/favorites', {
    params: { hostId },
    timeout: 60000,
  })

/** 收藏一个绝对路径；重复收藏同一路径返回已有记录。 */
export const addFileFavorite = (hostId: number, path: string, name?: string) =>
  http.post<never, ApiResult<{ id: number; path: string; name: string }>>(
    '/ops/files/favorites',
    null,
    { params: { hostId, path, name: name || undefined }, timeout: 60000 },
  )

/** 取消收藏；只能删自己的。 */
export const removeFileFavorite = (id: number) =>
  http.delete<never, ApiResult<{ id: number; deleted: boolean }>>(`/ops/files/favorites/${id}`, {
    timeout: 60000,
  })

/** 文本文件预览：后端读前 256KB，二进制文件返回 binary=true。 */
export const previewHostFile = (hostId: number, path: string) =>
  http.get<never, ApiResult<{
    path: string
    binary: boolean
    bytes: number
    truncated?: boolean
    text: string
  }>>('/ops/files/preview', {
    params: { hostId, path },
    timeout: 60000,
  })
