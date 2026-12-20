import { workspaceKey } from '@/utils/workspace'
import { ref } from 'vue'
import type { ApiResult } from '@/api/http'
import { contentFingerprint } from '@/utils/contentFingerprint'
import { ElMessage } from '@/plugins/element-plus'
import {
  completeUpload,
  getUpload,
  initUpload,
  putChunk,
  type UploadDone,
  type UploadPurpose,
} from '@/api/upload'

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

async function pool<T>(items: T[], size: number, worker: (item: T) => Promise<void>) {
  let cursor = 0
  const runners = Array.from({ length: Math.min(size, items.length) }, async () => {
    while (cursor < items.length) {
      const item = items[cursor]
      cursor += 1
      await worker(item)
    }
  })
  const results = await Promise.allSettled(runners)
  const failure = results.find((r): r is PromiseRejectedResult => r.status === 'rejected')
  if (failure) throw failure.reason
}

async function withRetry<T>(fn: () => Promise<T>, times = 3): Promise<T> {
  let last: unknown
  for (let i = 0; i < times; i++) {
    try {
      return await fn()
    } catch (e) {
      if (e instanceof UploadError && e.code < 500) throw e
      last = e
      if (i < times - 1) {
        await delay(500 * 2 ** i)
      }
    }
  }
  throw last
}

class UploadError extends Error {
  constructor(message: string, readonly code: number) { super(message) }
}
function checked<T>(response: ApiResult<T>): T {
  if (response.code !== 0) throw new UploadError(response.message || '上传失败', response.code)
  return response.data
}

export function formatBytes(bytes: number): string {
  if (bytes >= 1024 ** 3) return `${(bytes / 1024 ** 3).toFixed(1)}GB`
  if (bytes >= 1024 ** 2) return `${(bytes / 1024 ** 2).toFixed(1)}MB`
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)}KB`
  return `${bytes}B`
}

export interface ChunkedUploadOptions {
  purpose: UploadPurpose
  maxBytes: number
  concurrency?: number
}

export function useChunkedUpload(opts: ChunkedUploadOptions) {
  const progress = ref(0)
  const uploading = ref(false)
  let cancelled = false
  let controller: AbortController | null = null

  function cancel() {
    cancelled = true
    controller?.abort()
  }

  async function start(
    file: File,
    extra: { targetHostId?: number; remotePath?: string } = {},
  ): Promise<UploadDone | null> {
    if (uploading.value) throw new Error('已有上传任务进行中')
    if (file.size <= 0) {
      ElMessage.warning('文件内容为空')
      return null
    }
    if (file.size > opts.maxBytes) {
      ElMessage.warning(`文件超过 ${formatBytes(opts.maxBytes)} 上限`)
      return null
    }
    uploading.value = true
    cancelled = false
    progress.value = 0
    controller = new AbortController()
    const ensureActive = () => { if (cancelled) throw new UploadError('已取消上传', 499) }

    let uploadId = ''
    let chunkSize = 0
    let totalChunks = 0
    let received = new Set<number>()
    let sentBytes = 0

    try {
      const contentHash = await contentFingerprint(file, controller.signal)
      const key = workspaceKey(`upload:v3:${JSON.stringify([localStorage.getItem(workspaceKey('aiops.username')), opts.purpose, extra.targetHostId ?? null, extra.remotePath ?? null, contentHash])}`)
      ensureActive()
      const cached = sessionStorage.getItem(key)
      if (cached) {
        try {
          const r = await getUpload(cached)
          if (r.code === 0 && r.data.status === 'DONE' && r.data.result) {
            progress.value = 100
            sessionStorage.removeItem(key)
            return r.data.result
          }
          if (r.code === 0 && r.data.status === 'UPLOADING' && r.data.fileSize === file.size) {
            uploadId = cached
            chunkSize = r.data.chunkSize
            totalChunks = r.data.totalChunks
            received = new Set(r.data.received)
          }
        } catch {
          // 会话过期或不属于当前账号：重新开始，不打断用户
        }
      }
      if (!uploadId) {
        const r = await initUpload({
          fileName: file.name,
          fileSize: file.size,
          purpose: opts.purpose,
          contentHash,
          ...extra,
        })
        checked(r)
        ensureActive()
        uploadId = r.data.uploadId
        chunkSize = r.data.chunkSize
        totalChunks = r.data.totalChunks
        received = new Set(r.data.received)
        sessionStorage.setItem(key, uploadId)
      }

      const sizeOf = (index: number) =>
        Math.min(file.size, (index + 1) * chunkSize) - index * chunkSize
      for (const i of received) {
        sentBytes += sizeOf(i)
      }

      const missing: number[] = []
      for (let i = 0; i < totalChunks; i++) {
        if (!received.has(i)) missing.push(i)
      }

      await pool(missing, opts.concurrency ?? 4, async (index) => {
        ensureActive()
        const from = index * chunkSize
        const to = Math.min(file.size, from + chunkSize)
        await withRetry(async () => {
          ensureActive()
          try {
            checked(await putChunk(uploadId, index, file.slice(from, to), controller!.signal))
          } catch (e) {
            if (e instanceof UploadError && e.code < 500) { cancelled = true; controller?.abort() }
            throw e
          }
        })
        ensureActive()
        sentBytes += to - from
        progress.value = Math.min(99, Math.round((sentBytes / file.size) * 100))
      })
      ensureActive()
      const done = checked(await completeUpload(uploadId))
      progress.value = 100
      sessionStorage.removeItem(key)
      return done
    } finally {
      controller?.abort()
      uploading.value = false
    }
  }

  return { progress, uploading, start, cancel }
}
