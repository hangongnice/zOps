import { beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('@/api/upload', () => ({
  initUpload: vi.fn(),
  getUpload: vi.fn(),
  putChunk: vi.fn(),
  completeUpload: vi.fn(),
}))

vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { warning: vi.fn(), success: vi.fn(), error: vi.fn() },
}))

import { completeUpload, getUpload, initUpload, putChunk } from '@/api/upload'
import { useChunkedUpload } from './useChunkedUpload'
import { contentFingerprint } from '@/utils/contentFingerprint'

function fileOf(size: number, name = 'a.txt'): File {
  return new File([new Uint8Array(size)], name, { lastModified: 1 })
}

describe('useChunkedUpload', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    sessionStorage.clear()
  })

  it('续传时跳过服务端已收到的分片', async () => {
    vi.mocked(getUpload).mockResolvedValue({
      code: 0,
      message: 'ok',
      data: {
        status: 'UPLOADING',
        received: [0, 1],
        totalChunks: 4,
        chunkSize: 5,
        fileName: 'a.txt',
        fileSize: 20,
      },
    })
    vi.mocked(putChunk).mockResolvedValue({ code: 0, message: 'ok', data: undefined })
    vi.mocked(completeUpload).mockResolvedValue({
      code: 0,
      message: 'ok',
      data: { attachmentId: 7 },
    })
    sessionStorage.setItem(`upload:v3:${JSON.stringify([localStorage.getItem('aiops.username'), 'ATTACHMENT', null, null, await contentFingerprint(fileOf(20))])}`, 'session-1')

    const up = useChunkedUpload({ purpose: 'ATTACHMENT', maxBytes: 1024 })
    const done = await up.start(fileOf(20))

    expect(done?.attachmentId).toBe(7)
    expect(vi.mocked(putChunk).mock.calls.map((c) => c[1])).toEqual([2, 3])
  })

  it('单片失败会重试，第三次成功后继续', async () => {
    vi.mocked(initUpload).mockResolvedValue({
      code: 0,
      message: 'ok',
      data: { uploadId: 's2', chunkSize: 5, totalChunks: 1, received: [] },
    })
    vi.mocked(putChunk)
      .mockRejectedValueOnce(new Error('network'))
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValue({ code: 0, message: 'ok', data: undefined })
    vi.mocked(completeUpload).mockResolvedValue({
      code: 0,
      message: 'ok',
      data: { attachmentId: 9 },
    })

    const up = useChunkedUpload({ purpose: 'ATTACHMENT', maxBytes: 1024 })
    const done = await up.start(fileOf(5))

    expect(done?.attachmentId).toBe(9)
    expect(vi.mocked(putChunk)).toHaveBeenCalledTimes(3)
  })

  it('超过上限直接拒绝', async () => {
    const up = useChunkedUpload({ purpose: 'ATTACHMENT', maxBytes: 10 })
    const done = await up.start(fileOf(20))

    expect(done).toBeNull()
    expect(vi.mocked(initUpload)).not.toHaveBeenCalled()
  })

  it('初始化业务失败会恢复 uploading，不访问空 data', async () => {
    vi.mocked(initUpload).mockResolvedValue({ code: 403, message: '没有上传权限', data: null as never })
    const up = useChunkedUpload({ purpose: 'ATTACHMENT', maxBytes: 1024 })
    await expect(up.start(fileOf(5))).rejects.toThrow('没有上传权限')
    expect(up.uploading.value).toBe(false)
    expect(completeUpload).not.toHaveBeenCalled()
  })

  it('分片业务拒绝不计进度、不重试、不完成', async () => {
    vi.mocked(initUpload).mockResolvedValue({ code: 0, message: '', data: { uploadId: 'denied', chunkSize: 5, totalChunks: 1, received: [] } })
    vi.mocked(putChunk).mockResolvedValue({ code: 403, message: '禁止上传', data: undefined })
    const up = useChunkedUpload({ purpose: 'ATTACHMENT', maxBytes: 1024 })
    await expect(up.start(fileOf(5))).rejects.toThrow('禁止上传')
    expect(up.progress.value).toBe(0)
    expect(putChunk).toHaveBeenCalledTimes(1)
    expect(completeUpload).not.toHaveBeenCalled()
  })

  it('换目标主机不能续传旧目标会话', async () => {
    const f = fileOf(5)
    sessionStorage.setItem(`upload:v3:${JSON.stringify([localStorage.getItem('aiops.username'), 'FILE_TRANSFER', 1, '/old', await contentFingerprint(f)])}`, 'old')
    vi.mocked(initUpload).mockResolvedValue({ code: 0, message: '', data: { uploadId: 'new', chunkSize: 5, totalChunks: 1, received: [] } })
    vi.mocked(putChunk).mockResolvedValue({ code: 0, message: '', data: undefined })
    vi.mocked(completeUpload).mockResolvedValue({ code: 0, message: '', data: { path: '/new' } })
    await useChunkedUpload({ purpose: 'FILE_TRANSFER', maxBytes: 1024 }).start(f, { targetHostId: 2, remotePath: '/new' })
    expect(getUpload).not.toHaveBeenCalled()
    expect(initUpload).toHaveBeenCalledWith(expect.objectContaining({ targetHostId: 2, remotePath: '/new' }))
  })

  it('最后一片请求期间取消，不能继续 complete', async () => {
    vi.mocked(initUpload).mockResolvedValue({ code: 0, message: '', data: { uploadId: 'cancel', chunkSize: 5, totalChunks: 1, received: [] } })
    let resolveChunk!: (value: { code: number; message: string; data: undefined }) => void
    vi.mocked(putChunk).mockImplementation(() => new Promise(resolve => { resolveChunk = resolve }))
    const up = useChunkedUpload({ purpose: 'ATTACHMENT', maxBytes: 1024 })
    const running = up.start(fileOf(5))
    await vi.waitFor(() => expect(putChunk).toHaveBeenCalled())
    up.cancel()
    resolveChunk({ code: 0, message: '', data: undefined })
    await expect(running).rejects.toThrow('已取消')
    expect(completeUpload).not.toHaveBeenCalled()
    expect(up.uploading.value).toBe(false)
  })
})
