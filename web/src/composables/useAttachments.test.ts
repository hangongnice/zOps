import { beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('@/api/upload', () => ({
  initUpload: vi.fn(),
  getUpload: vi.fn(),
  putChunk: vi.fn(),
  completeUpload: vi.fn(),
}))

const { confirm } = vi.hoisted(() => ({ confirm: vi.fn() }))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { warning: vi.fn(), success: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm },
}))

import { completeUpload, initUpload, putChunk } from '@/api/upload'
import { useAttachments, MAX_ATTACHMENT_BYTES } from './useAttachments'
vi.mock('@/utils/imagePreview', () => ({ imagePreview: vi.fn(async () => 'data:image/jpeg;base64,preview') }))

function pick(f: File): Event {
  return { target: { files: [f], value: '' } } as unknown as Event
}

describe('useAttachments', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    sessionStorage.clear()
    vi.mocked(initUpload).mockResolvedValue({
      code: 0,
      message: 'ok',
      data: { uploadId: 'u1', chunkSize: 5, totalChunks: 1, received: [] },
    })
    vi.mocked(putChunk).mockResolvedValue({ code: 0, message: 'ok', data: undefined })
    vi.mocked(completeUpload).mockResolvedValue({
      code: 0,
      message: 'ok',
      data: { attachmentId: 12, parseStatus: 'OK', pageCount: 1, charCount: 10 },
    })
  })

  it('文档走分片上传并记录 attachmentId，不把正文拼进消息', async () => {
    const up = useAttachments()
    const f = new File([new Uint8Array(5)], 'log.txt', { lastModified: 1 })

    await up.onFilePicked(pick(f))

    expect(up.attachments.value).toHaveLength(1)
    expect(up.attachments.value[0].attachmentId).toBe(12)
    expect('text' in up.attachments.value[0]).toBe(false)
    expect(up.attachments.value[0].note).toBe('已就绪')
    expect(vi.mocked(putChunk)).toHaveBeenCalledTimes(1)
  })

  it('超过4MiB的图片保存原图并使用缩略图发送', async () => {
    const file = new File([new Uint8Array(5 * 1024 * 1024)], 'large.png', { type: 'image/png' })
    vi.mocked(initUpload).mockResolvedValue({ code: 0, message: '', data: { uploadId: 'large-image', chunkSize: 8 * 1024 * 1024, totalChunks: 1, received: [] } })
    const up = useAttachments()
    await up.onFilePicked(pick(file))
    expect(initUpload).toHaveBeenCalledWith(expect.objectContaining({ fileSize: file.size, purpose: 'ATTACHMENT' }))
    expect(up.attachments.value[0].attachmentId).toBe(12)
    expect(up.attachments.value[0].image).toBe('data:image/jpeg;base64,preview')
    expect(up.attachments.value[0].note).toBe('图片已就绪')
  })

  it('超过 1GB 提示去文件管理，不上传', async () => {
    confirm.mockRejectedValueOnce(new Error('cancel'))
    const up = useAttachments()
    const f = new File([new Uint8Array(1)], 'big.iso', { lastModified: 1 })
    Object.defineProperty(f, 'size', { value: MAX_ATTACHMENT_BYTES + 1 })

    await up.onFilePicked(pick(f))

    expect(confirm).toHaveBeenCalled()
    expect(vi.mocked(initUpload)).not.toHaveBeenCalled()
    expect(up.attachments.value).toHaveLength(0)
  })

  it('无法解析的格式仍然上传并提示暂不支持解析', async () => {
    vi.mocked(completeUpload).mockResolvedValueOnce({
      code: 0,
      message: 'ok',
      data: { attachmentId: 13, parseStatus: 'UNSUPPORTED', pageCount: 0, charCount: 0 },
    })
    const up = useAttachments()
    const f = new File([new Uint8Array(5)], 'archive.zip', { lastModified: 1 })

    await up.onFilePicked(pick(f))

    expect(up.attachments.value[0].attachmentId).toBe(13)
    expect(up.attachments.value[0].note).toBe('已保存（暂不支持解析）')
  })

  it('拖拽批量添加多个文件并遵循单次 4 个附件上限', async () => {
    const up = useAttachments()
    const files = [1, 2, 3, 4, 5].map((n) => new File([new Uint8Array(5)], `app-${n}.log`, { lastModified: n }))

    await up.addFiles(files)

    expect(up.attachments.value).toHaveLength(4)
    expect(up.attachments.value.map((a) => a.name)).toEqual(['app-1.log', 'app-2.log', 'app-3.log', 'app-4.log'])
  })
  it('同名附件有独立标识，移除前一个不重建后一个', async () => {
    const up = useAttachments()
    const file = new File([new Uint8Array(5)], 'app.log')
    await up.addFiles([file, file])
    const [a, b] = up.attachments.value
    expect(a.localId).not.toBe(b.localId)
    up.removeAttachment(0)
    expect(up.attachments.value[0]).toBe(b)
    expect(putChunk).toHaveBeenCalledTimes(2)
  })
})
